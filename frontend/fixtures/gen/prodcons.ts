/**
 * ProducerConsumer simulation (producer-consumer scenario).
 *
 * Time advances in 1 ms steps. Every actor (producer or consumer) either
 * sleeps (STATE SLEEPING), retries a blocked operation, or completes one
 * buffer operation. Each mode uses the event sequences from events.md:
 *  - UNSAFE: no synchronization. Producers overwrite occupied slots (lost
 *    items). Consumers read a slot, sleep, then clear it, so two consumers can
 *    take the same item (duplicates).
 *  - BUSY_WAIT: a mutex, and a full or empty buffer is polled every 5 ms.
 *  - SEMAPHORE: empty-slots / full-slots semaphores plus a mutex.
 *  - MONITOR: one lock with not-full / not-empty conditions.
 */
import { Rec, rng, type Thr } from './core'
import type { FixtureFile } from '../../src/contract'

type PcMode = 'UNSAFE' | 'BUSY_WAIT' | 'SEMAPHORE' | 'MONITOR'

interface PcOpts {
  mode: PcMode
  producers: number
  consumers: number
  bufferSize: number
  itemsPerProducer: number
  produceMs: number
  consumeMs: number
  durationSec: number
  runId: string
  seed: number
}

interface Sem {
  name: string
  permits: number
}

interface Actor {
  th: Thr
  isProducer: boolean
  done: boolean
  /** phase for producers: 'produce' | 'put'; consumers: 'take' */
  phase: 'produce' | 'put' | 'take'
  sleepUntil: number | null
  retryAt: number
  /** blocked on a semaphore name or condition name, or null */
  blocked: string | null
  item: number
  made: number
  consuming: boolean
  pendingIdx: number
  pendingItem: number
}

function newActor(th: Thr, isProducer: boolean): Actor {
  return {
    th,
    isProducer,
    done: false,
    phase: isProducer ? 'produce' : 'take',
    sleepUntil: null,
    retryAt: 0,
    blocked: null,
    item: 0,
    made: 0,
    consuming: false,
    pendingIdx: -1,
    pendingItem: 0,
  }
}

