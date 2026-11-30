/**
 * Prop interfaces of the main components. FROZEN contract (lead-owned).
 * Components are presentational: the app shell (E1) reads the store and passes props.
 * Exception: scenario views receive the whole RunData and read the metric they need.
 */
import type { Event, EventType, ParamSchema, ParamValue, ScenarioInfo, WfgMetric } from '@/contract'
import type { DeadlockInfo, RecoveryInfo, RunData, StateInterval, ThreadInfo } from '@/store/types'

/** components/timeline/Timeline.tsx — export function Timeline */
export interface TimelineProps {
  /** lanes, in display order */
  threads: ThreadInfo[]
  intervals: Map<number, StateInterval[]>
  /** all events sorted by seq; the timeline draws markers for LOCK_ACQUIRED / LOCK_RELEASED (and others it chooses) */
  events: Event[]
  /** latest t (ns) of the run; the live edge */
  nowT: number
  /** changes whenever the arrays above were mutated; redraw trigger */
  version: number
  /** true while the run is live (enables follow-live) */
  live: boolean
  /** thread ids to highlight (e.g. deadlock cycle) */
  highlightThreadIds?: number[]
  onEventClick?: (e: Event) => void
  className?: string
}

/** components/graph/WaitForGraph.tsx — export function WaitForGraph */
export interface WaitForGraphProps {
  graph: WfgMetric | null
  /** active deadlock: cycle nodes and edges drawn red */
  deadlock: DeadlockInfo | null
  /** most recent recovery, animated when it changes */
  lastRecovery: RecoveryInfo | null
  className?: string
}

/** components/controls/ParamControls.tsx — export function ParamControls */
export interface ParamControlsProps {
  schema: ParamSchema[]
  values: Record<string, ParamValue>
  onChange: (name: string, value: ParamValue) => void
  disabled?: boolean
  className?: string
}

/** components/eventlog/EventLog.tsx — export function EventLog */
export interface EventLogProps {
  events: Event[]
  threads: ThreadInfo[]
  version: number
  /** initial filters; the component owns its filter UI state */
  initialThreadIds?: number[]
  initialTypes?: EventType[]
  /** called when the user clicks a row */
  onSelect?: (e: Event) => void
  className?: string
}

/**
 * Every scenario view (components/views/<x>/<X>View.tsx):
 *   race/RaceView, prodcons/ProdConsView, dining/DiningView, readwrite/ReadWriteView
 * reads its METRIC kind from run.metrics and re-renders on `version`.
 */
export interface ScenarioViewProps {
  scenario: ScenarioInfo
  run: RunData | null
  version: number
  className?: string
}
