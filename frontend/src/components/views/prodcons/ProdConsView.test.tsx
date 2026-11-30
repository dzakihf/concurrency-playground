import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, render, screen, within } from '@testing-library/react'
import type { BufferMetric, ScenarioInfo } from '@/contract'
import type { RunData } from '@/store/types'
import { ProdConsView } from './ProdConsView'

const scenario: ScenarioInfo = { id: 'producer-consumer', name: 'PC', description: '', chapters: [], params: [] }

function runWith(metric: BufferMetric): RunData {
  return {
    runId: 'p1', scenarioId: 'producer-consumer', params: {}, status: 'running',
    events: [],
    threads: new Map([[1, { id: 1, name: 'producer-0', startT: 0, endT: null, state: 'BLOCKED' }]]),
    threadOrder: [1], intervals: new Map(), metrics: { buffer: metric },
    wfg: null, deadlock: null, recoveries: [], lastT: 0, version: 1, error: null,
  }
}

afterEach(cleanup)

describe('ProdConsView', () => {
  it('shows a placeholder without a run', () => {
    render(<ProdConsView scenario={scenario} run={null} version={0} />)
    expect(screen.getByText(/fixed-size buffer/)).toBeTruthy()
  })

  it('renders slots with ids and flags duplicates and lost items', () => {
    const m: BufferMetric = {
      kind: 'buffer', mode: 'UNSAFE', capacity: 4, slots: [7, null, 9, 11],
      produced: 12, consumed: 6, duplicates: [9], lost: [11, 3], final: false,
    }
    render(<ProdConsView scenario={scenario} run={runWith(m)} version={1} />)
    expect(screen.getAllByTestId('buffer-slot')).toHaveLength(4)
    expect(screen.getByText('#7')).toBeTruthy()
    expect(within(screen.getByTestId('duplicate-items')).getByText('#9')).toBeTruthy()
    expect(within(screen.getByTestId('lost-items')).getByText('#3')).toBeTruthy()
    expect(screen.getByTestId('blocked-threads').textContent).toContain('producer-0')
  })

  it('shows no flag lists when clean', () => {
    const m: BufferMetric = {
      kind: 'buffer', mode: 'SEMAPHORE', capacity: 2, slots: [null, null],
      produced: 5, consumed: 5, duplicates: [], lost: [], final: true,
    }
    render(<ProdConsView scenario={scenario} run={runWith(m)} version={1} />)
    expect(screen.queryByTestId('lost-items')).toBeNull()
    expect(screen.queryByTestId('duplicate-items')).toBeNull()
  })
})
