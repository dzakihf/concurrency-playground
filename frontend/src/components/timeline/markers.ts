import type { Event, EventType } from '@/contract'

/** Event types drawn as markers on a lane. */
export const MARKER_TYPES: ReadonlySet<EventType> = new Set<EventType>([
  'LOCK_ACQUIRED', 'LOCK_RELEASED', 'SEM_ACQUIRED', 'SEM_RELEASE', 'COND_SIGNAL',
])

const EMPTY: readonly Event[] = []

/** index range [lo, hi) of events with t in [t0, t1] in a t-sorted array */
export function rangeOf(arr: readonly Event[], t0: number, t1: number): [number, number] {
  let lo = 0, hi = arr.length
  while (lo < hi) { const m = (lo + hi) >>> 1; if (arr[m].t < t0) lo = m + 1; else hi = m }
  const first = lo
  hi = arr.length
  while (lo < hi) { const m = (lo + hi) >>> 1; if (arr[m].t <= t1) lo = m + 1; else hi = m }
  return [first, lo]
}

function insertSorted(arr: Event[], e: Event): void {
  let hi = arr.length
  if (hi === 0 || arr[hi - 1].t <= e.t) { arr.push(e); return }
  let lo = 0
  while (lo < hi) { const m = (lo + hi) >>> 1; if (arr[m].t <= e.t) lo = m + 1; else hi = m }
  arr.splice(lo, 0, e)
}

/**
 * Incremental per-thread marker index. `sync` only processes events appended since the last call;
 * if the array shrank, the run changed, or the head changed it rebuilds. Per-thread arrays are
 * kept sorted by t (binary insertion; plain push in the usual append case).
 */
export class MarkerIndex {
  private byThread = new Map<number, Event[]>()
  /** deadlock markers span all lanes */
  private deadlocks: Event[] = []
  private processed = 0
  private lastSeq = -1
  private runId: string | null = null
  private firstSeq = -1

  sync(events: Event[]): void {
    const runId = events.length ? events[0].runId : null
    const firstSeq = events.length ? events[0].seq : -1
    // The store appends in seq order, but an out-of-order event is spliced into the middle; then the
    // event at our last processed position changes and the index must be rebuilt.
    const spliced = this.processed > 0 && events.length >= this.processed && events[this.processed - 1].seq !== this.lastSeq
    if (spliced || events.length < this.processed || runId !== this.runId || firstSeq !== this.firstSeq) {
      this.byThread.clear()
      this.deadlocks = []
      this.processed = 0
      this.runId = runId
      this.firstSeq = firstSeq
    }
    for (let i = this.processed; i < events.length; i++) {
      const e = events[i]
      if (e.type === 'DEADLOCK_DETECTED') insertSorted(this.deadlocks, e)
      else if (MARKER_TYPES.has(e.type)) {
        let arr = this.byThread.get(e.threadId)
        if (!arr) this.byThread.set(e.threadId, (arr = []))
        insertSorted(arr, e)
      }
    }
    this.processed = events.length
    this.lastSeq = events.length ? events[events.length - 1].seq : -1
  }

  /** number of events processed so far */
  get size(): number { return this.processed }

  threadMarkers(threadId: number): readonly Event[] {
    return this.byThread.get(threadId) ?? EMPTY
  }

  deadlockMarkers(): readonly Event[] { return this.deadlocks }

  /** index range [lo, hi) into threadMarkers(threadId) of markers with t in [t0, t1] */
  range(threadId: number, t0: number, t1: number): [number, number] {
    return rangeOf(this.threadMarkers(threadId), t0, t1)
  }
}
