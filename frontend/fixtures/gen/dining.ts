/**
 * DiningPhilosophers simulation (dining-philosophers scenario).
 *
 * Time advances in 1 ms steps. Philosopher i uses fork-i (left) and
 * fork-((i+1) mod n) (right). Modes:
 *  - NAIVE: left, delay, then right. All philosophers can hold their left fork
 *    and wait for the right one, which is a cycle (deadlock).
 *  - ORDERED: always take the lower-numbered fork first, which breaks the cycle.
 *  - WAITER: a semaphore "waiter" with n-1 permits limits who may sit down.
 *  - TRY_LOCK: the second fork is taken with a 100 ms tryLock; on timeout the
 *    philosopher releases the first fork and backs off randomly.
 *
 * Deadlock detector (thread "deadlock-detector-<runId>") polls every 200 ms,
 * emits METRIC wfg, DEADLOCK_DETECTED once per cycle, and applies the recovery
 * policy: KILL_VICTIM interrupts the victim, PREEMPT forces one fork free.
 */
import { DETECTOR_ID, Rec, rng, type Thr } from './core'
import type { FixtureFile, WaitEdge, WfgNode } from '../../src/contract'

type DiningMode = 'NAIVE' | 'ORDERED' | 'WAITER' | 'TRY_LOCK'
type Recovery = 'NONE' | 'KILL_VICTIM' | 'PREEMPT'

interface DiningOpts {
  mode: DiningMode
  recovery: Recovery
  philosophers: number
  thinkMs: number
  eatMs: number
  forkDelayMs: number
  durationSec: number
  runId: string
  seed: number
}

type Phase = 'think' | 'hungry' | 'acq1' | 'delay' | 'acq2' | 'eat' | 'release' | 'backoff'

interface Ph {
  i: number
  th: Thr
  first: number
  second: number
  phase: Phase
  sleepUntil: number | null
  eatCount: number
  holds: number[]
  /** fork index this philosopher is blocked on, or null */
  waitingFork: number | null
  /** tryLock deadline in ms (TRY_LOCK only) */
  deadline: number
  semBlocked: boolean
}

const TRY_TIMEOUT_MS = 100

