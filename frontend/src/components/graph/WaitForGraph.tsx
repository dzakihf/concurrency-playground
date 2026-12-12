import { useEffect, useMemo, useRef, useState } from 'react'
import {
  Background,
  BaseEdge,
  Controls,
  Handle,
  MarkerType,
  Panel,
  Position,
  ReactFlow,
  ReactFlowProvider,
  useNodesState,
  useInternalNode,
  useReactFlow,
  type EdgeProps,
  type NodeProps,
} from '@xyflow/react'
import '@xyflow/react/dist/style.css'
import { Maximize2 } from 'lucide-react'
import type { WaitForGraphProps } from '@/components/contracts'
import { cn } from '@/lib/utils'
import {
  NODE_SIZE,
  deriveGraph,
  floatingEndpoints,
  keepPositions,
  type ThreadNode,
  type WaitFlowEdge,
} from './deriveGraph'

const RECOVERY_DISPLAY_MS = 5000
const RED = '#ef4444'
const GRAY = '#94a3b8'

function ThreadNodeView({ data }: NodeProps<ThreadNode>) {
  return (
    <div
      title={`thread ${data.threadId}`}
      style={{ width: NODE_SIZE, height: NODE_SIZE }}
      className={cn(
        'flex items-center justify-center rounded-full border-2 bg-card px-1 text-center text-[11px] font-medium leading-tight break-all shadow-sm transition-colors duration-700',
        data.inCycle ? 'border-red-500 bg-red-500/15 text-red-600 dark:text-red-400' : 'border-border text-foreground',
        data.recovered &&
          'animate-pulse border-emerald-500 bg-emerald-500/20 text-emerald-600 ring-4 ring-emerald-400/50 dark:text-emerald-400',
      )}
    >
      {/* React Flow refuses edges to nodes without handles; WaitEdgeView draws its own path, so these stay hidden. */}
      <Handle type="target" position={Position.Top} isConnectable={false} className="!opacity-0 !pointer-events-none" />
      {data.name}
      <Handle type="source" position={Position.Bottom} isConnectable={false} className="!opacity-0 !pointer-events-none" />
    </div>
  )
}

/** Straight edge between node borders (not centers), so arrowheads stay visible. */
function WaitEdgeView({ id, source, target, data, markerEnd }: EdgeProps<WaitFlowEdge>) {
  const s = useInternalNode(source)
  const t = useInternalNode(target)
  if (!s || !t) return null
  const center = (n: typeof s) => ({
    x: n.internals.positionAbsolute.x + (n.measured.width ?? NODE_SIZE) / 2,
    y: n.internals.positionAbsolute.y + (n.measured.height ?? NODE_SIZE) / 2,
  })
  const { from, to } = floatingEndpoints(center(s), center(t))
  const inCycle = data?.inCycle ?? false
  return (
    <BaseEdge
      id={id}
      path={`M ${from.x},${from.y} L ${to.x},${to.y}`}
      markerEnd={markerEnd}
      style={{ stroke: inCycle ? RED : GRAY, strokeWidth: inCycle ? 2.5 : 1.5, transition: 'stroke 0.7s' }}
      label={data?.resource}
      labelX={(from.x + to.x) / 2}
      labelY={(from.y + to.y) / 2}
      labelStyle={{ fontSize: 11, fill: inCycle ? RED : 'currentColor' }}
      labelBgStyle={{ fill: 'var(--card)', fillOpacity: 0.9 }}
      labelBgPadding={[4, 2]}
      labelBgBorderRadius={4}
    />
  )
}

const nodeTypes = { thread: ThreadNodeView }
const edgeTypes = { wait: WaitEdgeView }

function FitButton() {
  const { fitView } = useReactFlow()
  return (
    <Panel position="top-right">
      <button
        type="button"
        onClick={() => void fitView({ padding: 0.3, duration: 300 })}
        className="inline-flex items-center gap-1 rounded-md border bg-card px-2 py-1 text-xs text-foreground shadow-sm hover:bg-accent"
      >
        <Maximize2 className="size-3" /> Fit view
      </button>
    </Panel>
  )
}

