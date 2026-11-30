/**
 * ReadersWriters simulation (readers-writers scenario).
 *
 * Time advances in 1 ms steps. Each access is: think (SLEEPING), request the
 * critical section "db" (LOCK_REQUEST; STATE WAITING if it must wait), enter
 * (LOCK_ACQUIRED with data.mode, STATE RUNNING), access (SHARED_READ /
 * SHARED_WRITE), leave (LOCK_RELEASED). Readers may hold "db" together, which
 * the validator allows when every holder has data.mode "read".
 *
 * Admission policy decides who may enter when the critical section frees up:
 *  - READER_PREFERENCE: readers enter whenever no writer is inside, even if a
 *    writer is waiting, so with overlapping readers a writer can starve.
 *  - WRITER_PREFERENCE: new readers wait while any writer is waiting.
 *  - FAIR: strict FIFO by request order. Nobody jumps the queue.
 */
import { Rec, rng, type Thr } from './core'
import type { FixtureFile, RwMetric } from '../../src/contract'

type RwMode = 'READER_PREFERENCE' | 'WRITER_PREFERENCE' | 'FAIR'

interface RwOpts {
  mode: RwMode
  readers: number
  writers: number
  readMs: number
  writeMs: number
  readerThinkMs: number
  writerThinkMs: number
  durationSec: number
  runId: string
  seed: number
}

type Phase = 'think' | 'waiting' | 'inside' | 'done'

interface Th {
  th: Thr
  role: 'reader' | 'writer'
  phase: Phase
  wakeAt: number
  /** ms when the current wait began */
  waitStart: number
  /** ms when the current access ends */
  endAt: number
  /** request order, used for FIFO admission */
  reqSeq: number
  /** STATE WAITING already emitted for the current wait */
  flagged: boolean
  totalWaitMs: number
  maxWaitMs: number
  accesses: number
}