export function simulateDining(o: DiningOpts): Rec {
  const params = {
    mode: o.mode,
    recovery: o.recovery,
    philosophers: o.philosophers,
    thinkMs: o.thinkMs,
    eatMs: o.eatMs,
    forkDelayMs: o.forkDelayMs,
    durationSec: o.durationSec,
  }
  const rec = new Rec(o.runId, 'dining-philosophers', params)
  const rnd = rng(o.seed)
  const n = o.philosophers
  const detector: Thr = { id: DETECTOR_ID, name: `deadlock-detector-${o.runId}` }

  const holder: (number | null)[] = new Array<number | null>(n).fill(null)
  const waiter = { permits: n - 1 }
  const jitter = (d: number): number => Math.round(d * (0.5 + rnd()))
  const forkRes = (f: number): string => `fork-${f}`

  const phs: Ph[] = []
  for (let i = 0; i < n; i++) {
    const right = (i + 1) % n
    const ordered = o.mode === 'ORDERED'
    phs.push({
      i,
      th: { id: 21 + i, name: `philosopher-${i}` },
      first: ordered ? Math.min(i, right) : i,
      second: ordered ? Math.max(i, right) : right,
      phase: 'think',
      sleepUntil: null,
      eatCount: 0,
      holds: [],
      waitingFork: null,
      deadline: 0,
      semBlocked: false,
    })
  }
  phs.forEach((p) => rec.start(p.th))
  // Every philosopher starts with a think period.
  phs.forEach((p) => {
    p.sleepUntil = Math.max(1, o.thinkMs) // identical start: all philosophers grab their left fork together
    rec.state(p.th, 'SLEEPING')
  })

  let lastMetric = ''
  const emitDining = (): void => {
    const metric = {
      kind: 'dining',
      mode: o.mode,
      n,
      philosophers: phs.map((p) => ({
        index: p.i,
        threadId: p.th.id,
        name: p.th.name,
        state: p.phase === 'think' ? 'THINKING' : p.phase === 'eat' || p.phase === 'release' ? 'EATING' : 'HUNGRY',
        eatCount: p.eatCount,
      })),
      forks: holder.map((h, f) => ({ index: f, resource: forkRes(f), holder: h })),
    }
    const key = JSON.stringify(metric)
    if (key !== lastMetric) {
      lastMetric = key
      rec.metric(metric)
    }
  }

  const sleepFor = (p: Ph, ms: number, d: number): void => {
    p.sleepUntil = ms + Math.max(1, d)
    rec.state(p.th, 'SLEEPING')
  }

  /** Tries to take a fork. Returns 'got', 'wait' or 'timeout' (tryLock only). */
  const grab = (p: Ph, f: number, ms: number, tryMode: boolean): 'got' | 'wait' | 'timeout' => {
    const res = forkRes(f)
    if (p.waitingFork === f) {
      if (holder[f] === null) {
        holder[f] = p.i
        p.holds.push(f)
        p.waitingFork = null
        rec.lockAcquired(p.th, res, 1)
        rec.state(p.th, 'RUNNING')
        emitDining()
        return 'got'
      }
      if (tryMode && ms >= p.deadline) {
        p.waitingFork = null
        rec.state(p.th, 'RUNNING')
        rec.raw(p.th, 'LOG', res, { level: 'info', message: 'tryLock timeout' }, null)
        return 'timeout'
      }
      return 'wait'
    }
    rec.lockRequest(p.th, res)
    if (holder[f] === null) {
      holder[f] = p.i
      p.holds.push(f)
      rec.lockAcquired(p.th, res, 1)
      emitDining()
      return 'got'
    }
    // Contended: BLOCKED until the owner releases (or the tryLock deadline passes).
    rec.state(p.th, 'BLOCKED')
    p.waitingFork = f
    p.deadline = ms + TRY_TIMEOUT_MS
    emitDining()
    return 'wait'
  }

  /** Waiter semaphore (WAITER mode): SEM_WAIT -> [BLOCKED] -> SEM_ACQUIRED -> [RUNNING]. */
  const takeWaiter = (p: Ph): boolean => {
    if (!p.semBlocked) {
      if (waiter.permits > 0) {
        rec.semWait(p.th, 'waiter', waiter.permits)
        waiter.permits--
        rec.semAcquired(p.th, 'waiter', waiter.permits)
        return true
      }
      rec.semWait(p.th, 'waiter', 0)
      rec.state(p.th, 'BLOCKED')
      p.semBlocked = true
      return false
    }
    if (waiter.permits > 0) {
      waiter.permits--
      rec.semAcquired(p.th, 'waiter', waiter.permits)
      rec.state(p.th, 'RUNNING')
      p.semBlocked = false
      return true
    }
    return false
  }

  const releaseAll = (p: Ph): void => {
    for (const f of p.holds) {
      holder[f] = null
      rec.lockReleased(p.th, forkRes(f))
    }
    p.holds = []
    if (o.mode === 'WAITER') {
      waiter.permits++
      rec.semRelease(p.th, 'waiter', waiter.permits)
    }
    emitDining()
  }

  /** Wait-for graph: waiter -> owner of the fork it is blocked on. */
  const buildGraph = (): { nodes: WfgNode[]; edges: WaitEdge[]; cycle: number[] } => {
    const edges: WaitEdge[] = []
    const involved = new Set<number>()
    for (const p of phs) {
      if (p.holds.length > 0) involved.add(p.i)
      // TRY_LOCK waits are timed, so they cannot take part in a permanent deadlock cycle.
      if (p.waitingFork !== null && !(o.mode === 'TRY_LOCK' && p.phase === 'acq2')) {
        involved.add(p.i)
        const owner = holder[p.waitingFork]
        if (owner !== null) {
          involved.add(owner)
          edges.push({
            from: p.th.id,
            fromName: p.th.name,
            to: phs[owner].th.id,
            toName: phs[owner].th.name,
            resource: forkRes(p.waitingFork),
          })
        }
      }
    }
    const nodes: WfgNode[] = [...involved].sort((a, b) => a - b).map((i) => ({ id: phs[i].th.id, name: phs[i].th.name }))
    // Each philosopher waits for at most one fork, so following owners finds any cycle.
    const nextOf = (i: number): number | null => {
      const w = phs[i].waitingFork
      if (w === null || (o.mode === 'TRY_LOCK' && phs[i].phase === 'acq2')) return null
      return holder[w]
    }
    let cycle: number[] = []
    for (const s of phs) {
      if (nextOf(s.i) === null) continue
      const path: number[] = []
      let cur: number | null = s.i
      while (cur !== null && !path.includes(cur)) {
        path.push(cur)
        cur = nextOf(cur)
      }
      if (cur !== null) {
        cycle = path.slice(path.indexOf(cur)).map((i) => phs[i].th.id)
        break
      }
    }
    return { nodes, edges, cycle }
  }

  /** Victim: the cycle member with the fewest meals (ties: lowest index). */
  const pickVictim = (cycle: number[]): Ph => {
    const members = phs.filter((p) => cycle.includes(p.th.id))
    return members.reduce((best, p) => (p.eatCount < best.eatCount ? p : best))
  }

  const recover = (v: Ph, policy: 'KILL_VICTIM' | 'PREEMPT', ms: number): void => {
    // Victim is blocked (or about to be): interrupted lock attempt, then release its held fork.
    const forced = v.holds[0] ?? v.first
    rec.state(v.th, 'RUNNING')
    if (policy === 'KILL_VICTIM') {
      // Interrupted lock attempt: no LOCK_ACQUIRED for the fork it was waiting for.
      v.waitingFork = null
      v.semBlocked = false
      for (const f of v.holds) {
        holder[f] = null
        rec.lockReleased(v.th, forkRes(f))
      }
      v.holds = []
      rec.log(v.th, 'warn', `${v.th.name} was chosen as deadlock victim (KILL_VICTIM): releasing ${forkRes(forced)} and restarting`)
    } else {
      // PREEMPT: force-release the victim's fork; the waiter behind it can proceed.
      holder[forced] = null
      v.holds = v.holds.filter((f) => f !== forced)
      rec.lockReleased(v.th, forkRes(forced))
      v.waitingFork = null
      rec.log(v.th, 'warn', `${forkRes(forced)} was preempted from ${v.th.name} (PREEMPT): restarting philosopher`)
    }
    rec.raw(
      detector,
      'DEADLOCK_RECOVERED',
      policy === 'PREEMPT' ? forkRes(forced) : null,
      {
        victim: v.th.id,
        victimName: v.th.name,
        policy,
        resource: policy === 'PREEMPT' ? forkRes(forced) : null,
      },
      null,
    )
    v.phase = 'backoff'
    sleepFor(v, ms, jitter(200))
    emitDining()
  }

  let reported = false
  const maxMs = o.durationSec * 1000
  let ms = 0
  for (; ms <= maxMs; ms++) {
    rec.atMs(ms)

    if (ms > 0 && ms % 200 === 0) {
      const g = buildGraph()
      rec.raw(detector, 'METRIC', null, { kind: 'wfg', nodes: g.nodes, edges: g.edges, cycle: g.cycle }, null)
      if (g.cycle.length > 0 && !reported) {
        reported = true
        rec.raw(detector, 'DEADLOCK_DETECTED', null, { cycle: g.cycle, edges: g.edges, nodes: g.nodes, policy: o.recovery }, null)
        if (o.recovery !== 'NONE') recover(pickVictim(g.cycle), o.recovery, ms)
      } else if (g.cycle.length === 0) {
        reported = false
      }
    }

    for (const p of phs) {
      if (p.sleepUntil !== null) {
        if (ms < p.sleepUntil) continue
        p.sleepUntil = null
        rec.state(p.th, 'RUNNING')
        // Wake-up transitions for each sleep kind.
        if (p.phase === 'think') p.phase = 'hungry'
        else if (p.phase === 'delay') p.phase = 'acq2'
        else if (p.phase === 'eat') p.phase = 'release'
        else if (p.phase === 'backoff') p.phase = 'hungry'
        emitDining()
      }

      if (p.phase === 'hungry') {
        if (o.mode === 'WAITER' && !takeWaiter(p)) continue
        p.phase = 'acq1'
        emitDining()
      }
      if (p.phase === 'acq1') {
        if (grab(p, p.first, ms, false) !== 'got') continue
        p.phase = 'delay'
        sleepFor(p, ms, o.forkDelayMs) // hold the first fork while waiting for the second
        emitDining()
        continue
      }
      if (p.phase === 'acq2') {
        const r = grab(p, p.second, ms, o.mode === 'TRY_LOCK')
        if (r === 'wait') continue
        if (r === 'timeout') {
          // tryLock failed: release the first fork and back off randomly.
          releaseAll(p)
          p.phase = 'backoff'
          sleepFor(p, ms, jitter(150))
          continue
        }
        p.phase = 'eat'
        p.eatCount++
        sleepFor(p, ms, jitter(o.eatMs))
        emitDining()
        continue
      }
      if (p.phase === 'release') {
        releaseAll(p)
        p.phase = 'think'
        sleepFor(p, ms, jitter(o.thinkMs))
        emitDining()
      }
    }
  }

  // Stop every philosopher at the end of the run.
  rec.atMs(maxMs)
  for (const p of phs) rec.end(p.th)
  emitDining()
  rec.finish(o.recovery === 'NONE' && o.mode === 'NAIVE' ? 'stopped' : 'completed')
  return rec
}

