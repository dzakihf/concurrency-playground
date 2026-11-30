/** App shell: sidebar scenario picker, top bar controls, timeline, side panel, event log; hash routing. */
import { useEffect, useSyncExternalStore, type ComponentType } from 'react'
import { Activity, Calculator, Play, Square } from 'lucide-react'
import type { ScenarioViewProps } from '@/components/contracts'
import type { ScenarioInfo } from '@/contract'
import { ParamControls } from '@/components/controls/ParamControls'
import { EventLog } from '@/components/eventlog/EventLog'
import { WaitForGraph } from '@/components/graph/WaitForGraph'
import { Timeline } from '@/components/timeline/Timeline'
import { RaceView } from '@/components/views/race/RaceView'
import { ProdConsView } from '@/components/views/prodcons/ProdConsView'
import { DiningView } from '@/components/views/dining/DiningView'
import { ReadWriteView } from '@/components/views/readwrite/ReadWriteView'
import { BankersPage } from '@/pages/bankers/BankersPage'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Slider } from '@/components/ui/slider'
import { cn } from '@/lib/utils'
import { usePlaygroundStore } from '@/store'
import {
  selectDeadlock, selectEvents, selectIntervals, selectIsRunning, selectRecoveries,
  selectRun, selectSelectedScenario, selectThreads, selectVersion, selectWfg,
} from '@/store/selectors'

// ------------------------------------------------------------------ routing

type Route = 'playground' | 'bankers'

function currentRoute(): Route {
  return window.location.hash.startsWith('#/bankers') ? 'bankers' : 'playground'
}
function subscribeHash(cb: () => void) {
  window.addEventListener('hashchange', cb)
  return () => window.removeEventListener('hashchange', cb)
}
function useRoute(): Route {
  return useSyncExternalStore(subscribeHash, currentRoute, () => 'playground')
}

// ------------------------------------------------------------------ helpers

const SCENARIO_VIEWS: Record<string, ComponentType<ScenarioViewProps>> = {
  'race-counter': RaceView,
  'producer-consumer': ProdConsView,
  'dining-philosophers': DiningView,
  'readers-writers': ReadWriteView,
}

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

// ------------------------------------------------------------------ sidebar

function Sidebar({ route }: { route: Route }) {
  const scenarios = usePlaygroundStore((s) => s.scenarios)
  const loaded = usePlaygroundStore((s) => s.scenariosLoaded)
  const selectedId = usePlaygroundStore((s) => s.selectedScenarioId)
  const selectScenario = usePlaygroundStore((s) => s.selectScenario)
  const running = usePlaygroundStore(selectIsRunning)

  return (
    <aside className="flex w-60 shrink-0 flex-col gap-2 overflow-y-auto border-r bg-sidebar p-3 text-sidebar-foreground">
      <div className="flex items-center gap-2 px-1 pb-1 text-sm font-semibold">
        <Activity className="size-4" /> Concurrency Playground
      </div>
      <nav aria-label="Scenarios" className="flex flex-col gap-1.5">
        {scenarios.map((sc: ScenarioInfo) => {
          const active = route === 'playground' && sc.id === selectedId
          return (
            <a
              key={sc.id}
              href="#/"
              aria-current={active ? 'page' : undefined}
              onClick={() => {
                if (!running) selectScenario(sc.id)
              }}
              className={cn(
                'flex flex-col gap-1 rounded-md border p-2 text-left text-sm transition-colors hover:bg-sidebar-accent',
                active ? 'border-primary bg-sidebar-accent' : 'border-transparent',
              )}
            >
              <span className="font-medium">{sc.name}</span>
              <span className="flex flex-wrap gap-1">
                {sc.chapters.map((c) => (
                  <Badge key={c} variant="secondary" className="px-1.5 text-[10px]">{c}</Badge>
                ))}
              </span>
              <span className="text-xs text-muted-foreground">{sc.description}</span>
            </a>
          )
        })}
        {loaded && scenarios.length === 0 && (
          <p className="px-1 text-xs text-muted-foreground">No scenarios available (is the backend running?)</p>
        )}
      </nav>
      <div className="mt-auto border-t pt-2">
        <a
          href="#/bankers"
          aria-current={route === 'bankers' ? 'page' : undefined}
          className={cn(
            'flex items-center gap-2 rounded-md p-2 text-sm hover:bg-sidebar-accent',
            route === 'bankers' && 'bg-sidebar-accent font-medium',
          )}
        >
          <Calculator className="size-4" /> Banker's algorithm
        </a>
      </div>
    </aside>
  )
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
        <h1 className="truncate text-sm font-semibold">{scenario?.name ?? 'Select a scenario'}</h1>
        <div className="mt-1 flex items-center gap-1.5">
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
  const View = scenario ? SCENARIO_VIEWS[scenario.id] : undefined

  return (
    <aside className="flex w-[26rem] shrink-0 flex-col gap-3 overflow-y-auto border-l p-3">
      <MetricsSummary />
      {scenario && View && <View scenario={scenario} run={run} version={version} />}
      <section>
        <h2 className="mb-1 text-xs font-medium text-muted-foreground">Wait-for graph</h2>
        <WaitForGraph
          className="h-56 rounded-md border"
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
  const route = useRoute()

  useEffect(() => {
    void loadScenarios()
    const fixture = new URLSearchParams(window.location.search).get('fixture')
    if (fixture) void loadFixture(fixture)
  }, [loadScenarios, loadFixture])

  return (
    <div className="flex h-screen w-screen overflow-hidden bg-background text-foreground">
      <Sidebar route={route} />
      {route === 'bankers' ? (
        <div className="min-w-0 flex-1 overflow-y-auto">
          <BankersPage />
        </div>
      ) : (
        <Playground />
      )}
    </div>
  )
}
