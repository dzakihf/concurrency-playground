/// <reference types="node" />
/**
 * Validator for the fixture files (F1). Run: cd frontend && npx vitest run fixtures
 *
 * Checks every frontend/fixtures/<name>.json (except scenarios.json) against the
 * contract in src/contract.ts and contract/events.md, plus scenario-specific
 * expectations from the acceptance criteria.
 */
import { describe, expect, it } from 'vitest'
import { readdirSync, readFileSync } from 'node:fs'
import { dirname, join } from 'node:path'
import { fileURLToPath } from 'node:url'
import {
  EVENT_TYPES,
  THREAD_STATES,
  type Event,
  type FixtureFile,
  type ParamSchema,
  type ScenarioInfo,
} from '../src/contract'

const here = dirname(fileURLToPath(import.meta.url))
const EVENT_KEYS = ['seq', 't', 'runId', 'threadId', 'threadName', 'type', 'resource', 'state', 'data'].sort()
const NON_LANE_TYPES = new Set(['RUN_START', 'RUN_END', 'METRIC', 'DEADLOCK_DETECTED', 'DEADLOCK_RECOVERED'])
const METRIC_FIELDS: Record<string, string[]> = {
  race: ['mode', 'expected', 'actual', 'lost', 'final'],
  buffer: ['mode', 'capacity', 'slots', 'produced', 'consumed', 'duplicates', 'lost', 'final'],
  dining: ['mode', 'n', 'philosophers', 'forks'],
  rw: ['mode', 'inside', 'threads'],
  wfg: ['nodes', 'edges', 'cycle'],
}

const scenarios = JSON.parse(readFileSync(join(here, 'scenarios.json'), 'utf8')) as ScenarioInfo[]
const fixtureNames = readdirSync(here)
  .filter((f) => f.endsWith('.json') && f !== 'scenarios.json')
  .map((f) => f.replace(/\.json$/, ''))
  .sort()

function load(name: string): FixtureFile {
  // Type-level check: JSON is assignable to FixtureFile.
  const json: unknown = JSON.parse(readFileSync(join(here, `${name}.json`), 'utf8'))
  const f: FixtureFile = json as FixtureFile
  return f
}