export function simulateRw(o: RwOpts): Rec {
  const params = {
    mode: o.mode,
    readers: o.readers,
    writers: o.writers,
    readMs: o.readMs,
    writeMs: o.writeMs,
    readerThinkMs: o.readerThinkMs,
    writerThinkMs: o.writerThinkMs,
    durationSec: o.durationSec,
  }
  const rec = new Rec(o.runId, 'readers-writers', params)
  const rnd = rng(o.seed)
  const jitter = (d: number): number => Math.max(1, Math.round(d * (0.5 + rnd())))
  const maxMs = o.durationSec * 1000

  const mk = (th: Thr, role: 'reader' | 'writer'): Th => ({
    th,
    role,
    phase: 'think',
    wakeAt: 0,
    waitStart: 0,
    endAt: 0,
    reqSeq: 0,
    flagged: false,
    totalWaitMs: 0,
    maxWaitMs: 0,
    accesses: 0,
  })
  const ts: Th[] = []
  for (let i = 0; i < o.readers; i++) ts.push(mk({ id: 21 + i, name: `reader-${i}` }, 'reader'))
  for (let i = 0; i < o.writers; i++) ts.push(mk({ id: 41 + i, name: `writer-${i}` }, 'writer'))

  let readersInside = 0
  let writerInside = false
  let version = 0
  let seq = 0

  ts.forEach((t) => {
    rec.start(t.th)
    t.wakeAt = jitter(t.role === 'reader' ? o.readerThinkMs : o.writerThinkMs)
    rec.state(t.th, 'SLEEPING')
  })

  const metric = (): void => {
    const m: RwMetric = {
      kind: 'rw',
      mode: o.mode,
      inside: ts
        .filter((t) => t.phase === 'inside')
        .map((t) => ({ threadId: t.th.id, name: t.th.name, role: t.role })),
      threads: ts.map((t) => ({
        threadId: t.th.id,
        name: t.th.name,
        role: t.role,
        totalWaitMs: t.totalWaitMs,
        maxWaitMs: t.maxWaitMs,
        accesses: t.accesses,
        waiting: t.phase === 'waiting',
      })),
    }
    rec.metric(m as unknown as Record<string, unknown>)
  }

  const canEnter = (t: Th): boolean => {
    if (t.role === 'writer') return !writerInside && readersInside === 0
    if (writerInside) return false
    if (o.mode === 'WRITER_PREFERENCE') return !ts.some((w) => w.role === 'writer' && w.phase === 'waiting')
    return true
  }

  const addWait = (t: Th, waited: number): void => {
    t.totalWaitMs += waited
    t.maxWaitMs = Math.max(t.maxWaitMs, waited)
  }

  const enter = (t: Th, ms: number): void => {
    addWait(t, ms - t.waitStart)
    t.accesses++
    t.phase = 'inside'
    t.flagged = false
    const mode = t.role === 'reader' ? 'read' : 'write'
    if (t.role === 'reader') readersInside++
    else writerInside = true
    rec.raw(t.th, 'LOCK_ACQUIRED', 'db', { holdCount: 1, mode }, null)
    rec.state(t.th, 'RUNNING')
    if (t.role === 'reader') {
      rec.sharedRead(t.th, 'db', version)
      t.endAt = ms + jitter(o.readMs)
    } else {
      version++
      rec.sharedWrite(t.th, 'db', version)
      t.endAt = ms + jitter(o.writeMs)
    }
  }

  const leave = (t: Th, ms: number): void => {
    if (t.role === 'reader') readersInside--
    else writerInside = false
    rec.lockReleased(t.th, 'db')
    t.phase = 'think'
    t.wakeAt = ms + jitter(t.role === 'reader' ? o.readerThinkMs : o.writerThinkMs)
    rec.state(t.th, 'SLEEPING')
  }

  for (let ms = 0; ms <= maxMs + 2000; ms++) {
    rec.atMs(ms)
    let changed = false

    // 1. Accesses that end now leave the critical section.
    for (const t of ts) {
      if (t.phase === 'inside' && ms >= t.endAt) {
        leave(t, ms)
        changed = true
      }
    }

    // 2. Think periods that ended (or the run ended) produce a request or a thread exit.
    for (const t of ts) {
      if (t.phase !== 'think') continue
      if (ms >= maxMs) {
        rec.state(t.th, 'RUNNING')
        t.phase = 'done'
        rec.end(t.th)
        changed = true
        continue
      }
      if (ms < t.wakeAt) continue
      rec.state(t.th, 'RUNNING')
      seq++
      t.reqSeq = seq
      t.waitStart = ms
      t.flagged = false
      rec.lockRequest(t.th, 'db')
      t.phase = 'waiting'
      changed = true
    }

    // 3. Admission. FAIR stops at the first blocked request; the others skip ahead.
    const queue = ts.filter((t) => t.phase === 'waiting').sort((a, b) => a.reqSeq - b.reqSeq)
    for (const t of queue) {
      if (canEnter(t)) {
        enter(t, ms)
        changed = true
      } else if (o.mode === 'FAIR') {
        break
      }
    }

    // 4. Threads still waiting show STATE WAITING once per wait.
    for (const t of ts) {
      if (t.phase === 'waiting' && !t.flagged) {
        t.flagged = true
        rec.state(t.th, 'WAITING')
        changed = true
      }
    }

    if (changed) metric()

    // 5. After the run duration, threads that never got in are ended, charged their wait.
    if (ms >= maxMs) {
      for (const t of ts) {
        if (t.phase === 'waiting') {
          addWait(t, ms - t.waitStart)
          t.phase = 'done'
          rec.end(t.th)
          changed = true
        }
      }
      if (changed) metric()
      if (ts.every((t) => t.phase === 'done')) break
    }
  }

  rec.atMs(maxMs + 2000)
  metric()
  rec.finish('completed')
  return rec
}

const BASE = {
  readers: 5,
  writers: 2,
  readMs: 300,
  writeMs: 200,
  readerThinkMs: 50,
  writerThinkMs: 200,
  durationSec: 30,
}

/** Fixture files for readers-writers: reader preference, writer preference, fair. */
export function readWriteFixtures(): FixtureFile[] {
  const defs: { name: string; desc: string; mode: RwMode; seed: number }[] = [
    {
      name: 'rw-reader_preference',
      desc: 'ReadersWriters READER_PREFERENCE: readers overlap continuously, so a writer waits far longer than the others (starvation). Compare the wait-time bars.',
      mode: 'READER_PREFERENCE',
      seed: 4101,
    },
    {
      name: 'rw-writer_preference',
      desc: 'ReadersWriters WRITER_PREFERENCE: a waiting writer blocks new readers, so readers now wait while writers run.',
      mode: 'WRITER_PREFERENCE',
      seed: 4102,
    },
    {
      name: 'rw-fair',
      desc: 'ReadersWriters FAIR: requests are served in FIFO order, so waits stay similar across readers and writers.',
      mode: 'FAIR',
      seed: 4103,
    },
  ]
  return defs.map((d) =>
    simulateRw({ ...BASE, mode: d.mode, seed: d.seed, runId: `fixture-${d.name}` }).toFixture(d.name, d.desc),
  )
}
