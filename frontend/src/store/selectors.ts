/**
 * STUB selectors created by the lead. D1 owns this file (keep the names; see Selectors in types.ts).
 */
import type { AnyMetric, Event, EventType, MetricKind } from '@/contract'
import type { PlaygroundStore, Selector, ThreadInfo } from './types'

const EMPTY_EVENTS: Event[] = []
const EMPTY_THREADS: ThreadInfo[] = []
const EMPTY_INTERVALS = new Map()

export const selectRun: Selector<PlaygroundStore['run']> = (s) => s.run
export const selectVersion: Selector<number> = (s) => s.version
export const selectSelectedScenario = (s: PlaygroundStore) =>
  s.scenarios.find((x) => x.id === s.selectedScenarioId) ?? null
export const selectEvents: Selector<Event[]> = (s) => s.run?.events ?? EMPTY_EVENTS

let threadsCache: { version: number; value: ThreadInfo[] } = { version: -1, value: EMPTY_THREADS }
export const selectThreads: Selector<ThreadInfo[]> = (s) => {
  if (!s.run) return EMPTY_THREADS
  if (threadsCache.version !== s.version) {
    const run = s.run
    threadsCache = { version: s.version, value: run.threadOrder.map((id) => run.threads.get(id)!).filter(Boolean) }
  }
  return threadsCache.value
}
export const selectIntervals = (s: PlaygroundStore) => s.run?.intervals ?? EMPTY_INTERVALS
export const selectWfg = (s: PlaygroundStore) => s.run?.wfg ?? null
export const selectDeadlock = (s: PlaygroundStore) => s.run?.deadlock ?? null
const EMPTY_REC: never[] = []
export const selectRecoveries = (s: PlaygroundStore) => s.run?.recoveries ?? EMPTY_REC

export function selectMetric<K extends MetricKind>(kind: K): Selector<Extract<AnyMetric, { kind: K }> | null> {
  return (s) => (s.run?.metrics[kind] as Extract<AnyMetric, { kind: K }> | undefined) ?? null
}

export function selectEventsOfType(type: EventType): Selector<Event[]> {
  let cache: { version: number; value: Event[] } = { version: -1, value: EMPTY_EVENTS }
  return (s) => {
    if (cache.version !== s.version) cache = { version: s.version, value: (s.run?.events ?? []).filter((e) => e.type === type) }
    return cache.value
  }
}

export const selectIsRunning = (s: PlaygroundStore) => s.run?.status === 'running' || s.run?.status === 'starting'