const BASE = {
  philosophers: 5,
  thinkMs: 100,
  eatMs: 100,
  forkDelayMs: 50,
  durationSec: 60,
}

/** Fixture files for dining-philosophers (one per mode and recovery policy). */
export function diningFixtures(): FixtureFile[] {
  const defs: { name: string; desc: string; mode: DiningMode; recovery: Recovery; seed: number }[] = [
    {
      name: 'dining-naive-none',
      desc: 'DiningPhilosophers NAIVE with recovery NONE: all philosophers take the left fork and wait for the right one. The wait-for graph shows a cycle, and the run stays deadlocked.',
      mode: 'NAIVE',
      recovery: 'NONE',
      seed: 3101,
    },
    {
      name: 'dining-naive-kill_victim',
      desc: 'DiningPhilosophers NAIVE with KILL_VICTIM: the deadlock is detected, the victim releases its fork and restarts, and the meals continue.',
      mode: 'NAIVE',
      recovery: 'KILL_VICTIM',
      seed: 3102,
    },
    {
      name: 'dining-naive-preempt',
      desc: 'DiningPhilosophers NAIVE with PREEMPT: the deadlock is detected and one fork is forcibly released from a cycle member, after which the meals continue.',
      mode: 'NAIVE',
      recovery: 'PREEMPT',
      seed: 3103,
    },
    {
      name: 'dining-ordered',
      desc: 'DiningPhilosophers ORDERED: every philosopher takes the lower-numbered fork first, so no cycle can form.',
      mode: 'ORDERED',
      recovery: 'NONE',
      seed: 3104,
    },
    {
      name: 'dining-waiter',
      desc: 'DiningPhilosophers WAITER: a semaphore with n-1 permits lets at most n-1 philosophers sit down, so a cycle cannot form.',
      mode: 'WAITER',
      recovery: 'NONE',
      seed: 3105,
    },
    {
      name: 'dining-try_lock',
      desc: 'DiningPhilosophers TRY_LOCK: the second fork is taken with a timed tryLock. Timeouts release the first fork and back off, so the run never deadlocks.',
      mode: 'TRY_LOCK',
      recovery: 'NONE',
      seed: 3106,
    },
  ]
  return defs.map((d) =>
    simulateDining({ ...BASE, mode: d.mode, recovery: d.recovery, seed: d.seed, runId: `fixture-${d.name}` }).toFixture(
      d.name,
      d.desc,
    ),
  )
}
