/**
 * Shared helpers for the fixture generator (F1).
 *
 * The generator simulates each scenario deterministically and records the
 * same event sequences that the Java primitives emit (see contract/events.md
 * section 1). `Rec` owns the global seq counter and the simulated clock.
 */
import type { Event, EventType, FixtureFile, ParamValue, ThreadState } from '../../src/contract'

/** A simulated thread. `id` is the Java threadId, `name` its thread name. */
export interface Thr {
  id: number
  name: string
}

/** Controller thread id: RUN_START / RUN_END and METRIC events are emitted here (no lane). */
export const CONTROLLER_ID = 1
/** Deadlock detector thread id (no lane). */
export const DETECTOR_ID = 2

/** Small, seeded PRNG (mulberry32) so every run of the generator is byte-identical. */
export function rng(seed: number): () => number {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}

export class Rec {
  readonly events: Event[] = []
  private seq = 0
  private tNs = 0
  readonly controller: Thr
  readonly runId: string
  readonly scenarioId: string
  readonly params: Record<string, ParamValue>

  constructor(runId: string, scenarioId: string, params: Record<string, ParamValue>) {
    this.runId = runId
    this.scenarioId = scenarioId
    this.params = params
    this.controller = { id: CONTROLLER_ID, name: `run-${runId}` }
    this.raw(this.controller, 'RUN_START', null, { scenarioId, params }, null)
  }

  /** Move the simulated clock to `ms` milliseconds (never backwards). */
  atMs(ms: number): void {
    this.atNs(ms * 1e6)
  }

  /** Move the simulated clock to `ns` nanoseconds (never backwards). */
  atNs(ns: number): void {
    this.tNs = Math.max(this.tNs, Math.round(ns))
  }

  /** Low-level emit. Prefer the typed helpers below. */
  raw(th: Thr, type: EventType, resource: string | null, data: Record<string, unknown>, state: ThreadState | null): void {
    this.events.push({
      seq: ++this.seq,
      t: this.tNs,
      runId: this.runId,
      threadId: th.id,
      threadName: th.name,
      type,
      resource,
      state,
      data,
    })
  }

  // ----- thread lifecycle (events.md section 1) -----

  /** THREAD_START then STATE RUNNING. */
  start(th: Thr): void {
    this.raw(th, 'THREAD_START', null, {}, null)
    this.state(th, 'RUNNING')
  }

  /** STATE TERMINATED then THREAD_END. */
  end(th: Thr): void {
    this.state(th, 'TERMINATED')
    this.raw(th, 'THREAD_END', null, {}, null)
  }

  state(th: Thr, s: ThreadState): void {
    this.raw(th, 'STATE', null, {}, s)
  }

  // ----- locks -----

  lockRequest(th: Thr, lock: string): void {
    this.raw(th, 'LOCK_REQUEST', lock, {}, null)
  }

  lockAcquired(th: Thr, lock: string, holdCount = 1): void {
    this.raw(th, 'LOCK_ACQUIRED', lock, { holdCount }, null)
  }

  lockReleased(th: Thr, lock: string): void {
    this.raw(th, 'LOCK_RELEASED', lock, {}, null)
  }

  /** LOCK_REQUEST, STATE BLOCKED, LOCK_ACQUIRED, STATE RUNNING (contended lock). */
  lockBlockingAcquire(th: Thr, lock: string): void {
    this.lockRequest(th, lock)
    this.state(th, 'BLOCKED')
    this.lockAcquired(th, lock)
    this.state(th, 'RUNNING')
  }

  // ----- semaphores -----

  semWait(th: Thr, sem: string, permits: number): void {
    this.raw(th, 'SEM_WAIT', sem, { permits }, null)
  }

  semAcquired(th: Thr, sem: string, permits: number): void {
    this.raw(th, 'SEM_ACQUIRED', sem, { permits }, null)
  }

  semRelease(th: Thr, sem: string, permits: number): void {
    this.raw(th, 'SEM_RELEASE', sem, { permits }, null)
  }

  // ----- conditions -----

  condWait(th: Thr, cond: string, lock: string): void {
    this.raw(th, 'COND_WAIT', cond, { lock }, null)
  }

  condWake(th: Thr, cond: string, lock: string): void {
    this.raw(th, 'COND_WAKE', cond, { lock }, null)
  }

  condSignal(th: Thr, cond: string, lock: string, all: boolean): void {
    this.raw(th, 'COND_SIGNAL', cond, { lock, all }, null)
  }

  // ----- shared data -----

  sharedRead(th: Thr, res: string, value: number, sampled = false): void {
    this.raw(th, 'SHARED_READ', res, sampled ? { value, sampled: true } : { value }, null)
  }

  sharedWrite(th: Thr, res: string, value: number, sampled = false): void {
    this.raw(th, 'SHARED_WRITE', res, sampled ? { value, sampled: true } : { value }, null)
  }

  // ----- logs and metrics -----

  log(th: Thr, level: 'info' | 'warn' | 'error', message: string): void {
    this.raw(th, 'LOG', null, { level, message }, null)
  }

  /** METRIC is emitted by the controller thread (no lane). */
  metric(data: Record<string, unknown>): void {
    this.raw(this.controller, 'METRIC', null, data, null)
  }

  /** RUN_END as the last event of the run. */
  finish(reason: 'completed' | 'stopped' | 'error'): void {
    this.raw(this.controller, 'RUN_END', null, { reason }, null)
  }

  /** Builds the FixtureFile for this recording. */
  toFixture(name: string, description: string): FixtureFile {
    return {
      name,
      description,
      scenarioId: this.scenarioId,
      params: this.params,
      events: this.events,
    }
  }
}
