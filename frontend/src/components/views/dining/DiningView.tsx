import { useMemo } from 'react'
import type { ScenarioViewProps } from '@/components/contracts'
import type { DiningMetric, PhilosopherState } from '@/contract'
import { Badge } from '@/components/ui/badge'
import { cn } from '@/lib/utils'

const MODE_CAPTION: Record<DiningMetric['mode'], string> = {
  NAIVE: 'No Coffman condition is broken: all four hold, so a circular wait (deadlock) can occur.',
  ORDERED: 'Breaks circular wait: forks are always taken in global index order.',
  WAITER: 'Breaks hold-and-wait limit: at most n-1 philosophers are seated, so circular wait is impossible.',
  TRY_LOCK: 'Breaks hold-and-wait: a failed second fork releases the first (may livelock or starve).',
}

const STATE_STYLE: Record<PhilosopherState, { fill: string; stroke: string; label: string }> = {
  THINKING: { fill: '#94a3b8', stroke: '#64748b', label: 'thinking' },
  HUNGRY: { fill: '#f59e0b', stroke: '#b45309', label: 'hungry' },
  EATING: { fill: '#22c55e', stroke: '#15803d', label: 'eating' },
}

const SIZE = 360
const C = SIZE / 2
const TABLE_R = 100
const SEAT_R = 140
const PHIL_R = 24
const FORK_R = 86

function polar(r: number, angle: number) {
  return { x: C + r * Math.cos(angle), y: C + r * Math.sin(angle) }
}

export function DiningView({ run, version, className }: ScenarioViewProps) {
  const metric = run?.metrics.dining as DiningMetric | undefined
  const deadlockCycle = run?.deadlock?.cycle
  const lastRecovery = run?.recoveries.length ? run.recoveries[run.recoveries.length - 1] : null

  // `version` changes when RunData is mutated in place.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  const cycle = useMemo(() => new Set(deadlockCycle ?? []), [deadlockCycle, version])

  if (!run || !metric) {
    return (
      <div className={cn('rounded border border-dashed p-4 text-sm text-muted-foreground', className)}>
        Waiting for data. This view will show a round table with the philosophers (thinking, hungry,
        eating), the forks between them and who holds which fork, with deadlocked philosophers marked in red.
      </div>
    )
  }

  const n = metric.n
  const angleOf = (i: number) => -Math.PI / 2 + (2 * Math.PI * i) / n
  // fork i sits between philosopher i and i+1 (mod n)
  const forkAngle = (i: number) => -Math.PI / 2 + (2 * Math.PI * (i + 0.5)) / n

  return (
    <div className={cn('flex flex-col gap-2', className)} data-testid="dining-view">
      <div className="flex items-center gap-2">
        <Badge variant="secondary">{metric.mode}</Badge>
        {run.deadlock && <Badge variant="destructive">DEADLOCK</Badge>}
      </div>
      <p className="text-xs text-muted-foreground">{MODE_CAPTION[metric.mode]}</p>
      <svg viewBox={`0 0 ${SIZE} ${SIZE}`} className="aspect-square w-full rounded-md border" role="img" aria-label="Dining table">
        <circle cx={C} cy={C} r={TABLE_R} className="fill-muted stroke-border" strokeWidth={2} />
        {metric.forks.map((f) => {
          let pos = polar(FORK_R, forkAngle(f.index))
          let holderPos: { x: number; y: number } | null = null
          if (f.holder !== null && f.holder >= 0 && f.holder < n) {
            holderPos = polar(SEAT_R, angleOf(f.holder))
            // fork-i is the left fork of philosopher i, right fork of philosopher i-1
            const side = f.index === f.holder ? 0.3 : -0.3
            pos = polar(SEAT_R - PHIL_R - 8, angleOf(f.holder) + side)
          }
          return (
            <g key={f.index} data-testid={`fork-${f.index}`} data-holder={f.holder ?? ''}>
              {holderPos && (
                <line x1={pos.x} y1={pos.y} x2={holderPos.x} y2={holderPos.y} className="stroke-foreground/50" strokeWidth={1.5} strokeDasharray="3 2" />
              )}
              <circle cx={pos.x} cy={pos.y} r={6} className={holderPos ? 'fill-foreground' : 'fill-muted-foreground/60'} />
              <text x={pos.x} y={pos.y - 9} textAnchor="middle" fontSize={8} className="fill-muted-foreground">
                f{f.index}
              </text>
            </g>
          )
        })}
        {metric.philosophers.map((p) => {
          const pos = polar(SEAT_R, angleOf(p.index))
          const st = STATE_STYLE[p.state]
          const dead = cycle.has(p.threadId)
          const victim = lastRecovery?.victim === p.threadId
          return (
            <g key={p.index} data-testid={`philosopher-${p.index}`} data-state={p.state} data-deadlocked={dead}>
              {dead && <circle cx={pos.x} cy={pos.y} r={PHIL_R + 5} fill="none" stroke="#ef4444" strokeWidth={3} className="animate-pulse" />}
              {victim && !dead && <circle cx={pos.x} cy={pos.y} r={PHIL_R + 5} fill="none" stroke="#a855f7" strokeWidth={3} strokeDasharray="4 3" />}
              <circle cx={pos.x} cy={pos.y} r={PHIL_R} fill={st.fill} stroke={st.stroke} strokeWidth={2} />
              <text x={pos.x} y={pos.y + 3} textAnchor="middle" fontSize={10} fontWeight={600} fill="#0f172a">
                {p.index}
              </text>
              <text x={pos.x} y={pos.y + PHIL_R + 12} textAnchor="middle" fontSize={9} className="fill-foreground">
                {p.name} · ate {p.eatCount}
              </text>
              {dead && (
                <text x={pos.x} y={pos.y - PHIL_R - 9} textAnchor="middle" fontSize={9} fontWeight={700} fill="#ef4444">
                  DEADLOCK
                </text>
              )}
              {victim && !dead && (
                <text x={pos.x} y={pos.y - PHIL_R - 9} textAnchor="middle" fontSize={9} fontWeight={700} fill="#a855f7">
                  victim
                </text>
              )}
            </g>
          )
        })}
      </svg>
      <div className="flex flex-wrap gap-3 text-xs text-muted-foreground">
        {(Object.keys(STATE_STYLE) as PhilosopherState[]).map((s) => (
          <span key={s} className="flex items-center gap-1">
            <span className="inline-block h-2.5 w-2.5 rounded-full" style={{ background: STATE_STYLE[s].fill }} />
            {STATE_STYLE[s].label}
          </span>
        ))}
        <span>dashed line: fork held by philosopher</span>
      </div>
    </div>
  )
}
