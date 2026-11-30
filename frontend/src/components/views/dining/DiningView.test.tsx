import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

afterEach(cleanup)
import { DiningView } from './DiningView'
import type { RunData } from '@/store/types'
import type { ScenarioInfo } from '@/contract'

const scenario = { id: 'dining-philosophers' } as unknown as ScenarioInfo

function makeRun(deadlockCycle: number[] | null): RunData {
  const n = 5
  return {
    runId: 'r', scenarioId: 'dining-philosophers', params: {}, status: 'running', events: [],
    threads: new Map(), threadOrder: [], intervals: new Map(),
    metrics: {
      dining: {
        kind: 'dining', mode: 'NAIVE', n,
        philosophers: Array.from({ length: n }, (_, i) => ({
          index: i, threadId: 10 + i, name: `philosopher-${i}`, state: i === 0 ? 'EATING' : 'HUNGRY', eatCount: i,
        })),
        forks: Array.from({ length: n }, (_, i) => ({ index: i, resource: `fork-${i}`, holder: i === 0 ? 0 : null })),
      },
    },
    wfg: null,
    deadlock: deadlockCycle ? ({ cycle: deadlockCycle, edges: [], nodes: [], policy: 'NONE', seq: 1, t: 1 } as never) : null,
    recoveries: [], lastT: 0, version: 1, error: null,
  } as unknown as RunData
}

describe('DiningView', () => {
  it('shows a placeholder without a run', () => {
    render(<DiningView scenario={scenario} run={null} version={0} />)
    expect(screen.getByText(/Waiting for data/)).toBeTruthy()
  })

  it('renders philosophers and forks', () => {
    render(<DiningView scenario={scenario} run={makeRun(null)} version={1} />)
    expect(document.querySelectorAll('[data-testid^="philosopher-"]').length).toBe(5)
    expect(document.querySelectorAll('[data-testid^="fork-"]').length).toBe(5)
    expect(screen.getByTestId('fork-0').getAttribute('data-holder')).toBe('0')
    expect(screen.queryByText('DEADLOCK')).toBeNull()
  })

  it('marks deadlocked philosophers', () => {
    render(<DiningView scenario={scenario} run={makeRun([10, 11])} version={1} />)
    expect(screen.getByTestId('philosopher-0').getAttribute('data-deadlocked')).toBe('true')
    expect(screen.getByTestId('philosopher-2').getAttribute('data-deadlocked')).toBe('false')
    expect(screen.getAllByText('DEADLOCK').length).toBe(3)
  })
})
