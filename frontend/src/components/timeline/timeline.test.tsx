import { describe, expect, it } from 'vitest'
import { render, screen } from '@testing-library/react'
import type { Event, EventType, ThreadState } from '@/contract'
import type { StateInterval, ThreadInfo } from '@/store/types'
import { fitView, followView, formatTime, panBy, tToX, xToT, zoomAround } from './geometry'
import { forEachSegment, visibleRange } from './intervals'
import { MarkerIndex } from './markers'
import { hitMarker, hitSegment, laneAt } from './hit'
import { generateTicks } from './ticks'
import { Timeline } from './Timeline'

let seq = 0
function ev(type: EventType, t: number, threadId = 1, runId = 'r'): Event {
  return { seq: seq++, t, runId, threadId, threadName: 't' + threadId, type, resource: 'm', state: null, data: {} }
}
function mkIntervals(n: number, dur = 1000): StateInterval[] {
  const states: ThreadState[] = ['RUNNING', 'BLOCKED', 'WAITING', 'SLEEPING']
  return Array.from({ length: n }, (_, i) => ({
    state: states[i % 4], start: i * dur, end: i === n - 1 ? null : (i + 1) * dur, seq: i,
  }))
}

describe('geometry', () => {
  const view = { t0: 1000, t1: 2000 }
  it('round-trips t and x', () => {
    expect(tToX(1500, view, 500)).toBe(250)
    expect(xToT(250, view, 500)).toBe(1500)
  })
  it('zoom keeps the anchor time under the cursor', () => {
    const before = xToT(100, { t0: 0, t1: 1e9 }, 400)
    const v = zoomAround({ t0: 0, t1: 1e9 }, 100, 400, 0.5)
    expect(xToT(100, v, 400)).toBeCloseTo(before, 0)
    expect(v.t1 - v.t0).toBeCloseTo(0.5e9, 0)
  })
  it('zoom respects min and max span', () => {
    const tiny = zoomAround({ t0: 0, t1: 100 }, 0, 100, 1e-9)
    expect(tiny.t1 - tiny.t0).toBe(1000)
    const big = zoomAround(view, 0, 100, 1e9, 5000)
    expect(big.t1 - big.t0).toBe(5000)
  })
  it('pan moves content with the drag', () => {
    expect(panBy({ t0: 0, t1: 1000 }, 50, 500)).toEqual({ t0: -100, t1: 900 })
  })
  it('fit and follow', () => {
    const f = fitView(5e9)
    expect(f.t0).toBe(0)
    expect(f.t1).toBeGreaterThan(5e9)
    const fv = followView({ t0: 0, t1: 1e9 }, 10e9)
    expect(fv.t1 - fv.t0).toBeCloseTo(1e9)
    expect(fv.t1).toBeGreaterThanOrEqual(10e9)
    expect(followView({ t0: 0, t1: 1e9 }, 1e8).t0).toBe(0)
  })
  it('formats time', () => {
    expect(formatTime(1_500_000)).toBe('1.5 ms')
    expect(formatTime(2e9)).toBe('2 s')
    expect(formatTime(500)).toBe('500 ns')
  })
})

describe('ticks', () => {
  it('generates nice ticks inside the view', () => {
    const t = generateTicks({ t0: 0, t1: 1e9 }, 800)
    expect(t.length).toBeGreaterThan(3)
    expect(t.length).toBeLessThanOrEqual(12)
    expect(t.every((x) => x.t >= 0 && x.t <= 1e9)).toBe(true)
    expect(new Set(t.map((x) => x.label)).size).toBe(t.length)
  })
  it('handles degenerate input', () => {
    expect(generateTicks({ t0: 5, t1: 5 }, 100)).toEqual([])
  })
})

describe('visibleRange', () => {
  const ivs = mkIntervals(100)
  it('finds overlapping intervals', () => {
    expect(visibleRange(ivs, 10_500, 12_500, 1e9)).toEqual([10, 13])
  })
  it('handles empty, before, after, and the open interval', () => {
    expect(visibleRange([], 0, 10, 0)).toEqual([0, 0])
    expect(visibleRange(ivs, -500, -1, 1e9)).toEqual([0, 0])
    // only the open (last) interval reaches that far, because it extends to nowT
    expect(visibleRange(ivs, 1e6, 2e6, 1e6)).toEqual([99, 100])
    expect(visibleRange(ivs, 1e6, 2e6, 150_000)).toEqual([100, 100])
    expect(visibleRange(ivs, 99_500, 200_000, 200_000)).toEqual([99, 100])
  })
  it('merges sub-pixel segments', () => {
    const many = mkIntervals(10_000, 10)
    let count = 0
    forEachSegment(many, 0, many.length, (t) => t / 1000, 1e6, () => { count++ })
    expect(count).toBeLessThan(200)
  })
})

