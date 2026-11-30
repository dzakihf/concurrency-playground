package playground.deadlock;

import playground.core.DeadlockCycle;
import playground.core.WaitEdge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Finds cycles in a {@link WaitForGraph} with depth-first search.
 *
 * <p><b>Why a cycle means deadlock (Bab 7).</b> With single-instance resources, a cycle
 * {@code T1 → T2 → ... → Tn → T1} in the wait-for graph means every thread on it waits for a lock held by
 * the next one. None of them can run to release its lock, so none of them will ever proceed: the four
 * Coffman conditions (mutual exclusion, hold and wait, no preemption, circular wait) all hold. Conversely,
 * if there is no cycle, some blocked thread waits for a thread that is not blocked, so the system can still
 * make progress. With multi-instance resources (e.g. a semaphore with several permits) a cycle would only
 * be a necessary condition, which is why only {@code TracedLock}s are put into the graph.
 *
 * <p><b>Algorithm.</b> All distinct elementary cycles are enumerated: for every start node {@code s}
 * (ascending thread id) a DFS follows outgoing edges, visiting only nodes with an id greater than {@code s}
 * that are not already on the current path; reaching {@code s} again closes a cycle. Because each cycle is
 * found only from its smallest node, every cycle is reported exactly once, already rotated so that it
 * starts at its smallest thread id. A self-loop {@code A → A} is a cycle of length one.
 *
 * <p>Parallel edges (A waits for two locks of B, which can only happen in a hand-built or inconsistent
 * graph) are treated as one edge: the one with the smallest resource name is used.
 *
 * <p>In the real detector every blocked thread waits for exactly one lock, so each thread has at most one
 * outgoing edge and the search is linear. For arbitrary hand-built graphs the number of cycles can grow
 * exponentially, so the search stops after {@link #MAX_CYCLES} cycles or {@link #MAX_STEPS} edge visits.
 */
public final class CycleFinder {

    public static final int MAX_CYCLES = 256;
    public static final int MAX_STEPS = 200_000;

    private CycleFinder() {
    }

    /** All elementary cycles, deterministic order (by smallest member, then DFS order). */
    public static List<DeadlockCycle> findCycles(WaitForGraph g) {
        Search s = new Search(g);
        for (long start : g.nodeIds()) {
            if (s.stopped()) break;
            s.path.addLast(start);
            s.onPath.add(start);
            s.dfs(start, start);
            s.path.removeLast();
            s.onPath.remove(start);
        }
        return s.cycles;
    }

    /** True if the graph contains at least one cycle. */
    public static boolean hasCycle(WaitForGraph g) {
        return !findCycles(g).isEmpty();
    }

    /**
     * Every thread that is stuck because of the given cycle members: the members themselves plus every
     * thread that (transitively) waits for one of them. This is the set the JVM reports as "deadlocked".
     */
    public static Set<Long> blockedForever(WaitForGraph g, Collection<Long> cycleMembers) {
        Set<Long> stuck = new LinkedHashSet<>(cycleMembers);
        Deque<Long> todo = new ArrayDeque<>(cycleMembers);
        while (!todo.isEmpty()) {
            long target = todo.poll();
            for (WaitEdge e : g.edges()) {
                if (e.to() == target && stuck.add(e.from())) todo.add(e.from());
            }
        }
        return stuck;
    }

    private static final class Search {
        final WaitForGraph g;
        final List<DeadlockCycle> cycles = new ArrayList<>();
        final Deque<Long> path = new ArrayDeque<>();
        final Deque<WaitEdge> edgePath = new ArrayDeque<>();
        final Set<Long> onPath = new HashSet<>();
        int steps;

        Search(WaitForGraph g) {
            this.g = g;
        }

        boolean stopped() {
            return cycles.size() >= MAX_CYCLES || steps >= MAX_STEPS;
        }

        void dfs(long start, long current) {
            Set<Long> seenTargets = new HashSet<>();
            for (WaitEdge e : g.outgoing(current)) {
                if (stopped()) return;
                steps++;
                if (!seenTargets.add(e.to())) continue; // parallel edge: keep the first (smallest resource)
                long next = e.to();
                if (next == start) {
                    // Back at the start: path + this edge is a cycle.
                    List<WaitEdge> es = new ArrayList<>(edgePath);
                    es.add(e);
                    cycles.add(new DeadlockCycle(List.copyOf(path), List.copyOf(es)));
                } else if (next > start && !onPath.contains(next)) {
                    path.addLast(next);
                    onPath.add(next);
                    edgePath.addLast(e);
                    dfs(start, next);
                    edgePath.removeLast();
                    onPath.remove(next);
                    path.removeLast();
                }
            }
        }
    }
}
