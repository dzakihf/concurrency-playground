import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Event, EventType, FixtureFile, ThreadState } from '@/contract'
import { emptyRun, ingestInto } from './ingest'
import { usePlaygroundStore } from './index'
import {
  selectDeadlock, selectEventsOfType, selectIntervals, selectMetric, selectRecoveries, selectThreads, selectWfg,
} from './selectors'
import { Replayer } from './fixtures'

let seqCounter = 0
function ev(partial: Partial<Event> & { type: EventType }): Event {
  return {
    seq: ++seqCounter, t: 0, runId: 'r', threadId: 1, threadName: 'worker-1', resource: null, state: null, data: {},
    ...partial,
  }
}
const st = (seq: number, t: number, state: ThreadState, threadId = 1): Event =>
  ev({ seq, t, type: 'STATE', state, threadId, threadName: `worker-${threadId}` })
const ts = (seq: number, t: number, threadId = 1): Event =>
  ev({ seq, t, type: 'THREAD_START', threadId, threadName: `worker-${threadId}` })

beforeEach(() => {
  seqCounter = 1000
})

describe('ingest ordering', () => {
  it('appends in order, sorts unsorted batches, drops duplicates, inserts out-of-order', () => {
    const run = emptyRun('r', 's', {})
    const mk = (seq: number) => ev({ seq, t: seq * 10, type: 'LOG', data: { level: 'info', message: 'x' } })
    expect(ingestInto(run, [mk(1), mk(2), mk(5)])).toBe(3)
    expect(run.version).toBe(1)
    expect(ingestInto(run, [mk(2), mk(5)])).toBe(0) // all duplicates
    expect(run.version).toBe(1)
    expect(ingestInto(run, [mk(4), mk(3), mk(6), mk(1)])).toBe(3)
    expect(run.events.map((e) => e.seq)).toEqual([1, 2, 3, 4, 5, 6])
    expect(run.version).toBe(2)
    expect(run.lastT).toBe(60)
  })

  it('out-of-order STATE rebuilds that thread intervals', () => {
    const run = emptyRun('r', 's', {})
    ingestInto(run, [ts(1, 0), st(2, 0, 'RUNNING'), st(4, 200, 'WAITING'), st(5, 300, 'TERMINATED')])
    ingestInto(run, [st(3, 100, 'BLOCKED')])
    expect(run.intervals.get(1)).toEqual([
      { state: 'RUNNING', start: 0, end: 100, seq: 2 },
      { state: 'BLOCKED', start: 100, end: 200, seq: 3 },
      { state: 'WAITING', start: 200, end: 300, seq: 4 },
    ])
    expect(run.threads.get(1)!.state).toBe('TERMINATED')
  })

  it('out-of-order THREAD_START still yields lane (rebuild)', () => {
    const run = emptyRun('r', 's', {})
    ingestInto(run, [st(2, 10, 'RUNNING', 1), ts(3, 20, 2)])
    ingestInto(run, [ts(1, 0, 1)])
    expect(run.threadOrder).toEqual([1, 2])
    expect(run.intervals.get(1)).toHaveLength(1)
  })
})

describe('derivations', () => {
  it('lanes only from THREAD_START', () => {
    const run = emptyRun('r', 's', {})
    ingestInto(run, [
      ev({ seq: 1, type: 'RUN_START', threadId: 99, threadName: 'run-r' }),
      st(2, 5, 'RUNNING', 99),
      ts(3, 10, 1),
      st(4, 10, 'RUNNING', 1),
      ev({ seq: 5, type: 'LOG', threadId: 50, threadName: 'detector', data: { level: 'info', message: 'm' } }),
    ])
    expect([...run.threads.keys()]).toEqual([1])
    expect(run.threadOrder).toEqual([1])
    expect(run.status).toBe('running')
  })

  it('intervals close on next STATE; TERMINATED closes and opens nothing', () => {
    const run = emptyRun('r', 's', {})
    ingestInto(run, [
      ts(1, 0), st(2, 0, 'RUNNING'), st(3, 100, 'BLOCKED'), st(4, 250, 'RUNNING'), st(5, 400, 'TERMINATED'),
      ev({ seq: 6, t: 410, type: 'THREAD_END' }),
    ])
    const list = run.intervals.get(1)!
    expect(list).toEqual([
      { state: 'RUNNING', start: 0, end: 100, seq: 2 },
      { state: 'BLOCKED', start: 100, end: 250, seq: 3 },
      { state: 'RUNNING', start: 250, end: 400, seq: 4 },
    ])
    expect(run.threads.get(1)).toMatchObject({ state: 'TERMINATED', endT: 410 })
  })

  it('metrics latest per kind, wfg, deadlock lifecycle, recoveries, RUN_END', () => {
    const run = emptyRun('r', 's', {})
    const wfg = (seq: number, cycle: number[]) =>
      ev({ seq, t: seq, type: 'METRIC', data: { kind: 'wfg', nodes: [], edges: [], cycle } })
    ingestInto(run, [
      ev({ seq: 1, type: 'RUN_START' }),
      ev({ seq: 2, type: 'METRIC', data: { kind: 'dining', final: false, actual: 1 } }),
      ev({ seq: 3, type: 'METRIC', data: { kind: 'dining', final: true, actual: 2 } }),
      wfg(4, []),
      wfg(5, [1, 2]),
    ])
    expect((run.metrics.dining as unknown as { actual: number }).actual).toBe(2)
    expect(run.wfg!.cycle).toEqual([1, 2])
    // out-of-order older metric does not override
    ingestInto(run, [ev({ seq: 2.5, type: 'METRIC', data: { kind: 'dining', final: false, actual: 99 } })])
    expect((run.metrics.dining as unknown as { actual: number }).actual).toBe(2)

    ingestInto(run, [ev({ seq: 6, t: 60, type: 'DEADLOCK_DETECTED', data: { cycle: [1, 2], edges: [], nodes: [], policy: 'NONE' } })])
    expect(run.deadlock).toMatchObject({ cycle: [1, 2], seq: 6, t: 60 })
    ingestInto(run, [ev({ seq: 7, t: 70, type: 'DEADLOCK_RECOVERED', data: { victim: 1, victimName: 'w', policy: 'KILL_VICTIM', resource: 'fork-1' } })])
    expect(run.deadlock).toBeNull()
    expect(run.recoveries).toHaveLength(1)
    ingestInto(run, [ev({ seq: 8, t: 80, type: 'DEADLOCK_DETECTED', data: { cycle: [3], edges: [], nodes: [], policy: 'NONE' } })])
    expect(run.deadlock).not.toBeNull()
    ingestInto(run, [ev({ seq: 9, t: 90, type: 'RUN_END', data: { reason: 'completed' } })])
    expect(run.deadlock).toBeNull()
    expect(run.status).toBe('ended')
  })

  it('stays fast for 60k events', () => {
    const run = emptyRun('r', 's', {})
    const events: Event[] = [ts(1, 0)]
    for (let i = 2; i <= 60000; i++) events.push(st(i, i * 1000, i % 2 ? 'RUNNING' : 'BLOCKED'))
    const t0 = performance.now()
    ingestInto(run, events)
    expect(performance.now() - t0).toBeLessThan(200)
    expect(run.events).toHaveLength(60000)
    expect(run.intervals.get(1)).toHaveLength(59999)
  })
})

