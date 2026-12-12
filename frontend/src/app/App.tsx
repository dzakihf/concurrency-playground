/** App shell for the Dining Philosophers scenario: top bar controls, timeline, side panel, event log. */
import { useEffect } from 'react'
import { Play, Square } from 'lucide-react'
import type { ScenarioInfo } from '@/contract'
import { ParamControls } from '@/components/controls/ParamControls'
import { EventLog } from '@/components/eventlog/EventLog'
import { WaitForGraph } from '@/components/graph/WaitForGraph'
import { Timeline } from '@/components/timeline/Timeline'
import { DiningView } from '@/components/views/dining/DiningView'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Slider } from '@/components/ui/slider'
import { cn } from '@/lib/utils'
import { usePlaygroundStore } from '@/store'
import {
  selectDeadlock, selectEvents, selectIntervals, selectIsRunning, selectRecoveries,
  selectRun, selectSelectedScenario, selectThreads, selectVersion, selectWfg,
} from '@/store/selectors'

// ------------------------------------------------------------------ helpers

/** Speed slider position (-1..1) <-> delay multiplier (0.1..10), log scale. */
const toSpeed = (pos: number) => Math.round(10 ** pos * 100) / 100
const toPos = (speed: number) => Math.log10(Math.min(10, Math.max(0.1, speed)))

function speedLabel(speed: number): string {
  if (Math.abs(speed - 1) < 0.005) return 'normal speed'
  if (speed > 1) return `×${+speed.toFixed(2)} slower`
  return `×${+(1 / speed).toFixed(2)} faster`
}

const STATUS_STYLE: Record<string, string> = {
  idle: 'bg-muted text-muted-foreground',
  starting: 'bg-amber-500/20 text-amber-600 dark:text-amber-400',
  running: 'bg-emerald-500/20 text-emerald-600 dark:text-emerald-400',
  ended: 'bg-sky-500/20 text-sky-600 dark:text-sky-400',
  error: 'bg-destructive/20 text-destructive',
}

// ------------------------------------------------------------------ top bar

function TopBar({ scenario }: { scenario: ScenarioInfo | null }) {
  const params = usePlaygroundStore((s) => s.params)
  const speed = usePlaygroundStore((s) => s.speed)
  const source = usePlaygroundStore((s) => s.source)
  const setParam = usePlaygroundStore((s) => s.setParam)
  const setSpeed = usePlaygroundStore((s) => s.setSpeed)
  const startRun = usePlaygroundStore((s) => s.startRun)
  const stopRun = usePlaygroundStore((s) => s.stopRun)
  const running = usePlaygroundStore(selectIsRunning)
  const run = usePlaygroundStore(selectRun)
  const status = run?.status ?? 'idle'

  return (
    <header className="flex flex-wrap items-end gap-x-6 gap-y-2 border-b px-4 py-2">
      <div className="min-w-0">
        <h1 className="truncate text-sm font-semibold">{scenario?.name ?? 'Dining Philosophers'}</h1>
        <div className="mt-1 flex items-center gap-1.5">
          {scenario?.chapters.map((c) => (
            <Badge key={c} variant="secondary" className="px-1.5 text-[10px]">{c}</Badge>
          ))}
          <span className={cn('rounded-full px-2 py-0.5 text-[11px] font-medium', STATUS_STYLE[status])} data-testid="run-status">
            {status}
          </span>
          {source === 'fixture' && (
            <Badge variant="outline" className="border-amber-500 text-amber-600 dark:text-amber-400">
              Fixture mode (backend off)
            </Badge>
          )}
        </div>
      </div>
      {scenario && (
        <ParamControls schema={scenario.params} values={params} onChange={setParam} disabled={running} />
      )}
      <div className="flex flex-col gap-1">
        <span className="text-xs text-muted-foreground">Speed: {speedLabel(speed)}</span>
        <Slider
          aria-label="Speed"
          className="w-40"
          min={-1}
          max={1}
          step={0.05}
          value={[toPos(speed)]}
          onValueChange={([v]) => setSpeed(toSpeed(v))}
        />
      </div>
      <div className="ml-auto flex gap-2">
        <Button size="sm" disabled={!scenario || running} onClick={() => void startRun()}>
          <Play className="size-3.5" /> Start
        </Button>
        <Button size="sm" variant="outline" disabled={!running} onClick={() => void stopRun()}>
          <Square className="size-3.5" /> Stop
        </Button>
      </div>
    </header>
  )
}

// ------------------------------------------------------------------ side panel

