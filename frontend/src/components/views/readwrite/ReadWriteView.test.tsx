import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, describe, expect, it } from 'vitest'

afterEach(cleanup)
import { ReadWriteView } from './ReadWriteView'
import type { RunData } from '@/store/types'
import type { ScenarioInfo } from '@/contract'

const scenario = { id: 'readers-writers' } as unknown as ScenarioInfo

const run = {
  runId: 'r', scenarioId: 'readers-writers', params: {}, status: 'running', events: [],
  threads: new Map(), threadOrder: [], intervals: new Map(),
  metrics: {
    rw: {
      kind: 'rw', mode: 'READER_PREFERENCE',
      inside: [{ threadId: 1, name: 'reader-1', role: 'reader' }, { threadId: 2, name: 'reader-2', role: 'reader' }],
      threads: [
        { threadId: 1, name: 'reader-1', role: 'reader', totalWaitMs: 100, maxWaitMs: 20, accesses: 9, waiting: false },
        { threadId: 2, name: 'reader-2', role: 'reader', totalWaitMs: 200, maxWaitMs: 30, accesses: 8, waiting: false },
        { threadId: 3, name: 'writer-1', role: 'writer', totalWaitMs: 2000, maxWaitMs: 900, accesses: 1, waiting: true },
      ],
    },
  },
  wfg: null, deadlock: null, recoveries: [], lastT: 0, version: 1, error: null,
} as unknown as RunData

describe('ReadWriteView', () => {
  it('shows a placeholder without a run', () => {
    render(<ReadWriteView scenario={scenario} run={null} version={0} />)
    expect(screen.getByText(/Waiting for data/)).toBeTruthy()
  })

  it('lists inside threads, scales bars, flags the starving thread', () => {
    render(<ReadWriteView scenario={scenario} run={run} version={1} />)
    expect(screen.getByTestId('rw-inside').textContent).toContain('reader-2 (reader)')
    expect(screen.getByTestId('rw-bar-3').style.width).toBe('100%')
    expect(screen.getByTestId('rw-bar-1').style.width).toBe('5%')
    const rows = Array.from(document.querySelectorAll('[data-testid^="rw-row-"]')).map((e) => e.getAttribute('data-testid'))
    expect(rows).toEqual(['rw-row-3', 'rw-row-2', 'rw-row-1'])
    expect(screen.getAllByText('starving?').length).toBe(1)
    expect(screen.getByTestId('rw-row-3').textContent).toContain('starving?')
  })
})