describe('MarkerIndex', () => {
  it('indexes incrementally and sorts by t', () => {
    const events = [ev('LOCK_ACQUIRED', 10), ev('LOG', 15), ev('LOCK_RELEASED', 20, 2)]
    const idx = new MarkerIndex()
    idx.sync(events)
    expect(idx.threadMarkers(1)).toHaveLength(1)
    expect(idx.threadMarkers(2)).toHaveLength(1)
    events.push(ev('LOCK_ACQUIRED', 30), ev('LOCK_RELEASED', 25))
    idx.sync(events)
    expect(idx.size).toBe(5)
    expect(idx.threadMarkers(1).map((e) => e.t)).toEqual([10, 25, 30])
    expect(idx.range(1, 11, 30)).toEqual([1, 3])
  })
  it('only processes appended events', () => {
    const events = [ev('LOCK_ACQUIRED', 1)]
    const idx = new MarkerIndex()
    idx.sync(events)
    const before = idx.threadMarkers(1)
    idx.sync(events)
    expect(idx.threadMarkers(1)).toBe(before)
    expect(idx.size).toBe(1)
  })
  it('rebuilds when the array shrinks or the run changes', () => {
    const idx = new MarkerIndex()
    idx.sync([ev('LOCK_ACQUIRED', 1), ev('LOCK_ACQUIRED', 2)])
    idx.sync([ev('LOCK_ACQUIRED', 5, 1, 'other')])
    expect(idx.threadMarkers(1).map((e) => e.t)).toEqual([5])
    idx.sync([])
    expect(idx.threadMarkers(1)).toHaveLength(0)
  })
  it('keeps deadlock markers separately', () => {
    const idx = new MarkerIndex()
    idx.sync([ev('DEADLOCK_DETECTED', 7, 9)])
    expect(idx.deadlockMarkers()).toHaveLength(1)
  })
})

describe('hit testing', () => {
  const view = { t0: 0, t1: 1000 }
  it('picks the nearest marker within tolerance', () => {
    const idx = new MarkerIndex()
    idx.sync([ev('LOCK_ACQUIRED', 100), ev('LOCK_RELEASED', 110), ev('LOCK_ACQUIRED', 500)])
    const h = hitMarker(idx, 1, 109, view, 1000, 5)
    expect(h?.kind === 'marker' && h.event.type).toBe('LOCK_RELEASED')
    expect(hitMarker(idx, 1, 300, view, 1000, 5)).toBeNull()
  })
  it('finds segments, including the open one', () => {
    const ivs = mkIntervals(10, 100)
    const h = hitSegment(ivs, 1, 250, view, 1000, 1000)
    expect(h?.kind === 'segment' && h.interval.state).toBe('WAITING')
    const open = hitSegment(ivs, 1, 950, view, 1000, 1000)
    expect(open?.kind === 'segment' && open.interval.seq).toBe(9)
  })
  it('maps y to lanes', () => {
    expect(laneAt(10, 24, 30, 3)).toBe(-1)
    expect(laneAt(24 + 31, 24, 30, 3)).toBe(1)
    expect(laneAt(24 + 90, 24, 30, 3)).toBe(-1)
  })
})

describe('performance', () => {
  it('per-frame window work with 60k events stays far below 16 ms', () => {
    const threads = 8
    const events: Event[] = []
    const intervalsMap = new Map<number, StateInterval[]>()
    for (let th = 0; th < threads; th++) intervalsMap.set(th, mkIntervals(2000, 1000))
    for (let i = 0; i < 60_000; i++) {
      events.push(ev(i % 2 ? 'LOCK_RELEASED' : 'LOCK_ACQUIRED', i * 33, i % threads))
    }
    const idx = new MarkerIndex()
    const sync0 = performance.now()
    idx.sync(events)
    expect(performance.now() - sync0).toBeLessThan(500)

    const view = { t0: 500_000, t1: 900_000 }
    const start = performance.now()
    let work = 0
    for (let frame = 0; frame < 10; frame++) {
      idx.sync(events) // no-op after the first call
      for (let th = 0; th < threads; th++) {
        const ivs = intervalsMap.get(th)!
        const [lo, hi] = visibleRange(ivs, view.t0, view.t1, 2e6)
        forEachSegment(ivs, lo, hi, (t) => tToX(t, view, 1000), 2e6, () => { work++ })
        const [mlo, mhi] = idx.range(th, view.t0, view.t1)
        work += mhi - mlo
      }
    }
    const perFrame = (performance.now() - start) / 10
    expect(work).toBeGreaterThan(0)
    expect(perFrame).toBeLessThan(8)
  })
})

describe('Timeline component', () => {
  it('renders in jsdom without a canvas context', () => {
    const threads: ThreadInfo[] = [
      { id: 1, name: 'worker-0', startT: 0, endT: null, state: 'RUNNING' },
      { id: 2, name: 'worker-1', startT: 0, endT: null, state: 'BLOCKED' },
    ]
    const intervals = new Map<number, StateInterval[]>([[1, mkIntervals(3)], [2, mkIntervals(2)]])
    const events = [ev('LOCK_ACQUIRED', 100, 1), ev('LOCK_RELEASED', 200, 1)]
    const { rerender } = render(
      <Timeline threads={threads} intervals={intervals} events={events} nowT={3000} version={1} live highlightThreadIds={[1]} />,
    )
    expect(screen.getByTestId('timeline')).toBeTruthy()
    expect(screen.getByLabelText('Zoom in')).toBeTruthy()
    expect(screen.getByText('Follow live')).toBeTruthy()
    rerender(<Timeline threads={threads} intervals={intervals} events={events} nowT={4000} version={2} live={false} />)
    expect(screen.getByText('Blocked')).toBeTruthy()
  })
})