/** Returns the first error message for the fixture, or null. Used for readable failures. */
function validateStructure(f: FixtureFile): string[] {
  const errors: string[] = []
  const fail = (msg: string): void => {
    errors.push(msg)
  }

  if (Object.keys(f).sort().join(',') !== ['description', 'events', 'name', 'params', 'scenarioId'].sort().join(',')) {
    fail('FixtureFile keys must be exactly name, description, scenarioId, params, events')
  }
  if (typeof f.name !== 'string' || typeof f.description !== 'string' || typeof f.scenarioId !== 'string') {
    fail('name, description and scenarioId must be strings')
  }
  if (!Array.isArray(f.events) || f.events.length === 0) {
    fail('events must be a non-empty array')
    return errors
  }
  const runId = f.events[0].runId
  const lanes = new Set<number>()
  for (const e of f.events) if (e.type === 'THREAD_START') lanes.add(e.threadId)

  let lastSeq = -Infinity
  let lastT = -Infinity
  const names = new Map<number, string>()
  for (let i = 0; i < f.events.length; i++) {
    const e = f.events[i] as Event
    const where = `event #${i} (seq ${e.seq})`
    if (Object.keys(e).sort().join(',') !== EVENT_KEYS.join(',')) fail(`${where}: must have exactly the 9 event fields`)
    if (!Number.isInteger(e.seq)) fail(`${where}: seq must be an integer`)
    if (!Number.isInteger(e.t) || e.t < 0) fail(`${where}: t must be a non-negative integer (ns)`)
    if (typeof e.runId !== 'string') fail(`${where}: runId must be a string`)
    if (e.runId !== runId) fail(`${where}: runId changes within the file`)
    if (!Number.isInteger(e.threadId)) fail(`${where}: threadId must be an integer`)
    if (typeof e.threadName !== 'string') fail(`${where}: threadName must be a string`)
    if (!(EVENT_TYPES as readonly string[]).includes(e.type)) fail(`${where}: unknown type ${e.type}`)
    if (e.resource !== null && typeof e.resource !== 'string') fail(`${where}: resource must be string or null`)
    if (e.type === 'STATE') {
      if (!(THREAD_STATES as readonly string[]).includes(e.state as string)) fail(`${where}: STATE needs a valid state`)
    } else if (e.state !== null) {
      fail(`${where}: state must be null for ${e.type}`)
    }
    if (typeof e.data !== 'object' || e.data === null || Array.isArray(e.data)) fail(`${where}: data must be an object`)
    if (e.seq <= lastSeq) fail(`${where}: seq must be strictly increasing`)
    if (e.t < lastT) fail(`${where}: t must be non-decreasing`)
    lastSeq = e.seq
    lastT = e.t
    const known = names.get(e.threadId)
    if (known !== undefined && known !== e.threadName) fail(`${where}: thread ${e.threadId} has two names`)
    names.set(e.threadId, e.threadName)
    if (!lanes.has(e.threadId) && !NON_LANE_TYPES.has(e.type)) {
      fail(`${where}: ${e.type} from non-lane thread ${e.threadName}`)
    }
    if (e.type === 'METRIC') {
      const kind = (e.data as { kind?: string }).kind ?? ''
      const req = METRIC_FIELDS[kind]
      if (!req) fail(`${where}: METRIC with unknown kind "${kind}"`)
      else for (const k of req) if (!(k in e.data)) fail(`${where}: METRIC ${kind} lacks ${k}`)
    }
  }

  if (f.events[0].type !== 'RUN_START') fail('first event must be RUN_START')
  const last = f.events[f.events.length - 1]
  if (last.type !== 'RUN_END') fail('last event must be RUN_END')
  if (last.type === 'RUN_END' && !['completed', 'stopped', 'error'].includes((last.data as { reason: string }).reason)) {
    fail('RUN_END needs reason completed|stopped|error')
  }

  // Per lane: THREAD_START first, no STATE before it, TERMINATED then THREAD_END at the end.
  for (const tid of lanes) {
    const evs = f.events.filter((e) => e.threadId === tid)
    if (evs[0].type !== 'THREAD_START') fail(`thread ${tid}: first event must be THREAD_START`)
    const states = evs.filter((e) => e.type === 'STATE')
    if (states.length === 0 || states[states.length - 1].state !== 'TERMINATED') {
      fail(`thread ${tid}: must end with STATE TERMINATED`)
    }
    const n = evs.length
    if (evs[n - 1].type !== 'THREAD_END' || evs[n - 2].type !== 'STATE' || evs[n - 2].state !== 'TERMINATED') {
      fail(`thread ${tid}: must end with STATE TERMINATED then THREAD_END`)
    }
    if (evs.filter((e) => e.type === 'THREAD_START' || e.type === 'THREAD_END').length !== 2) {
      fail(`thread ${tid}: THREAD_START/THREAD_END must appear exactly once`)
    }
  }

  // Locks: acquire only after a request (or a COND_WAKE re-acquire), no two exclusive holders,
  // release only by the holder. Readers (data.mode "read") may share a lock.
  const holders = new Map<string, Map<number, string>>()
  const pending = new Set<string>()
  const lastWake = new Map<number, string>()
  for (let i = 0; i < f.events.length; i++) {
    const e = f.events[i]
    const res = e.resource ?? ''
    const key = `${e.threadId}|${res}`
    const hs = holders.get(res) ?? new Map<number, string>()
    if (e.type === 'LOCK_REQUEST') pending.add(key)
    else if (e.type === 'COND_WAKE') lastWake.set(e.threadId, (e.data as { lock: string }).lock)
    else if (e.type === 'LOCK_ACQUIRED') {
      const reacquire = lastWake.get(e.threadId) === res
      if (!pending.has(key) && !reacquire) fail(`event #${i}: LOCK_ACQUIRED ${res} by ${e.threadName} without LOCK_REQUEST`)
      pending.delete(key)
      lastWake.delete(e.threadId)
      const mode = ((e.data as { mode?: string }).mode ?? 'exclusive') as string
      if (hs.has(e.threadId)) fail(`event #${i}: ${e.threadName} already holds ${res}`)
      const shared = mode === 'read' && [...hs.values()].every((m) => m === 'read')
      if (hs.size > 0 && !shared) fail(`event #${i}: ${res} acquired by ${e.threadName} while held`)
      hs.set(e.threadId, mode)
      holders.set(res, hs)
    } else if (e.type === 'LOCK_RELEASED') {
      if (!hs.has(e.threadId)) fail(`event #${i}: ${e.threadName} releases ${res} without holding it`)
      hs.delete(e.threadId)
    }
  }
  return errors
}

