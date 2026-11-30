/**
 * Event ingestion: sorted-by-seq, de-duplicated, with derived state (threads, intervals,
 * metrics, wfg, deadlock, recoveries) maintained in place on RunData.
 */
import type { AnyMetric, DeadlockDetectedData, DeadlockRecoveredData, Event, WfgMetric } from '@/contract'
import type { RunData, StateInterval } from './types'

interface Aux {
  lastSeq: number
  /** STATE events per thread, sorted by seq */
  stateEvents: Map<number, Event[]>
  /** seq of the event that produced run.metrics[kind] */
  metricSeq: Map<string, number>
}

const auxByRun = new WeakMap<RunData, Aux>()

function auxOf(run: RunData): Aux {
  let a = auxByRun.get(run)
  if (!a) {
    a = { lastSeq: -Infinity, stateEvents: new Map(), metricSeq: new Map() }
    auxByRun.set(run, a)
    if (run.events.length) rebuildAll(run, a) // run was pre-populated by hand
  }
  return a
}

export function emptyRun(runId: string, scenarioId: string, params: RunData['params']): RunData {
  return {
    runId, scenarioId, params, status: 'starting', events: [], threads: new Map(), threadOrder: [],
    intervals: new Map(), metrics: {}, wfg: null, deadlock: null, recoveries: [], lastT: 0, version: 0, error: null,
  }
}

function openInterval(e: Event, list: StateInterval[]) {
  const last = list[list.length - 1]
  if (last && last.end === null) last.end = e.t
  if (e.state && e.state !== 'TERMINATED') list.push({ state: e.state, start: e.t, end: null, seq: e.seq })
}

function rebuildThreadIntervals(run: RunData, aux: Aux, tid: number) {
  const list: StateInterval[] = []
  const evs = aux.stateEvents.get(tid) ?? []
  for (const e of evs) openInterval(e, list)
  run.intervals.set(tid, list)
  const th = run.threads.get(tid)
  const last = evs[evs.length - 1]
  if (th && last?.state) th.state = last.state
}

/** Apply one event that is the newest so far (a METRIC resolves by seq itself). */
function apply(run: RunData, aux: Aux, e: Event) {
  if (e.t > run.lastT) run.lastT = e.t
  switch (e.type) {
    case 'RUN_START':
      if (run.status === 'starting' || run.status === 'idle') run.status = 'running'
      break
    case 'RUN_END':
      run.status = 'ended'
      run.deadlock = null
      break
    case 'THREAD_START': {
      if (run.threads.has(e.threadId)) break
      const evs = aux.stateEvents.get(e.threadId)
      const lastState = evs?.[evs.length - 1]?.state
      run.threads.set(e.threadId, {
        id: e.threadId, name: e.threadName, startT: e.t, endT: null, state: lastState ?? 'RUNNING',
      })
      run.threadOrder.push(e.threadId)
      break
    }
    case 'THREAD_END': {
      const th = run.threads.get(e.threadId)
      if (th) th.endT = e.t
      break
    }
    case 'STATE': {
      if (!e.state) break
      let evs = aux.stateEvents.get(e.threadId)
      if (!evs) aux.stateEvents.set(e.threadId, (evs = []))
      evs.push(e)
      let list = run.intervals.get(e.threadId)
      if (!list) run.intervals.set(e.threadId, (list = []))
      openInterval(e, list)
      const th = run.threads.get(e.threadId)
      if (th) th.state = e.state
      break
    }
    case 'METRIC': {
      const kind = (e.data as { kind?: string } | null)?.kind
      if (!kind) break
      const prev = aux.metricSeq.get(kind)
      if (prev !== undefined && prev > e.seq) break
      aux.metricSeq.set(kind, e.seq)
      ;(run.metrics as Record<string, AnyMetric>)[kind] = e.data as unknown as AnyMetric
      if (kind === 'wfg') {
        const wfg = e.data as unknown as WfgMetric
        run.wfg = wfg
        if (run.deadlock && wfg.cycle.length === 0) {
          const lastRec = run.recoveries[run.recoveries.length - 1]
          if (lastRec && lastRec.seq > run.deadlock.seq) run.deadlock = null
        }
      }
      break
    }
    case 'DEADLOCK_DETECTED':
      if (run.status !== 'ended') run.deadlock = { ...(e.data as unknown as DeadlockDetectedData), seq: e.seq, t: e.t }
      break
    case 'DEADLOCK_RECOVERED':
      run.deadlock = null
      run.recoveries.push({ ...(e.data as unknown as DeadlockRecoveredData), seq: e.seq, t: e.t })
      break
    default:
      break
  }
}

/** Recompute all derived state from run.events (rare: out-of-order non-STATE/METRIC insert). */
function rebuildAll(run: RunData, aux: Aux) {
  const prevStatus = run.status
  run.threads.clear()
  run.threadOrder.length = 0
  run.intervals.clear()
  run.recoveries.length = 0
  run.metrics = {}
  run.wfg = null
  run.deadlock = null
  run.lastT = 0
  run.status = 'starting'
  aux.stateEvents.clear()
  aux.metricSeq.clear()
  aux.lastSeq = -Infinity
  for (const e of run.events) {
    apply(run, aux, e)
    aux.lastSeq = e.seq
  }
  if (run.status === 'starting' && prevStatus === 'error') run.status = 'error'
}

function isSorted(events: Event[]): boolean {
  for (let i = 1; i < events.length; i++) if (events[i].seq <= events[i - 1].seq) return false
  return true
}

/** Index of first element with seq >= target. */
function lowerBound(arr: Event[], seq: number): number {
  let lo = 0
  let hi = arr.length
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if (arr[mid].seq < seq) lo = mid + 1
    else hi = mid
  }
  return lo
}

/**
 * Ingest a batch into the run in place. Returns the number of events actually added
 * (duplicates by seq are dropped). Bumps run.version once if anything was added.
 */
export function ingestInto(run: RunData, batch: Event[]): number {
  if (batch.length === 0) return 0
  const aux = auxOf(run)
  const events = isSorted(batch) ? batch : [...batch].sort((a, b) => a.seq - b.seq)
  let added = 0
  let needRebuild = false
  const dirtyThreads = new Set<number>()

  for (const e of events) {
    if (e.seq > aux.lastSeq) {
      run.events.push(e)
      aux.lastSeq = e.seq
      added++
      if (!needRebuild) apply(run, aux, e)
      continue
    }
    const idx = lowerBound(run.events, e.seq)
    if (run.events[idx]?.seq === e.seq) continue // duplicate
    run.events.splice(idx, 0, e)
    added++
    if (e.t > run.lastT) run.lastT = e.t
    if (e.type === 'STATE' && e.state) {
      let evs = aux.stateEvents.get(e.threadId)
      if (!evs) aux.stateEvents.set(e.threadId, (evs = []))
      evs.splice(lowerBound(evs, e.seq), 0, e)
      dirtyThreads.add(e.threadId)
    } else if (e.type === 'METRIC') {
      apply(run, aux, e) // resolved by seq
    } else {
      needRebuild = true
    }
  }

  if (added === 0) return 0
  if (needRebuild) rebuildAll(run, aux)
  else for (const tid of dirtyThreads) rebuildThreadIntervals(run, aux, tid)
  run.version++
  return added
}
