/**
 * Filterable, windowed event log. Rows have a fixed height and only the visible window
 * (plus overscan) is rendered, so 50k+ events stay cheap.
 */
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import type { EventLogProps } from '@/components/contracts'
import type { Event, EventType } from '@/contract'
import { Input } from '@/components/ui/input'
import { cn } from '@/lib/utils'

export const ROW_HEIGHT = 22
const OVERSCAN = 10
const FALLBACK_VIEWPORT = 300
const COLS = '4.5rem 5.5rem 9rem 10rem 10rem 6.5rem minmax(12rem,1fr)'

const TYPE_GROUPS: { label: string; types: EventType[] }[] = [
  { label: 'Run', types: ['RUN_START', 'RUN_END'] },
  { label: 'Thread', types: ['THREAD_START', 'THREAD_END'] },
  { label: 'State', types: ['STATE'] },
  { label: 'Lock', types: ['LOCK_REQUEST', 'LOCK_ACQUIRED', 'LOCK_RELEASED'] },
  { label: 'Semaphore', types: ['SEM_WAIT', 'SEM_ACQUIRED', 'SEM_RELEASE'] },
  { label: 'Condition', types: ['COND_WAIT', 'COND_WAKE', 'COND_SIGNAL'] },
  { label: 'Shared', types: ['SHARED_READ', 'SHARED_WRITE'] },
  { label: 'Metric', types: ['METRIC'] },
  { label: 'Deadlock', types: ['DEADLOCK_DETECTED', 'DEADLOCK_RECOVERED'] },
  { label: 'Log', types: ['LOG'] },
]

function Chip({ on, onClick, children, title }: { on: boolean; onClick: () => void; children: React.ReactNode; title?: string }) {
  return (
    <button
      type="button"
      aria-pressed={on}
      title={title}
      onClick={onClick}
      className={cn(
        'rounded-full border px-2 py-0.5 text-[11px] leading-4 transition-colors',
        on ? 'border-primary bg-primary text-primary-foreground' : 'border-border text-muted-foreground hover:bg-muted',
      )}
    >
      {children}
    </button>
  )
}

function toggle<T>(set: Set<T>, v: T): Set<T> {
  const next = new Set(set)
  if (next.has(v)) next.delete(v)
  else next.add(v)
  return next
}

function compact(data: unknown): string {
  try {
    const s = JSON.stringify(data)
    return s === '{}' || s === undefined ? '' : s
  } catch {
    return ''
  }
}

