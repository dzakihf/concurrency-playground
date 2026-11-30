/** Pure time<->pixel math for the timeline. Times are nanoseconds since run start. */

export interface View {
  /** left edge of the plot area (ns) */
  t0: number
  /** right edge of the plot area (ns) */
  t1: number
}

/** Smallest visible span (ns): 1 microsecond. */
export const MIN_SPAN = 1_000

export function tToX(t: number, view: View, width: number): number {
  return ((t - view.t0) / (view.t1 - view.t0)) * width
}

export function xToT(x: number, view: View, width: number): number {
  return view.t0 + (x / width) * (view.t1 - view.t0)
}

/** Zoom keeping the time under pixel `x` fixed. factor < 1 zooms in, > 1 zooms out. */
export function zoomAround(view: View, x: number, width: number, factor: number, maxSpan = Infinity): View {
  const span = view.t1 - view.t0
  const newSpan = Math.min(maxSpan, Math.max(MIN_SPAN, span * factor))
  const anchor = xToT(x, view, width)
  const frac = width > 0 ? x / width : 0.5
  const t0 = anchor - frac * newSpan
  return { t0, t1: t0 + newSpan }
}

/** Shift the view by a pixel delta (dragging right moves content right, i.e. earlier times). */
export function panBy(view: View, dxPx: number, width: number): View {
  const dt = (dxPx / width) * (view.t1 - view.t0)
  return { t0: view.t0 - dt, t1: view.t1 - dt }
}

/** View that fits [0, lastT] with a little right padding. */
export function fitView(lastT: number): View {
  const end = Math.max(lastT, 1_000_000)
  return { t0: 0, t1: end * 1.02 }
}

/** Default window of a live run: the last 5 s (or the whole run while it is younger). */
export const LIVE_SPAN_NS = 5_000_000_000

export function liveView(nowT: number): View {
  return followView({ t0: 0, t1: LIVE_SPAN_NS }, nowT)
}

/** Keep the span but put the right edge (with small padding) at nowT. */
export function followView(view: View, nowT: number): View {
  const span = view.t1 - view.t0
  const t1 = Math.max(nowT, 1) + span * 0.02
  // do not scroll into negative time while the run is younger than the span
  return t1 - span < 0 ? { t0: 0, t1: span } : { t0: t1 - span, t1 }
}

/** "1.5 ms", "230 us", "2.3 s" formatting of a nanosecond value. */
export function formatTime(ns: number, precision = 2): string {
  const a = Math.abs(ns)
  if (a >= 1e9) return trim(ns / 1e9, precision) + ' s'
  if (a >= 1e6) return trim(ns / 1e6, precision) + ' ms'
  if (a >= 1e3) return trim(ns / 1e3, precision) + ' us'
  return Math.round(ns) + ' ns'
}

function trim(v: number, p: number): string {
  return String(parseFloat(v.toFixed(p)))
}