export function simulateProdCons(o: PcOpts): Rec {
  const params = {
    mode: o.mode,
    producers: o.producers,
    consumers: o.consumers,
    bufferSize: o.bufferSize,
    itemsPerProducer: o.itemsPerProducer,
    produceMs: o.produceMs,
    consumeMs: o.consumeMs,
    durationSec: o.durationSec,
  }
  const rec = new Rec(o.runId, 'producer-consumer', params)
  const jitter = rng(o.seed) // reserved for deterministic tie-breaking variety
  void jitter

  const cap = o.bufferSize
  const slots: (number | null)[] = new Array<number | null>(cap).fill(null)
  let head = 0
  let tail = 0
  let count = 0
  let produced = 0
  let consumed = 0
  let nextItem = 1
  let producersFinished = 0
  const consumedIds = new Map<number, number>()
  const lostIds = new Set<number>()
  const emptyS: Sem = { name: 'empty-slots', permits: cap }
  const fullS: Sem = { name: 'full-slots', permits: 0 }
  const allProducersDone = (): boolean => producersFinished === o.producers

  const actors: Actor[] = []
  for (let i = 0; i < o.producers; i++) actors.push(newActor({ id: 21 + i, name: `producer-${i}` }, true))
  for (let i = 0; i < o.consumers; i++) actors.push(newActor({ id: 41 + i, name: `consumer-${i}` }, false))
  actors.forEach((a) => rec.start(a.th))

  const emitBuffer = (final: boolean): void => {
    const dups = [...consumedIds.entries()].filter(([, n]) => n > 1).map(([id]) => id).sort((x, y) => x - y)
    rec.metric({
      kind: 'buffer',
      mode: o.mode,
      capacity: cap,
      slots: [...slots],
      produced,
      consumed,
      duplicates: dups,
      lost: [...lostIds].sort((x, y) => x - y),
      final,
    })
  }

  // ---- semaphore helper: SEM_WAIT -> [BLOCKED] -> SEM_ACQUIRED -> [RUNNING] ----
  const semTake = (a: Actor, s: Sem): boolean => {
    if (a.blocked === null) {
      if (s.permits > 0) {
        rec.semWait(a.th, s.name, s.permits)
        s.permits--
        rec.semAcquired(a.th, s.name, s.permits)
        return true
      }
      rec.semWait(a.th, s.name, 0)
      rec.state(a.th, 'BLOCKED')
      a.blocked = s.name
      return false
    }
    if (s.permits > 0) {
      s.permits--
      rec.semAcquired(a.th, s.name, s.permits)
      rec.state(a.th, 'RUNNING')
      a.blocked = null
      return true
    }
    return false
  }

  // ---- UNSAFE: no locks at all ----
  const putUnsafe = (a: Actor): boolean => {
    const old = slots[tail]
    if (old !== null) lostIds.add(old) // overwritten before anyone consumed it
    slots[tail] = a.item
    tail = (tail + 1) % cap
    produced++
    emitBuffer(false)
    return true
  }
  const takeUnsafe = (a: Actor): 'exit' | boolean => {
    if (allProducersDone() && slots.every((s) => s === null)) return 'exit'
    if (slots[head] === null) {
      // Skip an empty head slot so the stream keeps moving (the bug is still visible).
      if (slots.some((s) => s !== null)) head = (head + 1) % cap
      return false
    }
    const item = slots[head] as number
    a.pendingIdx = head
    a.pendingItem = item
    consumedIds.set(item, (consumedIds.get(item) ?? 0) + 1)
    consumed++
    emitBuffer(false)
    return true
  }
  const finishUnsafeConsume = (a: Actor): void => {
    // Check-then-act: clear only if the slot still holds the item we read.
    if (slots[a.pendingIdx] === a.pendingItem) slots[a.pendingIdx] = null
    if (head === a.pendingIdx) head = (head + 1) % cap
    emitBuffer(false)
  }

  // ---- BUSY_WAIT: a mutex around a polling loop ----
  const putBusy = (a: Actor): boolean => {
    rec.lockRequest(a.th, 'mutex')
    rec.lockAcquired(a.th, 'mutex')
    if (count === cap) {
      rec.lockReleased(a.th, 'mutex')
      return false // spin: retry in 5 ms
    }
    slots[tail] = a.item
    tail = (tail + 1) % cap
    count++
    produced++
    rec.lockReleased(a.th, 'mutex')
    emitBuffer(false)
    return true
  }
  const takeBusy = (a: Actor): 'exit' | boolean => {
    rec.lockRequest(a.th, 'mutex')
    rec.lockAcquired(a.th, 'mutex')
    if (count === 0) {
      rec.lockReleased(a.th, 'mutex')
      return allProducersDone() ? 'exit' : false
    }
    const item = slots[head] as number
    slots[head] = null
    head = (head + 1) % cap
    count--
    consumed++
    consumedIds.set(item, (consumedIds.get(item) ?? 0) + 1)
    rec.lockReleased(a.th, 'mutex')
    emitBuffer(false)
    a.pendingItem = item
    return true
  }

  // ---- SEMAPHORE: empty-slots, full-slots, mutex ----
  const putSem = (a: Actor): boolean => {
    if (!semTake(a, emptyS)) return false
    rec.lockRequest(a.th, 'mutex')
    rec.lockAcquired(a.th, 'mutex')
    slots[tail] = a.item
    tail = (tail + 1) % cap
    count++
    produced++
    rec.lockReleased(a.th, 'mutex')
    rec.semRelease(a.th, fullS.name, ++fullS.permits)
    emitBuffer(false)
    return true
  }
  const takeSem = (a: Actor): 'exit' | boolean => {
    if (allProducersDone() && fullS.permits === 0) {
      if (a.blocked !== null) rec.state(a.th, 'RUNNING')
      a.blocked = null
      return 'exit'
    }
    if (!semTake(a, fullS)) return false
    rec.lockRequest(a.th, 'mutex')
    rec.lockAcquired(a.th, 'mutex')
    const item = slots[head] as number
    slots[head] = null
    head = (head + 1) % cap
    count--
    consumed++
    consumedIds.set(item, (consumedIds.get(item) ?? 0) + 1)
    rec.lockReleased(a.th, 'mutex')
    rec.semRelease(a.th, emptyS.name, ++emptyS.permits)
    emitBuffer(false)
    a.pendingItem = item
    return true
  }

  // ---- MONITOR: one lock and two condition variables ----
  const putMon = (a: Actor): boolean => {
    if (a.blocked !== null) {
      if (count === cap) return false
      rec.condWake(a.th, 'not-full', 'monitor')
      rec.lockAcquired(a.th, 'monitor')
      rec.state(a.th, 'RUNNING')
      a.blocked = null
    } else {
      rec.lockRequest(a.th, 'monitor')
      rec.lockAcquired(a.th, 'monitor')
    }
    if (count === cap) {
      // await(): release the monitor and sleep until notFull is signalled.
      rec.condWait(a.th, 'not-full', 'monitor')
      rec.lockReleased(a.th, 'monitor')
      rec.state(a.th, 'WAITING')
      a.blocked = 'not-full'
      return false
    }
    slots[tail] = a.item
    tail = (tail + 1) % cap
    count++
    produced++
    rec.condSignal(a.th, 'not-empty', 'monitor', false)
    rec.lockReleased(a.th, 'monitor')
    emitBuffer(false)
    return true
  }
  const takeMon = (a: Actor): 'exit' | boolean => {
    if (a.blocked !== null) {
      if (count === 0 && !allProducersDone()) return false
      rec.condWake(a.th, 'not-empty', 'monitor')
      rec.lockAcquired(a.th, 'monitor')
      rec.state(a.th, 'RUNNING')
      a.blocked = null
    } else {
      rec.lockRequest(a.th, 'monitor')
      rec.lockAcquired(a.th, 'monitor')
    }
    if (count === 0) {
      if (allProducersDone()) {
        rec.lockReleased(a.th, 'monitor')
        return 'exit'
      }
      rec.condWait(a.th, 'not-empty', 'monitor')
      rec.lockReleased(a.th, 'monitor')
      rec.state(a.th, 'WAITING')
      a.blocked = 'not-empty'
      return false
    }
    const item = slots[head] as number
    slots[head] = null
    head = (head + 1) % cap
    count--
    consumed++
    consumedIds.set(item, (consumedIds.get(item) ?? 0) + 1)
    rec.condSignal(a.th, 'not-full', 'monitor', false)
    rec.lockReleased(a.th, 'monitor')
    emitBuffer(false)
    a.pendingItem = item
    return true
  }

  const put = (a: Actor): boolean => {
    if (o.mode === 'UNSAFE') return putUnsafe(a)
    if (o.mode === 'BUSY_WAIT') return putBusy(a)
    if (o.mode === 'SEMAPHORE') return putSem(a)
    return putMon(a)
  }
  const take = (a: Actor): 'exit' | boolean => {
    if (o.mode === 'UNSAFE') return takeUnsafe(a)
    if (o.mode === 'BUSY_WAIT') return takeBusy(a)
    if (o.mode === 'SEMAPHORE') return takeSem(a)
    return takeMon(a)
  }

  /** Starts a sleep (STATE SLEEPING). Returns false when d is 0 (no sleep needed). */
  const sleep = (a: Actor, ms: number, d: number): boolean => {
    if (d <= 0) return false
    a.sleepUntil = ms + d
    rec.state(a.th, 'SLEEPING')
    return true
  }

  const endActor = (a: Actor): void => {
    a.done = true
    rec.end(a.th)
  }

  const maxMs = o.durationSec * 1000
  let ms = 0
  for (; ms <= maxMs; ms++) {
    rec.atMs(ms)
    for (const a of actors) {
      if (a.done || ms < a.retryAt) continue
      if (a.sleepUntil !== null) {
        if (ms < a.sleepUntil) continue
        a.sleepUntil = null
        rec.state(a.th, 'RUNNING')
        if (!a.isProducer && a.consuming) {
          a.consuming = false
          if (o.mode === 'UNSAFE') finishUnsafeConsume(a)
        }
      }
      if (a.isProducer) {
        if (a.phase === 'produce') {
          a.phase = 'put'
          if (sleep(a, ms, o.produceMs)) continue
        }
        if (a.item === 0) a.item = nextItem++
        if (put(a)) {
          a.made++
          a.item = 0
          a.phase = 'produce'
          if (a.made === o.itemsPerProducer) {
            producersFinished++
            endActor(a)
          }
        } else {
          a.retryAt = ms + (o.mode === 'BUSY_WAIT' ? 5 : 1)
        }
      } else {
        const r = take(a)
        if (r === 'exit') {
          endActor(a)
        } else if (r) {
          a.consuming = true
          // Consume: sleep consumeMs, then finish the consume (unsafe clears the slot).
          if (!sleep(a, ms, o.consumeMs)) {
            a.consuming = false
            if (o.mode === 'UNSAFE') finishUnsafeConsume(a)
          }
        } else {
          a.retryAt = ms + (o.mode === 'BUSY_WAIT' ? 5 : 1)
        }
      }
    }
    if (actors.every((a) => a.done)) break
  }

  // Stop threads that did not finish within durationSec.
  for (const a of actors) if (!a.done) endActor(a)
  rec.atMs(ms)
  emitBuffer(true)
  rec.finish('completed')
  return rec
}