function GraphCanvas({ graph, deadlock, lastRecovery, className }: WaitForGraphProps) {
  // Animate only recoveries that arrive while mounted (not one already in the store).
  const seenRecoverySeq = useRef(lastRecovery?.seq ?? null)
  const [recoveryShown, setRecoveryShown] = useState(false)
  const recoverySeq = lastRecovery?.seq ?? null
  useEffect(() => {
    if (recoverySeq === null || recoverySeq === seenRecoverySeq.current) return
    seenRecoverySeq.current = recoverySeq
    setRecoveryShown(true)
    const timer = setTimeout(() => setRecoveryShown(false), RECOVERY_DISPLAY_MS)
    return () => clearTimeout(timer)
  }, [recoverySeq])

  const derived = useMemo(
    () => deriveGraph(graph, deadlock, lastRecovery, { highlightRecoveryVictim: recoveryShown }),
    [graph, deadlock, lastRecovery, recoveryShown],
  )

  // Controlled nodes so user drags and earlier placements survive the ~200 ms graph updates.
  const [nodes, setNodes, onNodesChange] = useNodesState<ThreadNode>(derived.nodes)
  useEffect(() => setNodes((prev) => keepPositions(prev, derived.nodes)), [derived.nodes])

  const edges = useMemo(
    () =>
      derived.edges.map((e) => ({
        ...e,
        markerEnd: { type: MarkerType.ArrowClosed, color: e.data?.inCycle ? RED : GRAY },
        style: e.data?.inCycle ? { strokeDasharray: '6 4' } : undefined,
      })),
    [derived.edges],
  )

  const deadlockActive = derived.cycleNames.length > 0
  return (
    <div className={cn('flex h-full min-h-64 w-full flex-col', className)}>
      {deadlockActive && (
        <div role="alert" className="border-b border-red-500/40 bg-red-500/10 px-3 py-1.5 text-sm text-red-600 dark:text-red-400">
          <strong>Deadlock detected:</strong> {[...derived.cycleNames, derived.cycleNames[0]].join(' → ')}
          {deadlock ? ` (${deadlock.policy})` : ''}
        </div>
      )}
      {recoveryShown && lastRecovery && (
        <div role="status" className="border-b border-emerald-500/40 bg-emerald-500/10 px-3 py-1.5 text-sm text-emerald-600 dark:text-emerald-400">
          <strong>Recovered:</strong> victim {lastRecovery.victimName} ({lastRecovery.policy}
          {lastRecovery.resource ? `, ${lastRecovery.resource}` : ''})
        </div>
      )}
      <div className="relative min-h-0 flex-1">
        <ReactFlow
          nodes={nodes}
          edges={edges}
          nodeTypes={nodeTypes}
          edgeTypes={edgeTypes}
          onNodesChange={onNodesChange}
          nodesConnectable={false}
          elementsSelectable={false}
          fitView
          fitViewOptions={{ padding: 0.3 }}
          minZoom={0.2}
          proOptions={{ hideAttribution: true }}
        >
          <Background />
          <Controls showInteractive={false} />
          <FitButton />
        </ReactFlow>
      </div>
    </div>
  )
}

export function WaitForGraph(props: WaitForGraphProps) {
  const empty = !props.graph || (props.graph.nodes.length === 0 && props.graph.edges.length === 0)
  if (empty) {
    return (
      <div
        className={cn(
          'flex h-full min-h-64 w-full items-center justify-center rounded border border-dashed p-4 text-sm text-muted-foreground',
          props.className,
        )}
      >
        No thread is waiting for a lock
      </div>
    )
  }
  return (
    <ReactFlowProvider>
      <GraphCanvas {...props} />
    </ReactFlowProvider>
  )
}
