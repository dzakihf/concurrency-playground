package playground.deadlock;

import playground.core.LockInfo;
import playground.core.WaitEdge;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * The wait-for graph (Bab 7: deadlock detection with single-instance resources).
 *
 * <p>The resource-allocation graph has two kinds of nodes: threads and resources. When every resource
 * has exactly ONE instance (a mutex / lock), we can collapse the resource nodes away:
 * <pre>
 *   T1 --requests--> fork-2 --held by--> T3      becomes      T1 --(fork-2)--> T3
 * </pre>
 * An edge {@code A → B} therefore means "thread A is blocked waiting for a lock that thread B owns",
 * i.e. A cannot continue until B releases it.
 *
 * <p>This class is a pure value: it is built from a list of {@link LockInfo} snapshots (or from hand-made
 * edges in tests) and never touches live threads or locks. Nodes and edges are kept in a deterministic
 * order (by thread id, then target, then resource name) so the output is stable from poll to poll.
 */
public final class WaitForGraph {

    /** A node of the graph: one thread that owns or waits for at least one traced lock. */
    public record Node(long id, String name) {
    }

    private static final Comparator<WaitEdge> EDGE_ORDER = Comparator
            .comparingLong(WaitEdge::from)
            .thenComparingLong(WaitEdge::to)
            .thenComparing(WaitEdge::resource, Comparator.nullsFirst(Comparator.naturalOrder()));

    private final SortedMap<Long, String> nodes;
    private final List<WaitEdge> edges;
    /** Outgoing edges per thread id, each list sorted by EDGE_ORDER. */
    private final Map<Long, List<WaitEdge>> out;

    private WaitForGraph(SortedMap<Long, String> nodes, List<WaitEdge> edges) {
        List<WaitEdge> sorted = new ArrayList<>(edges);
        sorted.sort(EDGE_ORDER);
        this.nodes = Collections.unmodifiableSortedMap(nodes);
        this.edges = List.copyOf(sorted);
        Map<Long, List<WaitEdge>> adj = new LinkedHashMap<>();
        for (WaitEdge e : this.edges) adj.computeIfAbsent(e.from(), k -> new ArrayList<>()).add(e);
        this.out = adj;
    }

    /**
     * Builds the graph from a registry snapshot. For every lock with an owner, every waiter W of that
     * lock gets an edge W → owner labelled with the lock name. A waiter of a lock that is currently free
     * is still a node (it is about to get the lock) but has no edge: it is not waiting for anybody.
     */
    public static WaitForGraph fromLocks(List<LockInfo> locks) {
        SortedMap<Long, String> nodes = new TreeMap<>();
        List<WaitEdge> edges = new ArrayList<>();
        for (LockInfo li : locks) {
            boolean owned = li.ownerId() >= 0;
            if (owned) nodes.putIfAbsent(li.ownerId(), li.ownerName());
            for (LockInfo.ThreadRef w : li.waiters()) {
                nodes.putIfAbsent(w.id(), w.name());
                // A timed waiter (tryLock with a timeout) gives up by itself, so it cannot be deadlocked:
                // it is not a wait-for edge (TRY_LOCK mode would otherwise show false cycles).
                if (owned && !w.timed()) {
                    edges.add(new WaitEdge(w.id(), w.name(), li.ownerId(), li.ownerName(), li.resource()));
                }
            }
        }
        return new WaitForGraph(nodes, edges);
    }

    /** Builds a graph directly from edges (used by tests and examples). Nodes are the edge endpoints. */
    public static WaitForGraph fromEdges(List<WaitEdge> edges) {
        SortedMap<Long, String> nodes = new TreeMap<>();
        for (WaitEdge e : edges) {
            nodes.putIfAbsent(e.from(), e.fromName());
            nodes.putIfAbsent(e.to(), e.toName());
        }
        return new WaitForGraph(nodes, edges);
    }

    /** Thread ids in ascending order. */
    public List<Long> nodeIds() {
        return List.copyOf(nodes.keySet());
    }

    public String nameOf(long threadId) {
        return nodes.get(threadId);
    }

    public List<Node> nodes() {
        List<Node> list = new ArrayList<>(nodes.size());
        nodes.forEach((id, name) -> list.add(new Node(id, name)));
        return list;
    }

    /** All edges in deterministic order. */
    public List<WaitEdge> edges() {
        return edges;
    }

    /** Outgoing edges of a thread (what it is waiting for), in deterministic order. */
    public List<WaitEdge> outgoing(long threadId) {
        List<WaitEdge> l = out.get(threadId);
        return l == null ? List.of() : Collections.unmodifiableList(l);
    }

    public boolean isEmpty() {
        return nodes.isEmpty();
    }

    // ---- JSON-friendly views (the shapes of events.md: WfgNode and WaitEdge) ----

    /** {@code [{id, name}, ...]} */
    public List<Map<String, Object>> nodesAsMaps() {
        List<Map<String, Object>> list = new ArrayList<>(nodes.size());
        nodes.forEach((id, name) -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", name);
            list.add(m);
        });
        return list;
    }

    /** {@code [{from, fromName, to, toName, resource}, ...]} */
    public List<Map<String, Object>> edgesAsMaps() {
        return edgesAsMaps(edges);
    }

    static List<Map<String, Object>> edgesAsMaps(List<WaitEdge> edges) {
        List<Map<String, Object>> list = new ArrayList<>(edges.size());
        for (WaitEdge e : edges) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("from", e.from());
            m.put("fromName", e.fromName());
            m.put("to", e.to());
            m.put("toName", e.toName());
            m.put("resource", e.resource());
            list.add(m);
        }
        return list;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder("WaitForGraph{");
        for (WaitEdge e : edges) {
            sb.append(e.fromName()).append(" -(").append(e.resource()).append(")-> ").append(e.toName()).append("; ");
        }
        return sb.append('}').toString();
    }
}