const BASE = {
  producers: 2,
  consumers: 2,
  bufferSize: 5,
  itemsPerProducer: 30,
  produceMs: 100,
  consumeMs: 150,
  durationSec: 60,
}

/** Fixture files for producer-consumer: unsafe, busy_wait, semaphore, monitor. */
export function prodConsFixtures(): FixtureFile[] {
  const modes: { mode: PcMode; name: string; desc: string; seed: number }[] = [
    {
      mode: 'UNSAFE',
      name: 'prodcons-unsafe',
      desc: 'ProducerConsumer UNSAFE: no synchronization. Producers overwrite unconsumed slots (lost items) and consumers can take the same item (duplicates).',
      seed: 2101,
    },
    {
      mode: 'BUSY_WAIT',
      name: 'prodcons-busy_wait',
      desc: 'ProducerConsumer BUSY_WAIT: a mutex with polling loops. Correct, but threads spin while the buffer is full or empty.',
      seed: 2102,
    },
    {
      mode: 'SEMAPHORE',
      name: 'prodcons-semaphore',
      desc: 'ProducerConsumer SEMAPHORE: empty-slots and full-slots semaphores plus a mutex. No lost or duplicate items.',
      seed: 2103,
    },
    {
      mode: 'MONITOR',
      name: 'prodcons-monitor',
      desc: 'ProducerConsumer MONITOR: one lock with not-full and not-empty conditions. Shows COND_WAIT, COND_WAKE and COND_SIGNAL.',
      seed: 2104,
    },
  ]
  return modes.map((m) =>
    simulateProdCons({ ...BASE, mode: m.mode, seed: m.seed, runId: `fixture-${m.name}` }).toFixture(m.name, m.desc),
  )
}