export function EventLog({ events, threads, version, initialThreadIds, initialTypes, onSelect, className }: EventLogProps) {
  const [threadSel, setThreadSel] = useState<Set<number>>(() => new Set(initialThreadIds ?? []))
  const [typeSel, setTypeSel] = useState<Set<EventType>>(() => new Set(initialTypes ?? []))
  const [search, setSearch] = useState('')
  const [scrollTop, setScrollTop] = useState(0)
  const [viewport, setViewport] = useState(FALLBACK_VIEWPORT)
  const scroller = useRef<HTMLDivElement>(null)
  const stick = useRef(true)

  const filtered = useMemo<Event[]>(() => {
    const q = search.trim().toLowerCase()
    if (threadSel.size === 0 && typeSel.size === 0 && !q) return events
    return events.filter(
      (e) =>
        (threadSel.size === 0 || threadSel.has(e.threadId)) &&
        (typeSel.size === 0 || typeSel.has(e.type)) &&
        (!q || (e.resource ?? '').toLowerCase().includes(q)),
    )
    // `events` is mutated in place, so `version` is what signals new data.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [events, version, threadSel, typeSel, search])

  // Track viewport height.
  useEffect(() => {
    const el = scroller.current
    if (!el) return
    const measure = () => setViewport(el.clientHeight || FALLBACK_VIEWPORT)
    measure()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(measure)
    ro.observe(el)
    return () => ro.disconnect()
  }, [])

  // Follow the tail unless the user scrolled up.
  useLayoutEffect(() => {
    const el = scroller.current
    if (el && stick.current) {
      el.scrollTop = el.scrollHeight
      setScrollTop(el.scrollTop)
    }
  }, [filtered.length, version, viewport])

  const total = filtered.length
  const first = Math.max(0, Math.floor(scrollTop / ROW_HEIGHT) - OVERSCAN)
  const last = Math.min(total, Math.ceil((scrollTop + viewport) / ROW_HEIGHT) + OVERSCAN)
  const rows = filtered.slice(first, last)

  const onScroll = () => {
    const el = scroller.current
    if (!el) return
    stick.current = el.scrollHeight - el.scrollTop - el.clientHeight < ROW_HEIGHT
    setScrollTop(el.scrollTop)
  }

  const groupOn = (types: EventType[]) => types.every((t) => typeSel.has(t))
  const toggleGroup = (types: EventType[]) => {
    const next = new Set(typeSel)
    const all = groupOn(types)
    for (const t of types) {
      if (all) next.delete(t)
      else next.add(t)
    }
    setTypeSel(next)
  }
  const clear = () => {
    setThreadSel(new Set())
    setTypeSel(new Set())
    setSearch('')
  }
  const filtering = threadSel.size > 0 || typeSel.size > 0 || search !== ''

  return (
    <div className={cn('flex min-h-0 flex-col rounded-md border bg-card text-card-foreground', className)} data-testid="event-log">
      <div className="flex flex-col gap-1.5 border-b p-2">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-xs font-medium">Event log</span>
          <span className="text-xs text-muted-foreground" data-testid="event-log-count">
            {filtered.length === events.length ? `${events.length} events` : `${filtered.length} / ${events.length} events`}
          </span>
          <Input
            aria-label="Search resource"
            placeholder="Search resource…"
            className="h-6 w-44 px-2 text-xs md:text-xs"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
          />
          {filtering && (
            <button type="button" className="text-xs text-muted-foreground underline" onClick={clear}>
              clear filters
            </button>
          )}
        </div>
        <div className="flex flex-wrap items-center gap-1" aria-label="Thread filter">
          <span className="mr-1 text-[11px] text-muted-foreground">Threads</span>
          {threads.map((t) => (
            <Chip key={t.id} on={threadSel.has(t.id)} onClick={() => setThreadSel(toggle(threadSel, t.id))}>
              {t.name}
            </Chip>
          ))}
        </div>
        <div className="flex flex-wrap items-center gap-1" aria-label="Type filter">
          <span className="mr-1 text-[11px] text-muted-foreground">Types</span>
          {TYPE_GROUPS.map((g) => (
            <Chip key={g.label} on={groupOn(g.types)} title={g.types.join(', ')} onClick={() => toggleGroup(g.types)}>
              {g.label}
            </Chip>
          ))}
        </div>
      </div>
      <div className="min-h-0 flex-1 overflow-x-auto">
        <div className="flex h-full min-w-[56rem] flex-col">
          <div
            className="grid gap-2 border-b bg-muted/50 px-2 text-[11px] font-medium text-muted-foreground"
            style={{ gridTemplateColumns: COLS, height: ROW_HEIGHT, lineHeight: `${ROW_HEIGHT}px` }}
          >
            <span>seq</span><span>t (ms)</span><span>thread</span><span>type</span><span>resource</span><span>state</span><span>data</span>
          </div>
          <div ref={scroller} onScroll={onScroll} className="min-h-0 flex-1 overflow-y-auto font-mono text-[11px]" data-testid="event-log-scroller">
            <div style={{ height: total * ROW_HEIGHT, position: 'relative' }}>
              <div style={{ position: 'absolute', top: first * ROW_HEIGHT, left: 0, right: 0 }}>
                {rows.map((e) => (
                  <div
                    key={e.seq}
                    data-testid="event-row"
                    onClick={() => onSelect?.(e)}
                    className={cn(
                      'grid cursor-default gap-2 whitespace-nowrap px-2 hover:bg-muted/60',
                      e.type.startsWith('DEADLOCK') && 'bg-destructive/15 text-destructive',
                    )}
                    style={{ gridTemplateColumns: COLS, height: ROW_HEIGHT, lineHeight: `${ROW_HEIGHT}px` }}
                  >
                    <span>{e.seq}</span>
                    <span>{(e.t / 1e6).toFixed(2)}</span>
                    <span className="truncate">{e.threadName}</span>
                    <span className="truncate">{e.type}</span>
                    <span className="truncate">{e.resource ?? ''}</span>
                    <span>{e.state ?? ''}</span>
                    <span className="truncate text-muted-foreground">{compact(e.data)}</span>
                  </div>
                ))}
              </div>
            </div>
          </div>
        </div>
      </div>
    </div>
  )
}
