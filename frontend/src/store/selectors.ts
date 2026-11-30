/**
 * Selectors. All return referentially stable values while run.version is unchanged.
 */
import type { AnyMetric, Event, EventType, MetricKind } from '@/contract'
import type {
  DeadlockInfo, PlaygroundStore, RecoveryInfo, RunData, Selector, StateInterval, ThreadInfo,
} from './types'

const EMPTY_EVENTS: Event[] = []
const EMPTY_THREADS: ThreadInfo[] = []
const EMPTY_INTERVALS = new Map<number, StateInterval[]>()
const EMPTY_REC: RecoveryInfo[] = []

export const selectRun: Selector<RunData | null> = (s) => s.run
export const selectVersion: Selector<number> = (s) => s.version
export const selectSelectedScenario = (s: PlaygroundStore) =>
  s.scenarios.find((x) => x.id === s.selectedScenarioId) ?? null
export const selectEvents: Selector<Event[]> = (s) => s.run?.events ?? EMPTY_EVENTS

const threadsCache = new WeakMap<RunData, { version: number; value: ThreadInfo[] }>()
export const selectThreads: Selector<ThreadInfo[]> = (s) => {
  const run = s.run
  if (!run) return EMPTY_THREADS
  const c = threadsCache.get(run)
  if (c && c.version === run.version) return c.value
  const value: ThreadInfo[] = []
  for (const id of run.threadOrder) {
    const th = run.threads.get(id)
    if (th) value.push(th)
  }
  threadsCache.set(run, { version: run.version, value })
  return value
}
export const selectIntervals: Selector<Map<number, StateInterval[]>> = (s) => s.run?.intervals ?? EMPTY_INTERVALS
export const selectWfg = (s: PlaygroundStore) => s.run?.wfg ?? null
export const selectDeadlock: Selector<DeadlockInfo | null> = (s) => s.run?.deadlock ?? null
export const selectRecoveries: Selector<RecoveryInfo[]> = (s) => s.run?.recoveries ?? EMPTY_REC

const metricSelectors = new Map<MetricKind, Selector<unknown>>()
export function selectMetric<K extends MetricKind>(kind: K): Selector<Extract<AnyMetric, { kind: K }> | null> {
  let sel = metricSelectors.get(kind)
  if (!sel) {
    sel = (s) => (s.run?.metrics[kind] as AnyMetric | undefined) ?? null
    metricSelectors.set(kind, sel)
  }
  return sel as Selector<Extract<AnyMetric, { kind: K }> | null>
}

const typeSelectors = new Map<EventType, Selector<Event[]>>()
export function selectEventsOfType(type: EventType): Selector<Event[]> {
  let sel = typeSelectors.get(type)
  if (!sel) {
    const cache = new WeakMap<RunData, { version: number; value: Event[] }>()
    sel = (s) => {
      const run = s.run
      if (!run) return EMPTY_EVENTS
      const c = cache.get(run)
      if (c && c.version === run.version) return c.value
      const value = run.events.filter((e) => e.type === type)
      cache.set(run, { version: run.version, value })
      return value
    }
    typeSelectors.set(type, sel)
  }
  return sel
}

export const selectIsRunning: Selector<boolean> = (s) => s.run?.status === 'running' || s.run?.status === 'starting'
