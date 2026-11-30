import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { Event, FixtureFile } from '@/contract'

const files: Record<string, FixtureFile> = {}
vi.mock('./fixtures', async (importOriginal) => {
  const orig = await importOriginal<typeof import('./fixtures')>()
  return {
    ...orig,
    loadFixtureFile: async (name: string) => files[name] ?? null,
    loadFixtureScenarios: async () => null,
  }
})

import { usePlaygroundStore } from './index'

const e = (seq: number, t: number, type: Event['type'], data: Record<string, unknown> = {}): Event => ({
  seq, t, runId: 'fx', threadId: 1, threadName: 'w', type, resource: null, state: null, data,
})

files.demo = {
  name: 'demo', description: '', scenarioId: 'race-counter', params: { threads: 2 },
  events: [
    e(1, 0, 'RUN_START'),
    e(2, 500e6, 'THREAD_START'),
    e(3, 1000e6, 'RUN_END', { reason: 'completed' }),
  ],
}

describe('store fixture mode', () => {
  beforeEach(() => {
    vi.useFakeTimers()
    usePlaygroundStore.getState().reset()
    usePlaygroundStore.setState({ speed: 1, selectedScenarioId: 'dining-philosophers', params: {} })
  })
  afterEach(() => {
    usePlaygroundStore.getState().reset()
    vi.useRealTimers()
  })

  it('replays at real timing, selects the fixture scenario, supports speed change, stop and restart', async () => {
    const s = usePlaygroundStore
    await s.getState().loadFixture('demo')
    expect(s.getState().source).toBe('fixture')
    expect(s.getState().selectedScenarioId).toBe('race-counter')
    expect(s.getState().params).toEqual({ threads: 2 })
    expect(s.getState().run!.events).toHaveLength(1)
    expect(s.getState().run!.status).toBe('running')

    vi.advanceTimersByTime(499)
    expect(s.getState().run!.events).toHaveLength(1)
    vi.advanceTimersByTime(2)
    expect(s.getState().run!.events).toHaveLength(2)
    expect(s.getState().run!.threadOrder).toEqual([1])

    s.getState().setSpeed(2) // remaining 500ms -> 1000ms
    vi.advanceTimersByTime(900)
    expect(s.getState().run!.status).toBe('running')
    vi.advanceTimersByTime(150)
    expect(s.getState().run!.status).toBe('ended')

    await s.getState().startRun() // restart
    expect(s.getState().run!.events).toHaveLength(1)
    expect(s.getState().run!.status).toBe('running')
    await s.getState().stopRun()
    expect(s.getState().run!.status).toBe('ended')
    vi.advanceTimersByTime(5000)
    expect(s.getState().run!.events).toHaveLength(1)
  })

  it('unknown fixture gives an error run', async () => {
    await usePlaygroundStore.getState().loadFixture('nope')
    expect(usePlaygroundStore.getState().run).toMatchObject({ status: 'error' })
  })
})
