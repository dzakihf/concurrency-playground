import type { Event } from '@/contract'
import type { StateInterval } from '@/store/types'
import { tToX, xToT } from './geometry'
import type { View } from './geometry'
import { visibleRange } from './intervals'
import type { MarkerIndex } from './markers'
import { rangeOf } from './markers'

export type Hit =
  | { kind: 'marker'; event: Event; threadId: number; x: number }
  | { kind: 'segment'; interval: StateInterval; threadId: number }

/** Find the marker within `tolPx` of pixel x (nearest wins) on a lane. */
export function hitMarker(
  index: MarkerIndex, threadId: number, x: number, view: View, width: number, tolPx = 5,
): Hit | null {
  const tol = (tolPx / width) * (view.t1 - view.t0)
  const t = xToT(x, view, width)
  const arr = index.threadMarkers(threadId)
  const [lo, hi] = rangeOf(arr, t - tol, t + tol)
  let best: Event | null = null
  let bestD = Infinity
  for (let i = lo; i < hi; i++) {
    const d = Math.abs(arr[i].t - t)
    if (d < bestD) { bestD = d; best = arr[i] }
  }
  return best ? { kind: 'marker', event: best, threadId, x: tToX(best.t, view, width) } : null
}

/** Find the state interval containing pixel x on a lane. */
export function hitSegment(
  intervals: readonly StateInterval[], threadId: number, x: number, view: View, width: number, nowT: number,
): Hit | null {
  const t = xToT(x, view, width)
  const [lo, hi] = visibleRange(intervals, t, t, nowT)
  for (let i = lo; i < hi; i++) {
    const iv = intervals[i]
    if (iv.start <= t && t <= (iv.end ?? nowT)) return { kind: 'segment', interval: iv, threadId }
  }
  return null
}

/** Lane index under pixel y (relative to the canvas), or -1. */
export function laneAt(y: number, top: number, laneHeight: number, count: number): number {
  if (y < top) return -1
  const i = Math.floor((y - top) / laneHeight)
  return i >= 0 && i < count ? i : -1
}
