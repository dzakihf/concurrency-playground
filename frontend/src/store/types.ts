/**
 * Zustand store SHAPE and SELECTOR SIGNATURES. FROZEN contract (lead-owned).
 * D1 implements it in store/index.ts and store/selectors.ts.
 *
 * Performance rule (timeline must stay smooth at 50k+ events):
 * the arrays/maps inside RunData are APPEND-ONLY and MUTATED IN PLACE by ingest();
 * after each ingested batch `version` is incremented. Components that read RunData must
 * subscribe to `version` (or `run.version`) to re-render, and must never mutate RunData themselves.
 */
import type {
  AnyMetric, DeadlockDetectedData, DeadlockRecoveredData, Event, EventType, FixtureFile,
  MetricKind, ParamValue, ScenarioInfo, ThreadState, WfgMetric,
} from '@/contract'

/** One lane of the timeline. Created only by THREAD_START. */
export interface ThreadInfo {
  id: number
  name: string
  /** t (ns) of THREAD_START */
  startT: number
  /** t (ns) of THREAD_END, null while alive */
  endT: number | null
  /** latest STATE */
  state: ThreadState
}

/** Thread state interval derived from consecutive STATE events. end = null while open. */
export interface StateInterval {
  state: ThreadState
  start: number
  end: number | null
  /** seq of the STATE event that opened it */
  seq: number
}

export interface DeadlockInfo extends DeadlockDetectedData {
  seq: number
  t: number
}
export interface RecoveryInfo extends DeadlockRecoveredData {
  seq: number
  t: number
}

export type RunStatus = 'idle' | 'starting' | 'running' | 'ended' | 'error'
export type DataSource = 'live' | 'fixture'

export interface RunData {
  runId: string
  scenarioId: string
  params: Record<string, ParamValue>
  status: RunStatus
  /** all events sorted by seq (append-only; out-of-order arrivals are inserted in place) */
  events: Event[]
  /** threads by id */
  threads: Map<number, ThreadInfo>
  /** thread ids in order of THREAD_START */
  threadOrder: number[]
  /** state intervals per thread, sorted by start */
  intervals: Map<number, StateInterval[]>
  /** latest METRIC per data.kind */
  metrics: Partial<Record<MetricKind, AnyMetric>>
  /** latest wait-for graph (METRIC kind "wfg") */
  wfg: WfgMetric | null
  /** active deadlock: set by DEADLOCK_DETECTED, cleared by DEADLOCK_RECOVERED or RUN_END */
  deadlock: DeadlockInfo | null
  /** every DEADLOCK_RECOVERED so far */
  recoveries: RecoveryInfo[]
  /** highest t seen (ns) */
  lastT: number
  /** incremented after every ingested batch */
  version: number
  error: string | null
}

export interface PlaygroundState {
  scenarios: ScenarioInfo[]
  scenariosLoaded: boolean
  selectedScenarioId: string | null
  /** current param values for the selected scenario (initialized from defaults) */
  params: Record<string, ParamValue>
  /** delay multiplier 0.1..10 (live runs) / replay slowdown factor (fixture mode) */
  speed: number
  source: DataSource
  /** fixture name when source = 'fixture' (from ?fixture=<name>) */
  fixtureName: string | null
  run: RunData | null
  /** global counter mirrored from run.version so selectors can subscribe cheaply */
  version: number
}

export interface PlaygroundActions {
  /** GET /api/scenarios; falls back to fixtures/scenarios.json when the backend is unreachable */
  loadScenarios(): Promise<void>
  selectScenario(id: string): void
  setParam(name: string, value: ParamValue): void
  /** live: POST speed; fixture: changes replay rate */
  setSpeed(speed: number): void
  /** live: POST /api/runs then open the WebSocket; fixture: restart the replay */
  startRun(): Promise<void>
  /** live: POST stop; fixture: stop the replay */
  stopRun(): Promise<void>
  /** add a batch of events to the current run (sorted by seq, de-duplicated by seq) */
  ingest(events: Event[]): void
  /** load and replay frontend/fixtures/<name>.json at real timing scaled by speed */
  loadFixture(name: string): Promise<void>
  reset(): void
}

export type PlaygroundStore = PlaygroundState & PlaygroundActions

// ---------------------------------------------------------------- selector signatures (store/selectors.ts)

export type Selector<T> = (s: PlaygroundStore) => T

/*
 * Selectors MUST return referentially stable values while `version` is unchanged (zustand v5 uses
 * useSyncExternalStore; a fresh array on every call causes an infinite render loop). Derived arrays
 * (selectThreads, selectEventsOfType...) are memoized per run.version. selectMetric(kind) and
 * selectEventsOfType(type) return a cached selector per argument.
 */

export interface Selectors {
  selectRun: Selector<RunData | null>
  selectVersion: Selector<number>
  selectSelectedScenario: Selector<ScenarioInfo | null>
  selectEvents: Selector<Event[]>
  /** threads in lane order */
  selectThreads: Selector<ThreadInfo[]>
  selectIntervals: Selector<Map<number, StateInterval[]>>
  selectWfg: Selector<WfgMetric | null>
  selectDeadlock: Selector<DeadlockInfo | null>
  selectRecoveries: Selector<RecoveryInfo[]>
  selectMetric: <K extends MetricKind>(kind: K) => Selector<Extract<AnyMetric, { kind: K }> | null>
  selectEventsOfType: (type: EventType) => Selector<Event[]>
  selectIsRunning: Selector<boolean>
}

export type { FixtureFile }
