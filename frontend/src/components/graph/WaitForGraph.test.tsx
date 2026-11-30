import { cleanup, render, screen } from '@testing-library/react'
import { afterEach, beforeAll, describe, expect, it } from 'vitest'
import type { WfgMetric } from '@/contract'
import type { DeadlockInfo } from '@/store/types'
import { WaitForGraph } from './WaitForGraph'

beforeAll(() => {
  class RO {
    observe() {}
    unobserve() {}
    disconnect() {}
  }
  globalThis.ResizeObserver ??= RO as unknown as typeof ResizeObserver
  globalThis.DOMMatrixReadOnly ??= class {
    m22 = 1
  } as unknown as typeof DOMMatrixReadOnly
})

afterEach(cleanup)

const nodes = [0, 1].map((i) => ({ id: i, name: `philosopher-${i}` }))
const edges = [
  { from: 0, fromName: 'philosopher-0', to: 1, toName: 'philosopher-1', resource: 'fork-1' },
  { from: 1, fromName: 'philosopher-1', to: 0, toName: 'philosopher-0', resource: 'fork-0' },
]
const graph: WfgMetric = { kind: 'wfg', nodes, edges, cycle: [0, 1] }
const deadlock: DeadlockInfo = { seq: 1, t: 1, cycle: [0, 1], edges, nodes, policy: 'NONE' }

describe('WaitForGraph', () => {
  it('renders the empty state', () => {
    render(<WaitForGraph graph={null} deadlock={null} lastRecovery={null} />)
    expect(screen.getByText('No thread is waiting for a lock')).toBeTruthy()
  })

  it('renders empty state for a graph without nodes', () => {
    render(<WaitForGraph graph={{ kind: 'wfg', nodes: [], edges: [], cycle: [] }} deadlock={null} lastRecovery={null} />)
    expect(screen.getByText('No thread is waiting for a lock')).toBeTruthy()
  })

  it('renders a deadlocked graph with the header', () => {
    render(<WaitForGraph graph={graph} deadlock={deadlock} lastRecovery={null} />)
    expect(screen.getByRole('alert').textContent).toContain('philosopher-0 → philosopher-1 → philosopher-0')
    expect(screen.getByRole('alert').textContent).toContain('NONE')
  })
})
