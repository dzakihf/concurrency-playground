import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, render, screen, within } from '@testing-library/react'
import type { ScenarioInfo } from '@/contract'
import type { RaceMetric } from '@/contract'
import type { RunData } from '@/store/types'
import { RaceView } from './RaceView'
import { useRaceHistory } from './historyStore'

const scenario: ScenarioInfo = { id: 'race-counter', name: 'Race', description: '', chapters: [], params: [] }

function runWith(runId: string, metric: RaceMetric): RunData {
  return {
    runId, scenarioId: 'race-counter', params: { threads: 4, increments: 1000 }, status: 'ended',
    events: [], threads: new Map(), threadOrder: [], intervals: new Map(), metrics: { race: metric },
    wfg: null, deadlock: null, recoveries: [], lastT: 0, version: 1, error: null,
  }
}

afterEach(() => {
  cleanup()
  useRaceHistory.getState().clear()
})

describe('RaceView', () => {
  it('shows a placeholder without a run', () => {
    render(<RaceView scenario={scenario} run={null} version={0} />)
    expect(screen.getByText(/not atomic/)).toBeTruthy()
  })

  it('shows expected, actual and lost, and records history once per run', () => {
    const m: RaceMetric = { kind: 'race', mode: 'UNSAFE', expected: 4000, actual: 3500, lost: 500, final: true }
    const run = runWith('r1', m)
    const { rerender } = render(<RaceView scenario={scenario} run={run} version={1} />)
    expect(screen.getByText('4,000')).toBeTruthy()
    expect(screen.getAllByText('3,500').length).toBeGreaterThan(0)
    expect(within(screen.getByTestId('race-lost')).getByText('500')).toBeTruthy()
    rerender(<RaceView scenario={scenario} run={run} version={2} />)
    expect(screen.getAllByTestId('race-history-row')).toHaveLength(1)
    rerender(<RaceView scenario={scenario} run={runWith('r2', { ...m, mode: 'MUTEX', actual: 4000, lost: 0 })} version={3} />)
    expect(screen.getAllByTestId('race-history-row')).toHaveLength(2)
  })

  it('shows progress for non-final metrics and does not record', () => {
    const m: RaceMetric = { kind: 'race', mode: 'ATOMIC', expected: 100, actual: 40, lost: 0, final: false }
    render(<RaceView scenario={scenario} run={runWith('r3', m)} version={1} />)
    expect(screen.getByTestId('race-progress')).toBeTruthy()
    expect(screen.queryAllByTestId('race-history-row')).toHaveLength(0)
  })
})
