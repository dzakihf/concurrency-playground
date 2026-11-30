import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { Maximize2, Minus, Plus } from 'lucide-react'
import type { TimelineProps } from '@/components/contracts'
import type { Event } from '@/contract'
import { Button } from '@/components/ui/button'
import { Switch } from '@/components/ui/switch'
import { cn } from '@/lib/utils'
import {
  fitView, followView, formatTime, liveView, panBy, tToX, zoomAround, type View,
} from './geometry'
import { hitMarker, hitSegment, laneAt, type Hit } from './hit'
import { forEachSegment, visibleRange } from './intervals'
import { MarkerIndex } from './markers'
import { generateTicks } from './ticks'

const LABEL_W = 110
const AXIS_H = 24
const LANE_H = 30
const LANE_PAD = 6
const MIN_PLOT_W = 40

/** Fixed colors, readable on light and dark backgrounds. */
const STATE_COLORS: Record<string, string> = {
  RUNNING: '#16a34a',
  BLOCKED: '#dc2626',
  WAITING: '#f59e0b',
  SLEEPING: '#9ca3af',
  TERMINATED: 'transparent',
}
const LEGEND: [string, string][] = [
  ['RUNNING', 'Running'], ['BLOCKED', 'Blocked'], ['WAITING', 'Waiting'], ['SLEEPING', 'Sleeping'],
]
const MARKER_COLORS: Record<string, string> = {
  LOCK_ACQUIRED: '#2563eb',
  LOCK_RELEASED: '#7c3aed',
  SEM_ACQUIRED: '#0891b2',
  SEM_RELEASE: '#db2777',
  COND_SIGNAL: '#ea580c',
}

interface TooltipState {
  x: number
  y: number
  lines: string[]
}

