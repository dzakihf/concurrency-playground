import type { ScenarioViewProps } from '@/components/contracts'
import type { BufferMetric } from '@/contract'
import { Badge } from '@/components/ui/badge'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { cn } from '@/lib/utils'

const MODE_NOTE: Record<BufferMetric['mode'], string> = {
  UNSAFE:
    'No synchronization: producers and consumers race on the shared index, so items get overwritten (lost) or read twice (duplicate).',
  BUSY_WAIT: 'A mutex protects the buffer, but threads spin while full or empty, wasting CPU.',
  SEMAPHORE: 'Bounded buffer with semaphores: empty-slots and full-slots count free and used slots, a mutex guards the buffer.',
  MONITOR: 'Bounded buffer as a monitor: one lock with not-full and not-empty condition variables.',
}

export function ProdConsView({ run, version, className }: ScenarioViewProps) {
  void version
  const m = (run?.metrics.buffer as BufferMetric | undefined) ?? null

  const blocked: string[] = []
  if (run && m) {
    for (const t of run.threads.values()) {
      if ((t.state === 'BLOCKED' || t.state === 'WAITING') && /^(producer|consumer)-/.test(t.name)) {
        blocked.push(`${t.name} (${t.state.toLowerCase()})`)
      }
    }
  }

  return (
    <div className={cn('flex flex-col gap-3', className)}>
      <Card size="sm">
        <CardHeader>
          <CardTitle className="flex items-center justify-between gap-2">
            <span>Bounded buffer</span>
            {m && (
              <span className="flex items-center gap-1">
                {!m.final && <span className="text-xs font-normal text-muted-foreground">running…</span>}
                <Badge variant="outline">{m.mode}</Badge>
              </span>
            )}
          </CardTitle>
        </CardHeader>
        <CardContent className="flex flex-col gap-3">
          {!m ? (
            <p className="text-sm text-muted-foreground">
              Producers put items into a fixed-size buffer and consumers take them out. Correct synchronization
              (semaphores or a monitor) keeps every item exactly once; the UNSAFE mode shows lost and duplicated items.
              Start a run to see the slots fill and empty.
            </p>
          ) : (
            <>
              <div
                className="grid gap-1.5"
                style={{ gridTemplateColumns: 'repeat(auto-fill, minmax(3.25rem, 1fr))' }}
                data-testid="buffer-slots"
              >
                {m.slots.map((id, i) => {
                  const dup = id !== null && m.duplicates.includes(id)
                  const lost = id !== null && m.lost.includes(id)
                  return (
                    <div
                      key={i}
                      data-testid="buffer-slot"
                      data-filled={id !== null}
                      className={cn(
                        'flex h-12 flex-col items-center justify-center rounded-md border text-sm tabular-nums transition-all duration-300',
                        id === null
                          ? 'border-dashed text-muted-foreground/50'
                          : 'border-sky-500/60 bg-sky-500/15 font-semibold text-sky-700 dark:text-sky-300',
                        dup && 'border-orange-500 bg-orange-500/20 text-orange-700 dark:text-orange-300',
                        lost && 'border-red-500 bg-red-500/20 text-red-700 dark:text-red-300',
                      )}
                    >
                      <span>{id === null ? '·' : `#${id}`}</span>
                      <span className="text-[10px] font-normal text-muted-foreground">{i}</span>
                    </div>
                  )
                })}
              </div>

              <div className="grid grid-cols-3 gap-2 text-center">
                <Counter label="Produced" value={m.produced} />
                <Counter label="Consumed" value={m.consumed} />
                <Counter label="In buffer" value={m.slots.filter((s) => s !== null).length} />
              </div>

              {blocked.length > 0 && (
                <p className="text-xs text-muted-foreground" data-testid="blocked-threads">
                  Waiting now: {blocked.join(', ')}
                </p>
              )}

              <ItemList
                title="Duplicate items"
                ids={m.duplicates}
                tone="orange"
                hint="Consumed more than once: two consumers read the same slot."
              />
              <ItemList
                title="Lost items"
                ids={m.lost}
                tone="red"
                hint="Produced but overwritten before being consumed."
              />
              <p className="text-xs text-muted-foreground">{MODE_NOTE[m.mode]}</p>
            </>
          )}
        </CardContent>
      </Card>
    </div>
  )
}

function Counter({ label, value }: { label: string; value: number }) {
  return (
    <div className="rounded-md border p-2">
      <div className="text-xs text-muted-foreground">{label}</div>
      <div className="font-mono text-lg font-semibold tabular-nums">{value}</div>
    </div>
  )
}

function ItemList({ title, ids, tone, hint }: { title: string; ids: number[]; tone: 'orange' | 'red'; hint: string }) {
  if (ids.length === 0) return null
  return (
    <div
      data-testid={tone === 'red' ? 'lost-items' : 'duplicate-items'}
      className={cn(
        'rounded-md border px-3 py-2 text-sm',
        tone === 'red'
          ? 'border-red-500/50 bg-red-500/10 text-red-600 dark:text-red-400'
          : 'border-orange-500/50 bg-orange-500/10 text-orange-600 dark:text-orange-400',
      )}
    >
      <div className="font-medium">
        {title} ({ids.length})
      </div>
      <div className="mt-1 flex max-h-20 flex-wrap gap-1 overflow-auto font-mono text-xs">
        {ids.map((id) => (
          <span key={id} className="rounded bg-background/60 px-1">
            #{id}
          </span>
        ))}
      </div>
      <div className="mt-1 text-xs opacity-80">{hint}</div>
    </div>
  )
}
