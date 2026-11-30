/**
 * Pure derivation: WfgMetric (+ deadlock / recovery state) -> React Flow nodes and edges.
 *
 * Wait-for graph: an edge A -> B (labeled with a resource) means thread A waits for a
 * resource owned by B. With single-instance resources (mutexes), a cycle in this graph
 * is exactly a deadlock: every thread on the cycle waits for the next one, so none can proceed.
 */
import type { Edge, Node } from '@xyflow/react'
import type { WaitEdge, WfgMetric } from '@/contract'
import type { DeadlockInfo, RecoveryInfo } from '@/store/types'

export const NODE_SIZE = 72
const NODE_GAP = 28
const MIN_RADIUS = 110
/** Perpendicular shift so A->B and B->A edges do not overlap. */
const EDGE_OFFSET = 7

export interface ThreadNodeData extends Record<string, unknown> {
  threadId: number
  name: string
  inCycle: boolean
  /** the victim of the most recent recovery, while the recovery animation is active */
  recovered: boolean
}
export interface WaitEdgeData extends Record<string, unknown> {
  resource: string
  inCycle: boolean
}
export type ThreadNode = Node<ThreadNodeData, 'thread'>
export type WaitFlowEdge = Edge<WaitEdgeData, 'wait'>

export interface DerivedGraph {
  nodes: ThreadNode[]
  edges: WaitFlowEdge[]
  /** thread ids on the active cycle */
  cycleIds: Set<number>
  /** thread names along the active cycle, in cycle order */
  cycleNames: string[]
}

interface Pos {
  x: number
  y: number
}

/** Natural order by name ("philosopher-2" < "philosopher-10"), then id. */
function byNameThenId(a: { id: number; name: string }, b: { id: number; name: string }): number {
  return a.name.localeCompare(b.name, undefined, { numeric: true }) || a.id - b.id
}

/** Deterministic circular layout: sorted by name, clockwise from the top. */
export function ringLayout(nodes: { id: number; name: string }[]): Map<number, Pos> {
  const sorted = [...nodes].sort(byNameThenId)
  const n = sorted.length
  const result = new Map<number, Pos>()
  if (n === 1) {
    result.set(sorted[0].id, { x: 0, y: 0 })
    return result
  }
  const radius = Math.max(MIN_RADIUS, ((NODE_SIZE + NODE_GAP) * n) / (2 * Math.PI))
  sorted.forEach((node, i) => {
    const angle = -Math.PI / 2 + (2 * Math.PI * i) / n
    result.set(node.id, { x: Math.round(radius * Math.cos(angle)), y: Math.round(radius * Math.sin(angle)) })
  })
  return result
}

/**
 * The cycle to highlight. The live graph is authoritative; a stored DEADLOCK_DETECTED is used
 * only while it has not been recovered yet (the store keeps `deadlock` after recovery).
 */
export function activeCycle(
  graph: WfgMetric | null,
  deadlock: DeadlockInfo | null,
  lastRecovery: RecoveryInfo | null,
): number[] {
  if (graph && graph.cycle.length > 0) return graph.cycle
  if (deadlock && (!lastRecovery || lastRecovery.seq < deadlock.seq)) return deadlock.cycle
  return []
}

export function deriveGraph(
  graph: WfgMetric | null,
  deadlock: DeadlockInfo | null,
  lastRecovery: RecoveryInfo | null,
  opts: { highlightRecoveryVictim?: boolean } = {},
): DerivedGraph {
  const cycle = activeCycle(graph, deadlock, lastRecovery)
  const cycleIds = new Set(cycle)

  // nodes: declared ones plus any thread that only appears in an edge
  const byId = new Map<number, { id: number; name: string }>()
  for (const nd of graph?.nodes ?? []) byId.set(nd.id, nd)
  const waits: WaitEdge[] = (graph?.edges ?? []).filter((e) => e.from !== e.to)
  for (const e of waits) {
    if (!byId.has(e.from)) byId.set(e.from, { id: e.from, name: e.fromName })
    if (!byId.has(e.to)) byId.set(e.to, { id: e.to, name: e.toName })
  }
  const list = [...byId.values()].sort(byNameThenId)
  const positions = ringLayout(list)
  const victim = opts.highlightRecoveryVictim && lastRecovery ? lastRecovery.victim : null

  const nodes: ThreadNode[] = list.map((nd) => ({
    id: String(nd.id),
    type: 'thread',
    position: positions.get(nd.id) ?? { x: 0, y: 0 },
    width: NODE_SIZE,
    height: NODE_SIZE,
    data: { threadId: nd.id, name: nd.name, inCycle: cycleIds.has(nd.id), recovered: nd.id === victim },
  }))

  const edges: WaitFlowEdge[] = waits.map((e) => {
    const inCycle = cycleIds.has(e.from) && cycleIds.has(e.to)
    return {
      id: `${e.from}->${e.to}:${e.resource}`,
      type: 'wait',
      source: String(e.from),
      target: String(e.to),
      animated: inCycle,
      data: { resource: e.resource, inCycle },
    }
  })

  const cycleNames = cycle.map(
    (id) => byId.get(id)?.name ?? deadlock?.nodes.find((n) => n.id === id)?.name ?? `#${id}`,
  )
  return { nodes, edges, cycleIds, cycleNames }
}

/** Keep the position of nodes already placed (including user drags); new nodes keep their ring slot. */
export function keepPositions(prev: ThreadNode[], next: ThreadNode[]): ThreadNode[] {
  const old = new Map(prev.map((n) => [n.id, n.position]))
  return next.map((n) => {
    const p = old.get(n.id)
    return p ? { ...n, position: p } : n
  })
}

/** Endpoints of a straight edge between two node circles (centers a, b), shifted sideways. */
export function floatingEndpoints(
  a: Pos,
  b: Pos,
  radius = NODE_SIZE / 2,
  offset = EDGE_OFFSET,
): { from: Pos; to: Pos } {
  const dx = b.x - a.x
  const dy = b.y - a.y
  const len = Math.hypot(dx, dy) || 1
  const ux = dx / len
  const uy = dy / len
  // perpendicular, so the reverse edge (direction flipped) lands on the other side
  const px = -uy * offset
  const py = ux * offset
  return {
    from: { x: a.x + ux * radius + px, y: a.y + uy * radius + py },
    to: { x: b.x - ux * radius + px, y: b.y - uy * radius + py },
  }
}
