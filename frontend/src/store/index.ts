/**
 * Zustand store: scenarios/params/speed + the current run (live over WebSocket or fixture replay).
 * RunData is mutated in place by ingest(); run.version and state.version are bumped once per batch.
 */
import { create } from 'zustand'
import type { Event, FixtureFile, ParamValue, ScenarioInfo } from '@/contract'
import * as api from '@/net/api'
import { connectRun, type RunStream } from '@/net/ws'
import { loadFixtureFile, loadFixtureScenarios, Replayer } from './fixtures'
import { emptyRun, ingestInto } from './ingest'
import type { PlaygroundStore, RunData } from './types'

export { emptyRun, ingestInto }
export { getFixtureNameFromUrl } from './fixtures'

const COALESCE_MS = 50
const clampSpeed = (v: number) => Math.min(10, Math.max(0.1, v))

let stream: RunStream | null = null
let replayer: Replayer | null = null
let loadedFixture: FixtureFile | null = null
/** bumped on every start/load/reset so stale async results are ignored */
let epoch = 0

// ---- coalesced ingestion for live frames
let pending: { run: RunData; events: Event[] } | null = null
let flushTimer: ReturnType<typeof setTimeout> | null = null

function flushPending() {
  if (flushTimer) clearTimeout(flushTimer)
  flushTimer = null
  const p = pending
  pending = null
  if (!p || usePlaygroundStore.getState().run !== p.run) return
  usePlaygroundStore.getState().ingest(p.events)
}

/** Queue events for the given run; at most one store update per ~50 ms. */
function queueIngest(run: RunData, events: Event[]) {
  if (pending && pending.run !== run) pending = null
  if (!pending) pending = { run, events: [] }
  const buf = pending.events
  for (const e of events) buf.push(e)
  if (!flushTimer) flushTimer = setTimeout(flushPending, COALESCE_MS)
}

function stopSources() {
  epoch++
  stream?.close()
  stream = null
  replayer?.stop()
  replayer = null
  if (flushTimer) clearTimeout(flushTimer)
  flushTimer = null
  pending = null
}

function defaultsOf(sc: ScenarioInfo | undefined): Record<string, ParamValue> {
  return Object.fromEntries((sc?.params ?? []).map((p) => [p.name, p.default]))
}

export const usePlaygroundStore = create<PlaygroundStore>()((set, get) => {
  /** make the store notice an in-place change of the current run that did not go through ingest */
  const touch = () => {
    const run = get().run
    if (run) run.version++
    set({ version: get().version + 1 })
  }

  const startReplay = (fx: FixtureFile) => {
    replayer?.stop()
    const { speed } = get()
    const run = emptyRun(fx.name, fx.scenarioId, fx.params)
    set({ run, version: get().version + 1 })
    replayer = new Replayer(
      [...fx.events].sort((a, b) => a.seq - b.seq),
      speed,
      (batch) => {
        if (get().run === run) get().ingest(batch)
      },
      () => {},
    )
    replayer.start()
  }

  return {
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
      let scenarios: ScenarioInfo[] | null = null
      try {
        scenarios = await api.fetchScenarios()
      } catch {
        scenarios = await loadFixtureScenarios()
      }
      set({ scenarios: scenarios ?? [], scenariosLoaded: true })
      const { selectedScenarioId, params } = get()
      if (scenarios?.length) {
        if (!selectedScenarioId) get().selectScenario(scenarios[0].id)
        else if (Object.keys(params).length === 0) {
          set({ params: defaultsOf(scenarios.find((s) => s.id === selectedScenarioId)) })
        }
      }
    },

    selectScenario(id) {
      const sc = get().scenarios.find((s) => s.id === id)
      set({ selectedScenarioId: id, params: defaultsOf(sc) })
    },

    setParam(name, value) {
      set({ params: { ...get().params, [name]: value } })
    },

    setSpeed(speed) {
      const v = clampSpeed(speed)
      set({ speed: v })
      if (get().source === 'fixture') {
        replayer?.setSpeed(v)
        return
      }
      const run = get().run
      if (run?.runId && (run.status === 'running' || run.status === 'starting')) {
        api.setRunSpeed(run.runId, v).catch(() => {})
      }
    },

    async startRun() {
      const state = get()
      if (state.source === 'fixture') {
        const fx = loadedFixture ?? (state.fixtureName ? await loadFixtureFile(state.fixtureName) : null)
        if (!fx) return
        loadedFixture = fx
        stopSources()
        startReplay(fx)
        return
      }
      const scenarioId = state.selectedScenarioId
      if (!scenarioId) return
      stopSources()
      const myEpoch = epoch
      const params = { ...state.params }
      const starting = emptyRun('', scenarioId, params)
      set({ run: starting, version: get().version + 1 })
      let runId: string
      try {
        runId = (await api.startRun(scenarioId, params)).runId
      } catch (err) {
        if (myEpoch !== epoch) return
        starting.status = 'error'
        starting.error = err instanceof Error ? err.message : String(err)
        touch()
        return
      }
      if (myEpoch !== epoch) {
        // stopped/reset while the POST was in flight: stop the orphan run
        api.stopRun(runId).catch(() => {})
        return
      }
      const run = emptyRun(runId, scenarioId, params)
      set({ run, version: get().version + 1 })
      stream = connectRun(runId, {
        onEvents: (events) => queueIngest(run, events),
        onEnd: () => {
          flushPending()
          if (get().run === run && run.status !== 'ended') {
            run.status = 'ended'
            run.deadlock = null
            touch()
          }
        },
        onError: (msg) => {
          flushPending()
          if (get().run === run && run.status !== 'ended') {
            run.status = 'error'
            run.error = msg
            touch()
          }
        },
      })
      // speed chosen before the run existed
      if (get().speed !== 1) api.setRunSpeed(runId, get().speed).catch(() => {})
    },

    async stopRun() {
      const { source, run } = get()
      if (source === 'fixture') {
        replayer?.stop()
        if (run && run.status !== 'ended') {
          run.status = 'ended'
          run.deadlock = null
          touch()
        }
        return
      }
      if (!run?.runId) {
        // POST /api/runs still in flight or failed: cancel it
        if (run) {
          epoch++
          if (run.status === 'starting') {
            run.status = 'ended'
            touch()
          }
        }
        return
      }
      try {
        await api.stopRun(run.runId)
      } catch (err) {
        if (get().run === run) {
          run.error = err instanceof Error ? err.message : String(err)
          touch()
        }
      }
    },

    ingest(events) {
      const run = get().run
      if (!run) return
      if (ingestInto(run, events) > 0) set({ version: get().version + 1 })
    },

    async loadFixture(name) {
      stopSources()
      const myEpoch = epoch
      set({ source: 'fixture', fixtureName: name, run: null, version: get().version + 1 })
      const fx = await loadFixtureFile(name)
      if (myEpoch !== epoch) return
      if (!fx) {
        loadedFixture = null
        const run = emptyRun(name, get().selectedScenarioId ?? '', {})
        run.status = 'error'
        run.error = `fixture "${name}" not found`
        set({ run, version: get().version + 1 })
        return
      }
      loadedFixture = fx
      set({ selectedScenarioId: fx.scenarioId, params: { ...fx.params } })
      startReplay(fx)
    },

    reset() {
      stopSources()
      set({ run: null, version: get().version + 1 })
    },
  }
})
