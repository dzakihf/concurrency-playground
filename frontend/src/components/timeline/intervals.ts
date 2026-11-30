import type { StateInterval } from '@/store/types'

/**
 * Index range [lo, hi) of intervals that overlap [t0, t1]. `intervals` is sorted by start;
 * an open interval (end = null) extends to `nowT`. O(log n) via two binary searches; intervals
 * of one thread do not overlap so the end times are monotone too.
 */
export function visibleRange(
  intervals: readonly StateInterval[], t0: number, t1: number, nowT: number,
): [number, number] {
  const n = intervals.length
  // first interval whose end >= t0
  let lo = 0, hi = n
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if ((intervals[mid].end ?? nowT) < t0) lo = mid + 1
    else hi = mid
  }
  const first = lo
  // first interval whose start > t1
  hi = n
  while (lo < hi) {
    const mid = (lo + hi) >>> 1
    if (intervals[mid].start <= t1) lo = mid + 1
    else hi = mid
  }
  return [first, lo]
}

/**
 * Walk intervals [lo, hi) and emit pixel segments. Sub-pixel intervals that start inside the pixel
 * already painted are skipped, so at most ~one segment per pixel column is emitted.
 */
export function forEachSegment(
  intervals: readonly StateInterval[], lo: number, hi: number,
  toX: (t: number) => number, nowT: number,
  emit: (state: StateInterval['state'], x0: number, x1: number) => void,
): void {
  let painted = -Infinity // right edge of the last emitted segment
  for (let i = lo; i < hi; i++) {
    const iv = intervals[i]
    const x0 = toX(iv.start)
    const x1 = toX(iv.end ?? nowT)
    if (x1 - x0 < 1 && x0 < painted + 1) continue // covered by the previous segment's pixel
    const right = Math.max(x1, x0 + 1)
    emit(iv.state, x0, right)
    painted = right
  }
}
