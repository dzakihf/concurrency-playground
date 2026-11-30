/**
 * RaceCounter simulation (race-counter scenario).
 *
 * UNSAFE: every increment is two micro-steps (read, then write). A seeded
 * random scheduler picks one runnable worker per micro-step, so another worker
 * can write between a worker's read and write, which loses an update.
 * Only every sampleEvery-th increment per thread is recorded (sampled: true).
 *
 * MUTEX: an increment runs atomically under the "mutex" lock. Sampled
 * increments emit the LOCK_* and SHARED_* events.
 *
 * ATOMIC: no per-increment events, only thread lifecycle and the final metric.
 */
import { Rec, rng, type Thr } from './core'
import type { FixtureFile } from '../../src/contract'

type RaceMode = 'UNSAFE' | 'MUTEX' | 'ATOMIC'

interface RaceOpts {
  mode: RaceMode
  threads: number
  increments: number
  sampleEvery: number
  /** simulated wall time of the whole run in ms */
  durationMs: number
  seed: number
  runId: string
}

function simulate(o: RaceOpts): Rec {
  const params = {
    mode: o.mode,
    threads: o.threads,
    increments: o.increments,
    injectDelay: false,
    sampleEvery: o.sampleEvery,
  }
  const rec = new Rec(o.runId, 'race-counter', params)
  const pick = rng(o.seed)
  const workers: Thr[] = Array.from({ length: o.threads }, (_, i) => ({ id: 21 + i, name: `worker-${i}` }))
  const durNs = o.durationMs * 1e6
  const expected = o.threads * o.increments
  let counter = 0

  rec.atNs(0)
  workers.forEach((w) => rec.start(w))

  if (o.mode === 'UNSAFE') {
    // Micro-step scheduling: each unfinished worker is in phase 0 (read) or 1 (write).
    const done = new Array<number>(o.threads).fill(0)
    const phase = new Array<number>(o.threads).fill(0)
    const local = new Array<number>(o.threads).fill(0)
    let active = workers.map((_, i) => i)
    const totalSteps = 2 * expected
    let step = 0
    while (active.length > 0) {
      const k = Math.floor(pick() * active.length)
      const i = active[k]
      const w = workers[i]
      const sampled = done[i] % o.sampleEvery === 0
      rec.atNs((step * durNs) / totalSteps)
      if (phase[i] === 0) {
        // READ: copy the shared counter into a thread-local register.
        local[i] = counter
        if (sampled) rec.sharedRead(w, 'counter', counter, true)
        phase[i] = 1
      } else {
        // WRITE: store local+1, possibly overwriting another worker's update.
        counter = local[i] + 1
        if (sampled) rec.sharedWrite(w, 'counter', counter, true)
        phase[i] = 0
        done[i]++
        if (done[i] === o.increments) {
          rec.end(w)
          active = active.filter((x) => x !== i)
        }
      }
      step++
    }
  } else if (o.mode === 'MUTEX') {
    // Each increment is atomic under the mutex, so no interleaving inside it.
    const done = new Array<number>(o.threads).fill(0)
    let active = workers.map((_, i) => i)
    const totalSteps = expected
    let step = 0
    while (active.length > 0) {
      const k = Math.floor(pick() * active.length)
      const i = active[k]
      const w = workers[i]
      rec.atNs((step * durNs) / totalSteps)
      const sampled = done[i] % o.sampleEvery === 0
      if (sampled) {
        rec.raw(w, 'LOCK_REQUEST', 'mutex', { sampled: true }, null)
        rec.raw(w, 'LOCK_ACQUIRED', 'mutex', { holdCount: 1, sampled: true }, null)
        rec.sharedRead(w, 'counter', counter, true)
      }
      counter++
      if (sampled) {
        rec.sharedWrite(w, 'counter', counter, true)
        rec.raw(w, 'LOCK_RELEASED', 'mutex', { sampled: true }, null)
      }
      done[i]++
      if (done[i] === o.increments) {
        rec.end(w)
        active = active.filter((x) => x !== i)
      }
      step++
    }
  } else {
    // ATOMIC: the hardware increment is indivisible, so only lifecycle events are recorded.
    counter = expected
    rec.atMs(o.durationMs * 0.5)
    workers.forEach((w) => rec.end(w))
  }

  rec.atNs(durNs)
  rec.metric({
    kind: 'race',
    mode: o.mode,
    expected,
    actual: counter,
    lost: expected - counter,
    final: true,
  })
  rec.finish('completed')
  return rec
}

const BASE = { threads: 8, increments: 1000000, sampleEvery: 5000, durationMs: 8000 }

/** Fixture files for race-counter: unsafe, mutex, atomic. */
export function raceFixtures(): FixtureFile[] {
  const unsafe = simulate({ ...BASE, mode: 'UNSAFE', seed: 1101, runId: 'fixture-race-unsafe' })
  const mutex = simulate({ ...BASE, mode: 'MUTEX', seed: 1102, runId: 'fixture-race-mutex' })
  const atomic = simulate({ ...BASE, mode: 'ATOMIC', seed: 1103, runId: 'fixture-race-atomic' })
  return [
    unsafe.toFixture(
      'race-unsafe',
      'RaceCounter UNSAFE, 8 threads x 1,000,000 increments. Read and write are separate steps, so updates are lost (actual < expected). Only every 5000th increment is recorded.',
    ),
    mutex.toFixture(
      'race-mutex',
      'RaceCounter MUTEX, 8 threads x 1,000,000 increments. Each increment runs under the mutex, so the result is exact.',
    ),
    atomic.toFixture(
      'race-atomic',
      'RaceCounter ATOMIC, 8 threads x 1,000,000 increments using an atomic counter. The result is exact and no per-increment events are recorded.',
    ),
  ]
}

/** Large stream (>= 60k events, 16 threads) used by the timeline performance check. */
export function raceStress(): FixtureFile {
  const rec = simulate({
    mode: 'UNSAFE',
    threads: 16,
    increments: 1000000,
    sampleEvery: 500,
    durationMs: 30000,
    seed: 1199,
    runId: 'fixture-timeline-stress',
  })
  return rec.toFixture(
    'timeline-stress',
    'Stress stream: RaceCounter UNSAFE with 16 threads, sampled every 500th increment (about 64k events) for the timeline performance check.',
  )
}
