import { afterEach, describe, expect, it } from 'vitest'
import { cleanup, fireEvent, render, screen } from '@testing-library/react'
import type { Event, EventType } from '@/contract'
import type { ThreadInfo } from '@/store/types'
import { EventLog } from './EventLog'

afterEach(cleanup)

const threads: ThreadInfo[] = [
  { id: 1, name: 'T-1', startT: 0, endT: null, state: 'RUNNING' },
  { id: 2, name: 'T-2', startT: 0, endT: null, state: 'RUNNING' },
]
const TYPES: EventType[] = ['LOCK_ACQUIRED', 'STATE', 'LOG']

function makeEvents(n: number): Event[] {
  return Array.from({ length: n }, (_, i) => ({
    seq: i, t: i * 1000, runId: 'r', threadId: (i % 2) + 1, threadName: `T-${(i % 2) + 1}`,
    type: TYPES[i % 3], resource: i % 3 === 0 ? 'lockA' : null, state: null, data: {},
  }))
}

describe('EventLog', () => {
  it('renders only a window of rows for 50k events', () => {
    render(<EventLog events={makeEvents(50_000)} threads={threads} version={1} />)
    const rows = screen.getAllByTestId('event-row')
    expect(rows.length).toBeGreaterThan(0)
    expect(rows.length).toBeLessThan(100)
    expect(screen.getByTestId('event-log-count').textContent).toContain('50000')
  })

  it('filters by thread and type', () => {
    render(<EventLog events={makeEvents(20)} threads={threads} version={1} />)
    expect(screen.getAllByTestId('event-row')).toHaveLength(20)
    fireEvent.click(screen.getByRole('button', { name: 'T-1' }))
    expect(screen.getAllByTestId('event-row')).toHaveLength(10)
    fireEvent.click(screen.getByRole('button', { name: 'Lock' }))
    // thread 1 = even i; LOCK_ACQUIRED = i % 3 == 0 -> i % 6 == 0 -> 4 of 20
    expect(screen.getAllByTestId('event-row')).toHaveLength(4)
    expect(screen.getByTestId('event-log-count').textContent).toContain('4 / 20')
  })

  it('searches by resource', () => {
    render(<EventLog events={makeEvents(20)} threads={threads} version={1} />)
    fireEvent.change(screen.getByLabelText('Search resource'), { target: { value: 'locka' } })
    expect(screen.getAllByTestId('event-row')).toHaveLength(7)
  })
})
