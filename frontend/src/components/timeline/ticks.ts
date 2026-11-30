import { formatTime } from './geometry'
import type { View } from './geometry'

export interface Tick {
  t: number
  label: string
}

/** "Nice" step (1, 2, 5 x 10^k) giving roughly `target` ticks over `span`. */
export function niceStep(span: number, target: number): number {
  const raw = span / Math.max(1, target)
  const mag = Math.pow(10, Math.floor(Math.log10(raw)))
  const norm = raw / mag
  const m = norm < 1.5 ? 1 : norm < 3.5 ? 2 : norm < 7.5 ? 5 : 10
  return m * mag
}

/** exponent of the display unit formatTime picks for a value (9 for s, 6 for ms, 3 for us, 0 for ns) */
function unitExp(ns: number): number {
  const a = Math.abs(ns)
  return a >= 1e9 ? 9 : a >= 1e6 ? 6 : a >= 1e3 ? 3 : 0
}

/** Axis ticks inside the view. Labels are in ns/us/ms/s. */
export function generateTicks(view: View, widthPx: number, minGapPx = 80): Tick[] {
  const span = view.t1 - view.t0
  if (!(span > 0) || widthPx <= 0) return []
  const step = niceStep(span, Math.max(1, Math.floor(widthPx / minGapPx)))
  const out: Tick[] = []
  const first = Math.ceil(view.t0 / step) * step
  const stepExp = Math.floor(Math.log10(step))
  for (let t = first; t <= view.t1 && out.length < 200; t += step) {
    // decimals needed so neighbouring labels differ, in the unit formatTime uses for this value
    const precision = Math.max(0, Math.min(6, unitExp(t) - stepExp))
    out.push({ t, label: formatTime(t, precision) })
  }
  return out
}
