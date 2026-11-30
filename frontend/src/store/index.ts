/**
 * STUB store created by the lead so components compile and render. D1 owns this file and replaces
 * the implementation (keep the export name `usePlaygroundStore` and the PlaygroundStore shape).
 */
import { create } from 'zustand'
import type { Event, ThreadState } from '@/contract'
import * as api from '@/net/api'
import type { PlaygroundStore, RunData } from './types'

export function emptyRun(runId: string, scenarioId: string, params: RunData['params']): RunData {
  return {
    runId, scenarioId, params, status: 'starting', events: [], threads: new Map(), threadOrder: [],
    intervals: new Map(), metrics: {}, wfg: null, deadlock: null, recoveries: [], lastT: 0, version: 0, error: null,
  }
}

/** Minimal in-place ingest (no out-of-order handling). */
export function ingestInto(run: RunData, events: Event[]): void {
  for (const e of events) {
    run.events.push(e)
    run.lastT = Math.max(run.lastT, e.t)
    if (e.type === 'THREAD_START') {
      run.threads.set(e.threadId, { id: e.threadId, name: e.threadName, startT: e.t, endT: null, state: 'RUNNING' })
      run.threadOrder.push(e.threadId)
    } else if (e.type === 'THREAD_END') {
      const th = run.threads.get(e.threadId)
      if (th) th.endT = e.t
    } else if (e.type === 'STATE' && e.state) {
      const th = run.threads.get(e.threadId)
      if (th) th.state = e.state as ThreadState
      const list = run.intervals.get(e.threadId) ?? []
      const last = list[list.length - 1]
      if (last && last.end === null) last.end = e.t
      if (e.state !== 'TERMINATED') list.push({ state: e.state, start: e.t, end: null, seq: e.seq })
      run.intervals.set(e.threadId, list)
    } else if (e.type === 'METRIC') {
      const kind = (e.data as { kind?: string }).kind
      if (kind) (run.metrics as Record<string, unknown>)[kind] = e.data
      if (kind === 'wfg') run.wfg = e.data as unknown as RunData['wfg']
    } else if (e.type === 'RUN_END') {
      run.status = 'ended'
      run.deadlock = null
    } else if (e.type === 'RUN_START') {
      run.status = 'running'
    }
  }
  run.version++
}

export const usePlaygroundStore = create<PlaygroundStore>()((set, get) => ({
  scenarios: [],
  scenariosLoaded: false,
  selectedScenarioId: null,
  params: {},
  speed: 1,
  source: 'live',
  fixtureName: null,
  run: null,
  version: 0,

  async loadScenarios() {
    try {
      const scenarios = await api.fetchScenarios()
      set({ scenarios, scenariosLoaded: true })
      if (!get().selectedScenarioId && scenarios[0]) get().selectScenario(scenarios[0].id)
    } catch {
      set({ scenariosLoaded: true })
    }
  },
  selectScenario(id) {
    const sc = get().scenarios.find((s) => s.id === id)
    const params = Object.fromEntries((sc?.params ?? []).map((p) => [p.name, p.default]))
    set({ selectedScenarioId: id, params })
  },
  setParam(name, value) {
    set({ params: { ...get().params, [name]: value } })
  },
  setSpeed(speed) {
    set({ speed })
  },
  async startRun() {},
  async stopRun() {},
  ingest(events) {
    const run = get().run
    if (!run) return
    ingestInto(run, events)
    set({ version: get().version + 1 })
  },
  async loadFixture() {},
  reset() {
    set({ run: null, version: get().version + 1 })
  },
}))