function validateParams(f: FixtureFile, schema: ScenarioInfo): string[] {
  const errors: string[] = []
  const byName = new Map<string, ParamSchema>(schema.params.map((p) => [p.name, p]))
  for (const name of Object.keys(f.params)) {
    if (!byName.has(name)) errors.push(`param ${name} is not in scenarios.json`)
  }
  for (const p of schema.params) {
    const v = f.params[p.name]
    if (v === undefined) {
      errors.push(`param ${p.name} missing`)
      continue
    }
    if (p.type === 'int') {
      if (typeof v !== 'number' || !Number.isInteger(v)) errors.push(`${p.name} must be an integer`)
      else {
        if (p.min !== undefined && v < p.min) errors.push(`${p.name} below min ${p.min}`)
        if (p.max !== undefined && v > p.max) errors.push(`${p.name} above max ${p.max}`)
      }
    } else if (p.type === 'enum') {
      if (!p.options?.includes(v as string)) errors.push(`${p.name} must be one of ${p.options?.join(', ')}`)
    } else if (typeof v !== 'boolean') errors.push(`${p.name} must be a boolean`)
  }
  if (f.events.length > 0) {
    const start = f.events[0].data as { scenarioId: string; params: Record<string, unknown> }
    if (start.scenarioId !== f.scenarioId) errors.push('RUN_START scenarioId differs from the fixture')
    if (JSON.stringify(start.params) !== JSON.stringify(f.params)) errors.push('RUN_START params differ from the fixture params')
  }
  return errors
}

describe('scenarios.json', () => {
  it('lists the four scenarios with the contract shape', () => {
    expect(scenarios.map((s) => s.id).sort()).toEqual(
      ['dining-philosophers', 'producer-consumer', 'race-counter', 'readers-writers'].sort(),
    )
    for (const s of scenarios) {
      expect(typeof s.name).toBe('string')
      expect(typeof s.description).toBe('string')
      expect(Array.isArray(s.chapters)).toBe(true)
      for (const p of s.params) {
        expect(['int', 'enum', 'bool']).toContain(p.type)
        expect(typeof p.label).toBe('string')
        if (p.type === 'int') expect(typeof p.min === 'number' && typeof p.max === 'number').toBe(true)
        if (p.type === 'enum') expect(Array.isArray(p.options) && p.options.length > 0).toBe(true)
        if (p.type !== 'int') expect('min' in p).toBe(false)
        if (p.type !== 'enum') expect('options' in p).toBe(false)
        const ok = validateParams({ name: 'x', description: '', scenarioId: s.id, params: { [p.name]: p.default }, events: [] } as FixtureFile, {
          ...s,
          params: [p],
        })
        expect(ok.filter((m) => !m.includes('missing') && !m.includes('RUN_START'))).toEqual([])
      }
    }
  })
})