export function Timeline(props: TimelineProps) {
  const { threads, live, className } = props
  const containerRef = useRef<HTMLDivElement>(null)
  const canvasRef = useRef<HTMLCanvasElement>(null)
  const propsRef = useRef(props)
  propsRef.current = props

  const viewRef = useRef<View | null>(null)
  const sizeRef = useRef({ w: 600, h: AXIS_H + LANE_H })
  const indexRef = useRef(new MarkerIndex())
  const runIdRef = useRef<string | null>(null)
  const rafRef = useRef(0)
  const hoverRef = useRef<{ x: number; y: number } | null>(null)
  const dragRef = useRef<{ x: number; moved: boolean } | null>(null)

  const [follow, setFollow] = useState(true)
  const followRef = useRef(follow)
  followRef.current = follow && live
  const [tooltip, setTooltip] = useState<TooltipState | null>(null)

  const height = AXIS_H + Math.max(1, threads.length) * LANE_H

  // ------------------------------------------------------------ drawing

  const draw = useCallback(() => {
    rafRef.current = 0
    const canvas = canvasRef.current
    const ctx = canvas?.getContext('2d') // null in jsdom
    if (!canvas || !ctx) return
    const p = propsRef.current
    const { w, h } = sizeRef.current
    const plotW = Math.max(MIN_PLOT_W, w - LABEL_W)

    // run changed -> reset the view
    const runId = p.events.length ? p.events[0].runId : null
    if (runId !== runIdRef.current) {
      runIdRef.current = runId
      viewRef.current = null
    }
    indexRef.current.sync(p.events)

    let view = viewRef.current
    // first frame of a run: live runs show a 5 s window that follows the live edge, others fit all
    if (!view) view = followRef.current ? liveView(p.nowT) : fitView(p.nowT)
    if (followRef.current) view = followView(view, p.nowT)
    viewRef.current = view

    const dpr = window.devicePixelRatio || 1
    if (canvas.width !== Math.round(w * dpr) || canvas.height !== Math.round(h * dpr)) {
      canvas.width = Math.round(w * dpr)
      canvas.height = Math.round(h * dpr)
    }
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0)
    ctx.clearRect(0, 0, w, h)
    const fg = getComputedStyle(canvas).color || '#888'
    ctx.font = '11px ui-sans-serif, system-ui, sans-serif'
    ctx.textBaseline = 'middle'

    // axis + grid
    const ticks = generateTicks(view, plotW)
    ctx.fillStyle = fg
    ctx.strokeStyle = fg
    ctx.textAlign = 'center'
    for (const tk of ticks) {
      const x = LABEL_W + tToX(tk.t, view, plotW)
      ctx.globalAlpha = 0.12
      ctx.beginPath(); ctx.moveTo(x + 0.5, AXIS_H); ctx.lineTo(x + 0.5, h); ctx.stroke()
      ctx.globalAlpha = 0.75
      ctx.fillText(tk.label, Math.min(Math.max(x, LABEL_W + 22), w - 22), AXIS_H / 2)
    }
    ctx.globalAlpha = 0.3
    ctx.beginPath(); ctx.moveTo(0, AXIS_H - 0.5); ctx.lineTo(w, AXIS_H - 0.5); ctx.stroke()

    // lanes (plot area is clipped so segments never spill into labels)
    const highlight = new Set(p.highlightThreadIds ?? [])
    const idx = indexRef.current
    for (let li = 0; li < p.threads.length; li++) {
      const th = p.threads[li]
      const top = AXIS_H + li * LANE_H
      // label
      ctx.globalAlpha = 1
      ctx.fillStyle = fg
      ctx.textAlign = 'left'
      ctx.fillText(truncate(th.name, 15), 8, top + LANE_H / 2)
      ctx.globalAlpha = 0.08
      ctx.fillRect(LABEL_W, top + LANE_H - 1, plotW, 1)

      ctx.save()
      ctx.beginPath(); ctx.rect(LABEL_W, top, plotW, LANE_H); ctx.clip()
      ctx.globalAlpha = 1
      const ivs = p.intervals.get(th.id)
      if (ivs && ivs.length) {
        const [lo, hi] = visibleRange(ivs, view.t0, view.t1, p.nowT)
        forEachSegment(ivs, lo, hi, (t) => LABEL_W + tToX(t, view, plotW), p.nowT, (state, x0, x1) => {
          const c = STATE_COLORS[state]
          if (!c || c === 'transparent') return
          ctx.fillStyle = c
          ctx.fillRect(x0, top + LANE_PAD, x1 - x0, LANE_H - 2 * LANE_PAD)
        })
      }
      // markers
      const arr = idx.threadMarkers(th.id)
      const [mlo, mhi] = idx.range(th.id, view.t0, view.t1)
      let lastX = -Infinity
      for (let i = mlo; i < mhi; i++) {
        const e = arr[i]
        const x = Math.round(LABEL_W + tToX(e.t, view, plotW))
        if (x === lastX) continue // one marker per pixel column
        lastX = x
        ctx.fillStyle = MARKER_COLORS[e.type] ?? '#000'
        ctx.fillRect(x - 1, top + 2, 2, LANE_H - 4)
      }
      ctx.restore()

      if (highlight.has(th.id)) {
        ctx.globalAlpha = 1
        ctx.strokeStyle = '#ef4444'
        ctx.lineWidth = 2
        ctx.strokeRect(1, top + 1, w - 2, LANE_H - 2)
        ctx.lineWidth = 1
      }
    }

    // deadlock markers: vertical lines through all lanes
    ctx.save()
    ctx.beginPath(); ctx.rect(LABEL_W, AXIS_H, plotW, h - AXIS_H); ctx.clip()
    ctx.globalAlpha = 1
    ctx.strokeStyle = '#ef4444'
    ctx.setLineDash([4, 3])
    for (const e of idx.deadlockMarkers()) {
      if (e.t < view.t0 || e.t > view.t1) continue
      const x = Math.round(LABEL_W + tToX(e.t, view, plotW)) + 0.5
      ctx.beginPath(); ctx.moveTo(x, AXIS_H); ctx.lineTo(x, h); ctx.stroke()
    }
    ctx.restore()
    ctx.globalAlpha = 1
  }, [])

  const schedule = useCallback(() => {
    if (!rafRef.current) rafRef.current = requestAnimationFrame(draw)
  }, [draw])

  // when a run stops being live, show the whole run instead of the last live window
  const wasLiveRef = useRef(live)
  useEffect(() => {
    if (wasLiveRef.current && !live) viewRef.current = fitView(propsRef.current.nowT)
    wasLiveRef.current = live
  }, [live])

  // redraw whenever the store signals new data or lane count / follow state changes
  useEffect(() => { schedule() }, [props.version, props.nowT, props.threads.length, props.highlightThreadIds, follow, live, schedule])

  // resize with container
  useEffect(() => {
    const el = containerRef.current
    if (!el) return
    const apply = () => {
      sizeRef.current = { w: Math.max(el.clientWidth, LABEL_W + MIN_PLOT_W), h: heightRef.current }
      schedule()
    }
    apply()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(apply)
    ro.observe(el)
    return () => ro.disconnect()
  }, [schedule])
  const heightRef = useRef(height)
  heightRef.current = height
  useEffect(() => {
    sizeRef.current = { ...sizeRef.current, h: height }
    schedule()
  }, [height, schedule])

  // Reset the handle too: React StrictMode unmounts/remounts once in dev, and a stale non-zero
  // handle would make schedule() believe a frame is still pending, so nothing would ever draw.
  useEffect(() => () => {
    if (rafRef.current) cancelAnimationFrame(rafRef.current)
    rafRef.current = 0
  }, [])

  // ------------------------------------------------------------ interaction

  const plotWidth = () => Math.max(MIN_PLOT_W, sizeRef.current.w - LABEL_W)
  const currentView = (): View => viewRef.current ?? fitView(propsRef.current.nowT)

  const zoom = useCallback((factor: number, px?: number) => {
    const w = plotWidth()
    const v = currentView()
    // zoom around the right edge when following, otherwise around the given pixel / center
    const x = followRef.current ? w : px ?? w / 2
    viewRef.current = zoomAround(v, x, w, factor, Math.max(propsRef.current.nowT * 2, 10_000_000))
    schedule()
  }, [schedule])

  const fit = useCallback(() => {
    viewRef.current = fitView(propsRef.current.nowT)
    setFollow(false)
    schedule()
  }, [schedule])

  // wheel must be a non-passive native listener to preventDefault
  useEffect(() => {
    const c = canvasRef.current
    if (!c) return
    const onWheel = (ev: WheelEvent) => {
      ev.preventDefault()
      const rect = c.getBoundingClientRect()
      const px = ev.clientX - rect.left - LABEL_W
      zoom(ev.deltaY < 0 ? 0.8 : 1.25, Math.max(0, px))
    }
    c.addEventListener('wheel', onWheel, { passive: false })
    return () => c.removeEventListener('wheel', onWheel)
  }, [zoom])

  const hitAt = (x: number, y: number): Hit | null => {
    const p = propsRef.current
    const li = laneAt(y, AXIS_H, LANE_H, p.threads.length)
    if (li < 0 || x < LABEL_W) return null
    const th = p.threads[li]
    const w = plotWidth()
    const view = currentView()
    const px = x - LABEL_W
    return hitMarker(indexRef.current, th.id, px, view, w)
      ?? hitSegment(p.intervals.get(th.id) ?? [], th.id, px, view, w, p.nowT)
  }

  const localPos = (ev: React.PointerEvent | React.MouseEvent) => {
    const rect = canvasRef.current!.getBoundingClientRect()
    return { x: ev.clientX - rect.left, y: ev.clientY - rect.top }
  }

  const onPointerDown = (ev: React.PointerEvent) => {
    const { x } = localPos(ev)
    dragRef.current = { x, moved: false }
    ev.currentTarget.setPointerCapture?.(ev.pointerId)
  }

  const onPointerMove = (ev: React.PointerEvent) => {
    const { x, y } = localPos(ev)
    const drag = dragRef.current
    if (drag) {
      const dx = x - drag.x
      if (Math.abs(dx) > 0 || drag.moved) {
        if (!drag.moved && Math.abs(dx) < 3) return
        drag.moved = true
        drag.x = x
        viewRef.current = panBy(currentView(), dx, plotWidth())
        setFollow(false) // manual pan disables follow
        setTooltip(null)
        schedule()
      }
      return
    }
    hoverRef.current = { x, y }
    const hit = hitAt(x, y)
    if (!hit) { setTooltip(null); return }
    setTooltip({ x, y, lines: describe(hit, propsRef.current) })
  }

  const onPointerUp = (ev: React.PointerEvent) => {
    const drag = dragRef.current
    dragRef.current = null
    if (drag && !drag.moved) {
      const { x, y } = localPos(ev)
      const hit = hitAt(x, y)
      if (hit?.kind === 'marker') propsRef.current.onEventClick?.(hit.event)
    }
  }

  const stats = useMemo(() => formatTime(props.nowT), [props.nowT])

  return (
    <div className={cn('flex flex-col gap-2', className)} data-testid="timeline">
      <div className="flex flex-wrap items-center gap-2 text-xs">
        <Button type="button" variant="outline" size="icon-sm" aria-label="Zoom in" onClick={() => zoom(0.5)}>
          <Plus />
        </Button>
        <Button type="button" variant="outline" size="icon-sm" aria-label="Zoom out" onClick={() => zoom(2)}>
          <Minus />
        </Button>
        <Button type="button" variant="outline" size="sm" onClick={fit}>
          <Maximize2 /> Fit
        </Button>
        <label className="flex items-center gap-1.5">
          <Switch checked={follow && live} disabled={!live} onCheckedChange={setFollow} aria-label="Follow live" />
          Follow live
        </label>
        <span className="text-muted-foreground">{stats}</span>
        <div className="ml-auto flex flex-wrap items-center gap-3">
          {LEGEND.map(([k, label]) => (
            <span key={k} className="flex items-center gap-1">
              <span className="inline-block size-3 rounded-sm" style={{ background: STATE_COLORS[k] }} />
              {label}
            </span>
          ))}
          <span className="flex items-center gap-1">
            <span className="inline-block h-3 w-0.5" style={{ background: MARKER_COLORS.LOCK_ACQUIRED }} />
            Lock acquire
          </span>
          <span className="flex items-center gap-1">
            <span className="inline-block h-3 w-0.5" style={{ background: MARKER_COLORS.LOCK_RELEASED }} />
            Release
          </span>
        </div>
      </div>
      <div ref={containerRef} className="relative w-full overflow-hidden rounded border bg-card text-foreground">
        <canvas
          ref={canvasRef}
          style={{ width: '100%', height, display: 'block', cursor: dragRef.current ? 'grabbing' : 'crosshair', touchAction: 'none' }}
          role="img"
          aria-label="Thread timeline"
          onPointerDown={onPointerDown}
          onPointerMove={onPointerMove}
          onPointerUp={onPointerUp}
          onPointerLeave={() => { hoverRef.current = null; setTooltip(null) }}
        />
        {tooltip && (
          <div
            className="pointer-events-none absolute z-10 max-w-xs rounded border bg-popover px-2 py-1 text-xs text-popover-foreground shadow-md"
            style={{ left: Math.min(tooltip.x + 12, Math.max(0, sizeRef.current.w - 220)), top: tooltip.y + 12 }}
          >
            {tooltip.lines.map((l, i) => <div key={i} className={i === 0 ? 'font-medium' : ''}>{l}</div>)}
          </div>
        )}
      </div>
    </div>
  )
}

function truncate(s: string, n: number): string {
  return s.length > n ? s.slice(0, n - 1) + '…' : s
}

/** Tooltip text lines for a hit. */
function describe(hit: Hit, p: TimelineProps): string[] {
  if (hit.kind === 'marker') {
    const e: Event = hit.event
    const lines = [`${e.type}  ${e.threadName}`]
    if (e.resource) lines.push(`resource: ${e.resource}`)
    lines.push(`t = ${formatTime(e.t)}  (seq ${e.seq})`)
    const d = JSON.stringify(e.data)
    if (d && d !== '{}') lines.push(d.length > 120 ? d.slice(0, 117) + '...' : d)
    return lines
  }
  const iv = hit.interval
  const th = p.threads.find((t) => t.id === hit.threadId)
  const end = iv.end ?? p.nowT
  return [
    `${iv.state}  ${th?.name ?? hit.threadId}`,
    `${formatTime(iv.start)} → ${iv.end == null ? 'now' : formatTime(iv.end)}`,
    `duration ${formatTime(end - iv.start)}`,
  ]
}