describe('store + selectors', () => {
  beforeEach(() => {
    usePlaygroundStore.getState().reset()
  })

  it('ingest bumps versions once per batch and selectors are stable', () => {
    const store = usePlaygroundStore
    store.setState({ run: emptyRun('r', 's', {}) })
    const v0 = store.getState().version
    store.getState().ingest([ts(1, 0), st(2, 0, 'RUNNING'), ev({ seq: 3, type: 'METRIC', data: { kind: 'dining' } })])
    const s1 = store.getState()
    expect(s1.version).toBe(v0 + 1)
    expect(s1.run!.version).toBe(1)
    const th = selectThreads(s1)
    expect(selectThreads(store.getState())).toBe(th)
    expect(selectEventsOfType('STATE')(s1)).toBe(selectEventsOfType('STATE')(store.getState()))
    expect(selectIntervals(s1)).toBe(selectIntervals(store.getState()))
    expect(selectMetric('dining')(s1)).toBe(selectMetric('dining')(store.getState()))
    expect(selectWfg(s1)).toBeNull()
    expect(selectDeadlock(s1)).toBeNull()
    expect(selectRecoveries(s1)).toBe(selectRecoveries(store.getState()))
    store.getState().ingest([st(4, 5, 'BLOCKED')])
    const th2 = selectThreads(store.getState())
    expect(th2).not.toBe(th)
    expect(th2[0].state).toBe('BLOCKED')
    expect(selectEventsOfType('STATE')(store.getState())).toHaveLength(2)
  })

  it('selectScenario initializes params from defaults', () => {
    usePlaygroundStore.setState({
      scenarios: [{
        id: 'a', name: 'A', description: '', chapters: [],
        params: [{ name: 'n', type: 'int', default: 3, label: 'n' }, { name: 'm', type: 'enum', options: ['X'], default: 'X', label: 'm' }],
      }],
    })
    usePlaygroundStore.getState().selectScenario('a')
    expect(usePlaygroundStore.getState().params).toEqual({ n: 3, m: 'X' })
  })
})

describe('replay timing', () => {
  beforeEach(() => vi.useFakeTimers())
  afterEach(() => vi.useRealTimers())

  const fixture: FixtureFile = {
    name: 'x', description: '', scenarioId: 'race-counter', params: { threads: 2 },
    events: [
      ev({ seq: 1, t: 0, type: 'RUN_START' }),
      ev({ seq: 2, t: 100e6, type: 'LOG', data: { level: 'info', message: 'a' } }),
      ev({ seq: 3, t: 1000e6, type: 'LOG', data: { level: 'info', message: 'b' } }),
      ev({ seq: 4, t: 2000e6, type: 'RUN_END', data: { reason: 'completed' } }),
    ],
  }

  it('Replayer honors timing and live speed changes', () => {
    const got: number[] = []
    const r = new Replayer(fixture.events, 1, (b) => got.push(...b.map((e) => e.seq)), () => {})
    r.start()
    expect(got).toEqual([1])
    vi.advanceTimersByTime(99)
    expect(got).toEqual([1])
    vi.advanceTimersByTime(2)
    expect(got).toEqual([1, 2])
    vi.advanceTimersByTime(800) // t=901ms
    expect(got).toEqual([1, 2])
    r.setSpeed(0.5) // remaining 99ms of fixture time takes ~50 real ms
    vi.advanceTimersByTime(40)
    expect(got).toEqual([1, 2])
    vi.advanceTimersByTime(20)
    expect(got).toEqual([1, 2, 3])
    r.setSpeed(2) // 1000ms fixture left -> 2000ms real
    vi.advanceTimersByTime(1900)
    expect(got).toEqual([1, 2, 3])
    vi.advanceTimersByTime(150)
    expect(got).toEqual([1, 2, 3, 4])
  })
})