describe('fixture files', () => {
  it('exist for every planned name', () => {
    const expected = [
      'race-unsafe', 'race-mutex', 'race-atomic',
      'prodcons-unsafe', 'prodcons-busy_wait', 'prodcons-semaphore', 'prodcons-monitor',
      'dining-naive-none', 'dining-naive-kill_victim', 'dining-naive-preempt',
      'dining-ordered', 'dining-waiter', 'dining-try_lock',
      'rw-reader_preference', 'rw-writer_preference', 'rw-fair',
      'timeline-stress',
    ]
    expect(fixtureNames).toEqual(expect.arrayContaining(expected))
    expect(fixtureNames.length).toBe(expected.length)
  })

  for (const name of fixtureNames) {
    describe(name, () => {
      const f = load(name)

      it('matches the FixtureFile shape and the event contract', () => {
        expect(f.name).toBe(name)
        expect(validateStructure(f)).toEqual([])
      })

      it('has params that validate against scenarios.json', () => {
        const schema = scenarios.find((s) => s.id === f.scenarioId)
        expect(schema, `unknown scenario ${f.scenarioId}`).toBeDefined()
        expect(validateParams(f, schema as ScenarioInfo)).toEqual([])
      })
    })
  }
})

const metricsOf = (f: FixtureFile, kind: string): Record<string, unknown>[] =>
  f.events
    .filter((e) => e.type === 'METRIC' && (e.data as { kind: string }).kind === kind)
    .map((e) => e.data as Record<string, unknown>)
const typesOf = (f: FixtureFile): Set<string> => new Set(f.events.map((e) => e.type))

