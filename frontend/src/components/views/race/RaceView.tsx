import { useEffect } from 'react'
import { Trash2 } from 'lucide-react'
import type { ScenarioViewProps } from '@/components/contracts'
import type { RaceMetric } from '@/contract'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from '@/components/ui/table'
import { cn } from '@/lib/utils'
import { useRaceHistory, type RaceHistoryEntry } from './historyStore'

const fmt = (n: number) => n.toLocaleString('en-US')
const pct = (lost: number, expected: number) =>
  expected > 0 ? ((lost / expected) * 100).toFixed(lost > 0 && lost / expected < 0.001 ? 3 : 1) + '%' : '0%'

const MODE_NOTE: Record<RaceMetric['mode'], string> = {
  UNSAFE: 'No synchronization: read-modify-write is not atomic, so concurrent increments overwrite each other.',
  MUTEX: 'A lock makes the increment a critical section: only one thread at a time.',
  ATOMIC: 'A hardware atomic (compare-and-swap) makes the increment indivisible without a lock.',
}

function num(v: unknown): number | null {
  return typeof v === 'number' ? v : null
}

export function RaceView({ run, version, className }: ScenarioViewProps) {
  void version
  const metric = (run?.metrics.race as RaceMetric | undefined) ?? null
  const runId = run?.runId ?? null
  const threads = num(run?.params.threads)
  const increments = num(run?.params.increments)
  const total = (threads ?? 0) * (increments ?? 0)
  const history = useRaceHistory((s) => s.entries)
  const record = useRaceHistory((s) => s.record)
  const clear = useRaceHistory((s) => s.clear)

  const isFinal = !!metric?.final
  const mode = metric?.mode
  const expected = metric?.expected
  const actual = metric?.actual
  const lost = metric?.lost
  useEffect(() => {
    if (!runId || !isFinal || !mode || expected === undefined || actual === undefined || lost === undefined) return
    record({ runId, mode, threads, increments, expected, actual, lost, time: Date.now() })
  }, [runId, isFinal, mode, expected, actual, lost, threads, increments, record])

  return (
    <div className={cn('flex flex-col gap-3', className)}>
      <Card size="sm">
        <CardHeader>
          <CardTitle className="flex items-center justify-between gap-2">
            <span>Race counter</span>
            {metric && <Badge variant="outline">{metric.mode}</Badge>}
          </CardTitle>
        </CardHeader>
        <CardContent className="flex flex-col gap-3">
          {!metric ? (
            <p className="text-sm text-muted-foreground">
              Several threads increment one shared counter. Without mutual exclusion, <code>counter++</code> (read,
              add, write) is not atomic, so updates are lost. Start a run and compare UNSAFE with MUTEX and ATOMIC.
            </p>
          ) : (
            <>
              <div className="grid grid-cols-2 gap-2">
                <Stat label="Expected" value={fmt(metric.expected)} />
                <Stat
                  label={metric.final ? 'Actual' : 'Actual (running)'}
                  value={fmt(metric.actual)}
                  tone={metric.final ? (metric.lost > 0 ? 'bad' : 'good') : undefined}
                />
              </div>
              {!metric.final && (
                <div className="flex flex-col gap-1" data-testid="race-progress">
                  <div className="h-2 w-full overflow-hidden rounded bg-muted">
                    <div
                      className="h-full bg-primary transition-all"
                      style={{
                        // progress = increments attempted so far / total increments of the run
                        width: `${total > 0 ? Math.min(100, (metric.expected / total) * 100) : 0}%`,
                      }}
                    />
                  </div>
                  <span className="text-xs text-muted-foreground">running…</span>
                </div>
              )}
              {metric.final && (
                <div
                  data-testid="race-lost"
                  className={cn(
                    'rounded-md border px-3 py-2 text-sm',
                    metric.lost > 0
                      ? 'border-red-500/50 bg-red-500/10 text-red-600 dark:text-red-400'
                      : 'border-emerald-500/50 bg-emerald-500/10 text-emerald-600 dark:text-emerald-400',
                  )}
                >
                  {metric.lost > 0 ? (
                    <>
                      Lost updates: <strong>{fmt(metric.lost)}</strong> ({pct(metric.lost, metric.expected)})
                    </>
                  ) : (
                    <>No lost updates</>
                  )}
                </div>
              )}
              <p className="text-xs text-muted-foreground">{MODE_NOTE[metric.mode]}</p>
            </>
          )}
        </CardContent>
      </Card>

      <Card size="sm">
        <CardHeader>
          <CardTitle className="flex items-center justify-between gap-2">
            <span>History</span>
            <Button variant="ghost" size="xs" onClick={clear} disabled={history.length === 0}>
              <Trash2 /> Clear
            </Button>
          </CardTitle>
        </CardHeader>
        <CardContent>
          {history.length === 0 ? (
            <p className="text-sm text-muted-foreground">Finished runs appear here so you can compare modes.</p>
          ) : (
            <HistoryList entries={history} />
          )}
        </CardContent>
      </Card>
    </div>
  )
}

function Stat({ label, value, tone }: { label: string; value: string; tone?: 'good' | 'bad' }) {
  return (
    <div className="rounded-md border p-2">
      <div className="text-xs text-muted-foreground">{label}</div>
      <div
        className={cn(
          'font-mono text-xl font-semibold tabular-nums break-all',
          tone === 'bad' && 'text-red-600 dark:text-red-400',
          tone === 'good' && 'text-emerald-600 dark:text-emerald-400',
        )}
      >
        {value}
      </div>
    </div>
  )
}

const BAR: Record<RaceHistoryEntry['mode'], string> = {
  UNSAFE: 'bg-red-500',
  MUTEX: 'bg-sky-500',
  ATOMIC: 'bg-emerald-500',
}

function HistoryList({ entries }: { entries: RaceHistoryEntry[] }) {
  const rows = [...entries].reverse()
  return (
    <div className="flex flex-col gap-3">
      <div className="flex flex-col gap-1" aria-label="Actual versus expected per run">
        {rows.slice(0, 8).map((e) => (
          <div key={e.runId} className="flex items-center gap-2 text-xs">
            <span className="w-14 shrink-0 font-medium">{e.mode}</span>
            <div className="relative h-3 flex-1 overflow-hidden rounded bg-muted">
              <div
                className={cn('h-full', BAR[e.mode])}
                style={{ width: `${e.expected > 0 ? Math.min(100, (e.actual / e.expected) * 100) : 0}%` }}
              />
            </div>
            <span className="w-10 shrink-0 text-right tabular-nums">
              {e.expected > 0 ? Math.round((e.actual / e.expected) * 100) : 0}%
            </span>
          </div>
        ))}
      </div>
      <Table data-testid="race-history">
        <TableHeader>
          <TableRow>
            <TableHead>Mode</TableHead>
            <TableHead>Thr×Inc</TableHead>
            <TableHead className="text-right">Actual</TableHead>
            <TableHead className="text-right">Lost</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {rows.map((e) => (
            <TableRow key={e.runId} data-testid="race-history-row">
              <TableCell>{e.mode}</TableCell>
              <TableCell className="tabular-nums">
                {e.threads ?? '?'}×{e.increments !== null ? fmt(e.increments) : '?'}
              </TableCell>
              <TableCell className="text-right tabular-nums">{fmt(e.actual)}</TableCell>
              <TableCell
                className={cn('text-right tabular-nums', e.lost > 0 && 'font-semibold text-red-600 dark:text-red-400')}
              >
                {fmt(e.lost)} ({pct(e.lost, e.expected)})
              </TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
    </div>
  )
}
