import type { ScenarioViewProps } from '@/components/contracts'
import type { RwMetric } from '@/contract'
import { Badge } from '@/components/ui/badge'
import { cn } from '@/lib/utils'

const MODE_CAPTION: Record<RwMetric['mode'], string> = {
  READER_PREFERENCE: 'Reader preference: readers keep entering while others read, so writers can starve.',
  WRITER_PREFERENCE: 'Writer preference: a waiting writer blocks new readers, so readers can starve.',
  FAIR: 'Fair: requests are served in FIFO order, so nobody should starve.',
}

/** The thread with the highest total wait, if it is clearly above the others. */
export function findStarving(threads: RwMetric['threads']): number | null {
  if (threads.length < 2) return null
  const sorted = [...threads].sort((a, b) => b.totalWaitMs - a.totalWaitMs)
  const [top, second] = sorted
  if (top.totalWaitMs < 100) return null
  return top.totalWaitMs >= second.totalWaitMs * 1.5 ? top.threadId : null
}

export function ReadWriteView({ run, className }: ScenarioViewProps) {
  const metric = run?.metrics.rw as RwMetric | undefined
  if (!run || !metric) {
    return (
      <div className={cn('rounded border border-dashed p-4 text-sm text-muted-foreground', className)}>
        Waiting for data. This view will show who is inside the critical section right now (readers in
        blue, the writer in red) and a wait-time bar per thread so starvation is obvious.
      </div>
    )
  }

  const maxWait = Math.max(1, ...metric.threads.map((t) => t.totalWaitMs))
  const starving = findStarving(metric.threads)
  const rows = [...metric.threads].sort((a, b) => b.totalWaitMs - a.totalWaitMs)

  return (
    <div className={cn('flex flex-col gap-3', className)} data-testid="rw-view">
      <div className="flex items-center gap-2">
        <Badge variant="secondary">{metric.mode}</Badge>
      </div>
      <p className="text-xs text-muted-foreground">{MODE_CAPTION[metric.mode]}</p>

      <div className="rounded-md border p-2" data-testid="rw-inside">
        <div className="mb-1 text-xs font-medium text-muted-foreground">Inside the critical section</div>
        {metric.inside.length === 0 ? (
          <div className="text-xs text-muted-foreground">empty</div>
        ) : (
          <div className="flex flex-wrap gap-1">
            {metric.inside.map((t) => (
              <span
                key={t.threadId}
                data-role={t.role}
                className={cn('rounded px-2 py-0.5 text-xs font-medium text-white', t.role === 'writer' ? 'bg-red-500' : 'bg-blue-500')}
              >
                {t.name} ({t.role})
              </span>
            ))}
          </div>
        )}
      </div>

      <div className="flex flex-col gap-1.5" data-testid="rw-bars">
        <div className="text-xs font-medium text-muted-foreground">Total wait per thread</div>
        {rows.map((t) => {
          const pct = (t.totalWaitMs / maxWait) * 100
          const isStarving = starving === t.threadId
          return (
            <div key={t.threadId} data-testid={`rw-row-${t.threadId}`} data-waiting={t.waiting} className="text-xs">
              <div className="flex items-center justify-between gap-2">
                <span className="flex items-center gap-1 truncate">
                  <span className={cn('inline-block h-2 w-2 rounded-full', t.role === 'writer' ? 'bg-red-500' : 'bg-blue-500')} />
                  {t.name}
                  {t.waiting && <span className="animate-pulse text-amber-500">waiting</span>}
                  {isStarving && <span className="font-semibold text-red-500">starving?</span>}
                </span>
                <span className="text-muted-foreground">
                  {Math.round(t.totalWaitMs)} ms · max {Math.round(t.maxWaitMs)} · {t.accesses} acc
                </span>
              </div>
              <div className="h-2 rounded bg-muted">
                <div
                  data-testid={`rw-bar-${t.threadId}`}
                  className={cn('h-2 rounded', isStarving ? 'bg-red-500' : t.waiting ? 'animate-pulse bg-amber-500' : t.role === 'writer' ? 'bg-red-400' : 'bg-blue-400')}
                  style={{ width: `${pct}%` }}
                />
              </div>
            </div>
          )
        })}
      </div>
    </div>
  )
}