function MetricsSummary() {
  const run = usePlaygroundStore(selectRun)
  const version = usePlaygroundStore(selectVersion)
  const deadlock = usePlaygroundStore(selectDeadlock)
  const recoveries = usePlaygroundStore(selectRecoveries)
  const last = recoveries[recoveries.length - 1]
  void version // re-render when RunData is mutated in place

  return (
    <div className="flex flex-col gap-2 text-sm" data-testid="metrics-summary">
      {deadlock && (
        <div role="alert" className="rounded-md border border-destructive bg-destructive/15 px-3 py-2 font-medium text-destructive">
          Deadlock detected: {deadlock.nodes.filter((n) => deadlock.cycle.includes(n.id)).map((n) => n.name).join(' → ') || 'cycle'}
          {deadlock.policy !== 'NONE' && <span className="font-normal"> (recovery: {deadlock.policy})</span>}
        </div>
      )}
      {last && (
        <div className="rounded-md border border-emerald-500/50 bg-emerald-500/10 px-3 py-2 text-emerald-700 dark:text-emerald-300">
          Recovered ({last.policy}): victim {last.victimName}
          {last.resource ? `, released ${last.resource}` : ''}
          {recoveries.length > 1 && ` — ${recoveries.length} recoveries total`}
        </div>
      )}
      <dl className="grid grid-cols-3 gap-2 text-center">
        {[
          ['Events', run?.events.length ?? 0],
          ['Threads', run?.threads.size ?? 0],
          ['Elapsed', `${((run?.lastT ?? 0) / 1e9).toFixed(2)} s`],
        ].map(([k, v]) => (
          <div key={k} className="rounded-md border bg-card p-2">
            <dt className="text-[11px] text-muted-foreground">{k}</dt>
            <dd className="text-base font-semibold tabular-nums">{v}</dd>
          </div>
        ))}
      </dl>
      {run?.error && <p className="text-xs text-destructive">{run.error}</p>}
    </div>
  )
}

function SidePanel({ scenario }: { scenario: ScenarioInfo | null }) {
  const run = usePlaygroundStore(selectRun)
  const version = usePlaygroundStore(selectVersion)
  const wfg = usePlaygroundStore(selectWfg)
  const deadlock = usePlaygroundStore(selectDeadlock)
  const recoveries = usePlaygroundStore(selectRecoveries)

  return (
    <aside className="flex w-[26rem] shrink-0 flex-col gap-3 overflow-y-auto border-l p-3">
      <MetricsSummary />
      {scenario && <DiningView scenario={scenario} run={run} version={version} />}
      <section>
        <h2 className="mb-1 text-xs font-medium text-muted-foreground">Wait-for graph</h2>
        <WaitForGraph
          className="aspect-square h-auto rounded-md border"
          graph={wfg}
          deadlock={deadlock}
          lastRecovery={recoveries[recoveries.length - 1] ?? null}
        />
      </section>
    </aside>
  )
}

// ------------------------------------------------------------------ main

function Playground() {
  const scenario = usePlaygroundStore(selectSelectedScenario)
  const run = usePlaygroundStore(selectRun)
  const version = usePlaygroundStore(selectVersion)
  const events = usePlaygroundStore(selectEvents)
  const threads = usePlaygroundStore(selectThreads)
  const intervals = usePlaygroundStore(selectIntervals)
  const deadlock = usePlaygroundStore(selectDeadlock)
  const running = usePlaygroundStore(selectIsRunning)

  return (
    <div className="flex min-w-0 flex-1 flex-col">
      <TopBar scenario={scenario} />
      <div className="flex min-h-0 flex-1">
        <main className="flex min-w-0 flex-1 flex-col gap-2 p-3">
          <Timeline
            className="min-h-0 flex-1"
            threads={threads}
            intervals={intervals}
            events={events}
            nowT={run?.lastT ?? 0}
            version={version}
            live={running}
            highlightThreadIds={deadlock?.cycle}
          />
          <EventLog className="h-64 shrink-0" events={events} threads={threads} version={version} />
        </main>
        <SidePanel scenario={scenario} />
      </div>
    </div>
  )
}

export function App() {
  const loadScenarios = usePlaygroundStore((s) => s.loadScenarios)
  const loadFixture = usePlaygroundStore((s) => s.loadFixture)

  useEffect(() => {
    void loadScenarios()
    const fixture = new URLSearchParams(window.location.search).get('fixture')
    if (fixture) void loadFixture(fixture)
  }, [loadScenarios, loadFixture])

  return (
    <div className="flex h-screen w-screen overflow-hidden bg-background text-foreground">
      <Playground />
    </div>
  )
}