describe('scenario expectations', () => {
  it('race-unsafe loses updates; race-mutex and race-atomic are exact', () => {
    const u = metricsOf(load('race-unsafe'), 'race').at(-1) as { actual: number; expected: number; lost: number }
    expect(u.actual).toBeLessThan(u.expected)
    expect(u.lost).toBe(u.expected - u.actual)
    for (const n of ['race-mutex', 'race-atomic']) {
      const m = metricsOf(load(n), 'race').at(-1) as { actual: number; expected: number; lost: number; final: boolean }
      expect(m.final).toBe(true)
      expect(m.lost).toBe(0)
      expect(m.actual).toBe(m.expected)
    }
  })

  it('prodcons-unsafe shows lost or duplicate items; the safe modes never do', () => {
    const u = metricsOf(load('prodcons-unsafe'), 'buffer').at(-1) as { duplicates: number[]; lost: number[] }
    expect(u.duplicates.length + u.lost.length).toBeGreaterThan(0)
    for (const n of ['prodcons-busy_wait', 'prodcons-semaphore', 'prodcons-monitor']) {
      const m = metricsOf(load(n), 'buffer').at(-1) as { duplicates: number[]; lost: number[]; produced: number; consumed: number; final: boolean }
      expect(m.final).toBe(true)
      expect(m.duplicates).toEqual([])
      expect(m.lost).toEqual([])
      expect(m.consumed).toBe(m.produced)
    }
  })

  it('prodcons-monitor uses conditions', () => {
    const t = typesOf(load('prodcons-monitor'))
    expect(t.has('COND_WAIT') && t.has('COND_WAKE') && t.has('COND_SIGNAL')).toBe(true)
  })

  it('dining-naive-none deadlocks and stays deadlocked until RUN_END stopped', () => {
    const f = load('dining-naive-none')
    expect(typesOf(f).has('DEADLOCK_DETECTED')).toBe(true)
    expect(typesOf(f).has('DEADLOCK_RECOVERED')).toBe(false)
    const wfg = metricsOf(f, 'wfg')
    expect(wfg.some((m) => (m.cycle as number[]).length > 0)).toBe(true)
    expect((f.events.at(-1)?.data as { reason: string }).reason).toBe('stopped')
    const last = wfg.at(-1) as { cycle: number[] }
    expect(last.cycle.length).toBeGreaterThan(0)
  })

  it.each(['dining-naive-kill_victim', 'dining-naive-preempt'])('%s detects, recovers and keeps eating', (name) => {
    const f = load(name)
    const types = f.events.map((e) => e.type)
    const d = types.indexOf('DEADLOCK_DETECTED')
    const r = types.indexOf('DEADLOCK_RECOVERED')
    expect(d).toBeGreaterThanOrEqual(0)
    expect(r).toBeGreaterThan(d)
    const rec = f.events[r].data as { policy: string; resource: string | null }
    expect(rec.policy).toBe(name.endsWith('preempt') ? 'PREEMPT' : 'KILL_VICTIM')
    expect(rec.resource !== null).toBe(name.endsWith('preempt'))
    const after = f.events.slice(r).filter((e) => e.type === 'METRIC' && (e.data as { kind: string }).kind === 'dining')
    const eats = (after.at(-1)?.data as { philosophers: { eatCount: number }[] }).philosophers
    expect(eats.reduce((s, p) => s + p.eatCount, 0)).toBeGreaterThan(0)
    expect((f.events.at(-1)?.data as { reason: string }).reason).toBe('completed')
  })

  it('dining-kill_victim: the victim releases its fork and logs a warning', () => {
    const f = load('dining-naive-kill_victim')
    const r = f.events.findIndex((e) => e.type === 'DEADLOCK_RECOVERED')
    const victim = (f.events[r].data as { victim: number }).victim
    const before = f.events.slice(0, r).reverse()
    const released = before.find((e) => e.type === 'LOCK_RELEASED' && e.threadId === victim)
    expect(released).toBeDefined()
    const logged = f.events.slice(r - 6, r + 6).some(
      (e) => e.type === 'LOG' && e.threadId === victim && (e.data as { level: string }).level === 'warn',
    )
    expect(logged).toBe(true)
  })

  it.each(['dining-ordered', 'dining-waiter', 'dining-try_lock'])('%s never deadlocks', (name) => {
    const f = load(name)
    expect(typesOf(f).has('DEADLOCK_DETECTED')).toBe(false)
    expect(metricsOf(f, 'wfg').every((m) => (m.cycle as number[]).length === 0)).toBe(true)
  })

  it('dining-try_lock logs tryLock timeouts', () => {
    const f = load('dining-try_lock')
    expect(f.events.some((e) => e.type === 'LOG' && (e.data as { message: string }).message === 'tryLock timeout')).toBe(true)
  })

  it('dining-waiter uses the waiter semaphore', () => {
    const f = load('dining-waiter')
    expect(f.events.some((e) => e.type === 'SEM_ACQUIRED' && e.resource === 'waiter')).toBe(true)
  })

  it('rw-reader_preference starves the writers while readers never wait', () => {
    // With the default parameters the readers overlap continuously, so both writers
    // wait for the whole run (the writers are the starved group; readers never wait).
    const m = metricsOf(load('rw-reader_preference'), 'rw').at(-1) as {
      threads: { role: string; totalWaitMs: number }[]
    }
    const writerWaits = m.threads.filter((t) => t.role === 'writer').map((t) => t.totalWaitMs)
    const readerWaits = m.threads.filter((t) => t.role === 'reader').map((t) => t.totalWaitMs)
    expect(Math.min(...writerWaits)).toBeGreaterThan(2 * Math.max(1, ...readerWaits))
  })

  it('timeline-stress has at least 60k events and 16 lanes', () => {
    const f = load('timeline-stress')
    expect(f.events.length).toBeGreaterThanOrEqual(60000)
    const lanes = new Set(f.events.filter((e) => e.type === 'THREAD_START').map((e) => e.threadId))
    expect(lanes.size).toBeGreaterThanOrEqual(16)
  })
})

// Type-level check: the generated objects must satisfy the contract types.
const typeCheck: FixtureFile = {
  name: 'x',
  description: '',
  scenarioId: 'race-counter',
  params: {},
  events: [],
}
void typeCheck
