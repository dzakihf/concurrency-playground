/**
 * Shared wire contract between the Java backend and the frontend.
 * Mirrors /contract/events.md and the Java records in backend/src/main/java/playground/core.
 * FROZEN: owned by the lead. Request changes instead of editing.
 */

export const EVENT_TYPES = [
  'RUN_START', 'RUN_END',
  'THREAD_START', 'THREAD_END',
  'STATE',
  'LOCK_REQUEST', 'LOCK_ACQUIRED', 'LOCK_RELEASED',
  'SEM_WAIT', 'SEM_ACQUIRED', 'SEM_RELEASE',
  'COND_WAIT', 'COND_WAKE', 'COND_SIGNAL',
  'SHARED_READ', 'SHARED_WRITE',
  'METRIC',
  'DEADLOCK_DETECTED', 'DEADLOCK_RECOVERED',
  'LOG',
] as const
export type EventType = (typeof EVENT_TYPES)[number]

export const THREAD_STATES = ['RUNNING', 'BLOCKED', 'WAITING', 'SLEEPING', 'TERMINATED'] as const
export type ThreadState = (typeof THREAD_STATES)[number]

/** One recorded action. `t` is nanoseconds since run start. */
export interface Event<D = Record<string, unknown>> {
  seq: number
  t: number
  runId: string
  threadId: number
  threadName: string
  type: EventType
  resource: string | null
  state: ThreadState | null
  data: D
}

/** WebSocket message on /ws/runs/{runId}. */
export interface EventBatch {
  events: Event[]
}

// ---------------------------------------------------------------- REST

export type ParamType = 'int' | 'enum' | 'bool'
export type ParamValue = number | string | boolean

export interface ParamSchema {
  name: string
  type: ParamType
  min?: number
  max?: number
  options?: string[]
  default: ParamValue
  label: string
}

export interface ScenarioInfo {
  id: ScenarioId | string
  name: string
  description: string
  chapters: string[]
  params: ParamSchema[]
}

export type ScenarioId = 'race-counter' | 'producer-consumer' | 'dining-philosophers' | 'readers-writers'

/** POST /api/runs */
export interface StartRunRequest {
  scenarioId: string
  params: Record<string, ParamValue>
}
export interface StartRunResponse {
  runId: string
}
/** POST /api/runs/{runId}/speed */
export interface SpeedRequest {
  scale: number
}
/** Error body of any non-2xx response. */
export interface ApiError {
  error: string
}

/** POST /api/bankers */
export interface BankersRequest {
  available: number[]
  max: number[][]
  allocation: number[][]
}
export interface BankersStep {
  /** 0-based index of this check */
  index: number
  /** process index being checked */
  process: number
  need: number[]
  workBefore: number[]
  /** true if need <= work, so the process can finish and release its allocation */
  granted: boolean
  /** work after releasing the allocation (equals workBefore when not granted) */
  workAfter: number[]
  /** finish[] after this step */
  finish: boolean[]
}
export interface BankersResponse {
  safe: boolean
  /** safe sequence of process indices (partial when unsafe) */
  sequence: number[]
  need: number[][]
  steps: BankersStep[]
}

// ---------------------------------------------------------------- Event payloads (data)

export interface RunStartData { scenarioId: string; params: Record<string, ParamValue> }
export interface RunEndData { reason: 'completed' | 'stopped' | 'error'; error?: string }
export interface LogData { level: 'info' | 'warn' | 'error'; message: string }
export interface LockData { holdCount?: number }
export interface SemData { permits: number }
export interface CondData { lock: string; all?: boolean }
export interface SharedData { value: number }

export interface WaitEdge { from: number; fromName: string; to: number; toName: string; resource: string }
export interface WfgNode { id: number; name: string }

/** METRIC kind "wfg": emitted by the deadlock detector every poll (~200 ms). */
export interface WfgMetric {
  kind: 'wfg'
  nodes: WfgNode[]
  edges: WaitEdge[]
  /** thread ids of a currently detected cycle, empty if none */
  cycle: number[]
}
export interface DeadlockDetectedData {
  cycle: number[]
  edges: WaitEdge[]
  nodes: WfgNode[]
  policy: RecoveryMode
}
export type RecoveryMode = 'NONE' | 'KILL_VICTIM' | 'PREEMPT'
export interface DeadlockRecoveredData {
  victim: number
  victimName: string
  policy: Exclude<RecoveryMode, 'NONE'>
  resource: string | null
}

/** METRIC kind "race": final (and optionally periodic, with final=false) result of RaceCounter. */
export interface RaceMetric {
  kind: 'race'
  mode: 'UNSAFE' | 'MUTEX' | 'ATOMIC'
  expected: number
  actual: number
  lost: number
  final: boolean
}

/** METRIC kind "buffer": ProducerConsumer state after every buffer change. */
export interface BufferMetric {
  kind: 'buffer'
  mode: 'UNSAFE' | 'BUSY_WAIT' | 'SEMAPHORE' | 'MONITOR'
  capacity: number
  /** item id per slot, null = empty */
  slots: (number | null)[]
  produced: number
  consumed: number
  /** item ids consumed more than once */
  duplicates: number[]
  /** item ids produced but overwritten / never consumable */
  lost: number[]
  final: boolean
}

export type PhilosopherState = 'THINKING' | 'HUNGRY' | 'EATING'
/** METRIC kind "dining": after every state or fork change. Fork i lies between philosopher i and i+1 (mod n); philosopher i's left fork is fork-i, right fork is fork-((i+1) mod n). */
export interface DiningMetric {
  kind: 'dining'
  mode: 'NAIVE' | 'ORDERED' | 'WAITER' | 'TRY_LOCK'
  n: number
  philosophers: { index: number; threadId: number; name: string; state: PhilosopherState; eatCount: number }[]
  /** holder = philosopher index or null */
  forks: { index: number; resource: string; holder: number | null }[]
}

/** METRIC kind "rw": ReadersWriters state after every enter/leave. */
export interface RwMetric {
  kind: 'rw'
  mode: 'READER_PREFERENCE' | 'WRITER_PREFERENCE' | 'FAIR'
  inside: { threadId: number; name: string; role: 'reader' | 'writer' }[]
  threads: {
    threadId: number
    name: string
    role: 'reader' | 'writer'
    /** cumulative ms spent waiting to enter */
    totalWaitMs: number
    /** longest single wait in ms */
    maxWaitMs: number
    accesses: number
    waiting: boolean
  }[]
}

export type AnyMetric = WfgMetric | RaceMetric | BufferMetric | DiningMetric | RwMetric
export type MetricKind = AnyMetric['kind']

/** Fixture file format: frontend/fixtures/<name>.json */
export interface FixtureFile {
  name: string
  description: string
  scenarioId: string
  params: Record<string, ParamValue>
  events: Event[]
}
