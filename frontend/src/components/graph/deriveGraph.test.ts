import { describe, expect, it } from 'vitest'
import type { WfgMetric } from '@/contract'
import type { DeadlockInfo, RecoveryInfo } from '@/store/types'
import { activeCycle, deriveGraph, floatingEndpoints, keepPositions, ringLayout } from './deriveGraph'

const nodes = [0, 1, 2].map((i) => ({ id: 10 + i, name: `philosopher-${i}` }))
const edge = (i: number) => {
  const j = (i + 1) % 3
  return { from: 10 + i, fromName: `philosopher-${i}`, to: 10 + j, toName: `philosopher-${j}`, resource: `fork-${j}` }
}
const ring: WfgMetric = { kind: 'wfg', nodes, edges: [edge(0), edge(1), edge(2)], cycle: [10, 11, 12] }
const noCycle: WfgMetric = { kind: 'wfg', nodes, edges: [edge(0)], cycle: [] }
const deadlock: DeadlockInfo = { seq: 5, t: 1, cycle: [10, 11, 12], edges: ring.edges, nodes, policy: 'KILL_VICTIM' }
const recovery: RecoveryInfo = { seq: 9, t: 2, victim: 11, victimName: 'philosopher-1', policy: 'KILL_VICTIM', resource: 'fork-2' }

describe('deriveGraph', () => {
  it('builds nodes, labeled edges (waiter -> owner)', () => {
    const d = deriveGraph(noCycle, null, null)
    expect(d.nodes.map((n) => n.data.name)).toEqual(['philosopher-0', 'philosopher-1', 'philosopher-2'])
    expect(d.edges).toHaveLength(1)
    expect(d.edges[0]).toMatchObject({ source: '10', target: '11', data: { resource: 'fork-1', inCycle: false } })
  })

  it('returns empty for null graph', () => {
    const d = deriveGraph(null, null, null)
    expect(d.nodes).toEqual([])
    expect(d.edges).toEqual([])
  })

  it('highlights cycle nodes and edges', () => {
    const d = deriveGraph(ring, deadlock, null)
    expect(d.nodes.every((n) => n.data.inCycle)).toBe(true)
    expect(d.edges.every((e) => e.data?.inCycle && e.animated)).toBe(true)
    expect(d.cycleNames).toEqual(['philosopher-0', 'philosopher-1', 'philosopher-2'])
  })

  it('only highlights edges whose endpoints are both on the cycle', () => {
    const g: WfgMetric = {
      ...ring,
      nodes: [...nodes, { id: 99, name: 'extra' }],
      edges: [...ring.edges, { from: 99, fromName: 'extra', to: 10, toName: 'philosopher-0', resource: 'fork-0' }],
    }
    const d = deriveGraph(g, null, null)
    expect(d.edges.find((e) => e.source === '99')?.data?.inCycle).toBe(false)
  })

  it('drops the stored deadlock once recovered and the graph has no cycle', () => {
    expect(activeCycle(noCycle, deadlock, null)).toEqual([10, 11, 12])
    expect(activeCycle(noCycle, deadlock, recovery)).toEqual([])
    expect(activeCycle(ring, deadlock, recovery)).toEqual([10, 11, 12])
  })

  it('marks the recovery victim when requested', () => {
    const d = deriveGraph(noCycle, deadlock, recovery, { highlightRecoveryVictim: true })
    expect(d.nodes.filter((n) => n.data.recovered).map((n) => n.data.threadId)).toEqual([11])
    expect(deriveGraph(noCycle, deadlock, recovery).nodes.some((n) => n.data.recovered)).toBe(false)
  })

  it('adds threads that only appear in edges', () => {
    const g: WfgMetric = { kind: 'wfg', nodes: [], edges: [edge(0)], cycle: [] }
    expect(deriveGraph(g, null, null).nodes.map((n) => n.id).sort()).toEqual(['10', '11'])
  })
})

describe('layout', () => {
  it('places nodes on a ring, naturally sorted by name', () => {
    const many = Array.from({ length: 12 }, (_, i) => ({ id: i, name: `philosopher-${i}` }))
    const pos = ringLayout([...many].reverse())
    const radii = many.map((n) => Math.hypot(pos.get(n.id)!.x, pos.get(n.id)!.y))
    for (const r of radii) expect(r).toBeCloseTo(radii[0], -1)
    // philosopher-0 at the top, philosopher-3 to the right
    expect(pos.get(0)!.y).toBeLessThan(0)
    expect(pos.get(3)!.x).toBeGreaterThan(0)
  })

  it('is deterministic and keeps positions across updates', () => {
    const a = deriveGraph(noCycle, null, null)
    expect(deriveGraph(noCycle, null, null).nodes.map((n) => n.position)).toEqual(a.nodes.map((n) => n.position))
    const moved = a.nodes.map((n, i) => (i === 0 ? { ...n, position: { x: 999, y: 999 } } : n))
    const next = keepPositions(moved, deriveGraph(ring, deadlock, null).nodes)
    expect(next[0].position).toEqual({ x: 999, y: 999 })
    expect(next[1].position).toEqual(a.nodes[1].position)
  })

  it('floating endpoints sit on the node borders', () => {
    const { from, to } = floatingEndpoints({ x: 0, y: 0 }, { x: 100, y: 0 }, 10, 0)
    expect(from).toEqual({ x: 10, y: 0 })
    expect(to.x).toBeCloseTo(90)
  })
})
