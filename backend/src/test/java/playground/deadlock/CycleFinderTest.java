package playground.deadlock;

import org.junit.jupiter.api.Test;
import playground.core.DeadlockCycle;
import playground.core.LockInfo;
import playground.core.LockInfo.ThreadRef;
import playground.core.WaitEdge;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** Wait-for graph and cycle search on hand-built graphs. */
class CycleFinderTest {

    private static WaitEdge e(long from, long to, String resource) {
        return new WaitEdge(from, "t" + from, to, "t" + to, resource);
    }

    private static List<DeadlockCycle> cycles(WaitEdge... edges) {
        return CycleFinder.findCycles(WaitForGraph.fromEdges(List.of(edges)));
    }

    private static List<String> resources(DeadlockCycle c) {
        return c.edges().stream().map(WaitEdge::resource).toList();
    }

    @Test
    void emptyGraphHasNoCycle() {
        assertTrue(cycles().isEmpty());
    }

    @Test
    void chainWithoutCycle() {
        // 1 -> 2 -> 3 -> 4, and 5 -> 3: everybody waits, but thread 4 is running, so no deadlock.
        assertTrue(cycles(e(1, 2, "a"), e(2, 3, "b"), e(3, 4, "c"), e(5, 3, "c")).isEmpty());
    }

    @Test
    void starWithoutCycle() {
        // Many threads waiting for the same mutex owner (race-counter MUTEX).
        List<WaitEdge> edges = new ArrayList<>();
        for (long i = 2; i <= 64; i++) edges.add(e(i, 1, "mutex"));
        assertTrue(CycleFinder.findCycles(WaitForGraph.fromEdges(edges)).isEmpty());
    }

    @Test
    void oneCycleOfTwo() {
        List<DeadlockCycle> cs = cycles(e(7, 3, "fork-1"), e(3, 7, "fork-0"));
        assertEquals(1, cs.size());
        DeadlockCycle c = cs.get(0);
        // Rotated to start at the smallest id; edges[i] goes threadIds[i] -> threadIds[i+1].
        assertEquals(List.of(3L, 7L), c.threadIds());
        assertEquals(List.of("fork-0", "fork-1"), resources(c));
        assertEquals(3L, c.edges().get(0).from());
        assertEquals(7L, c.edges().get(0).to());
        assertEquals(3L, c.edges().get(1).to());
    }

    @Test
    void diningRingOfFiveWithATail() {
        List<WaitEdge> edges = new ArrayList<>();
        for (long i = 0; i < 5; i++) edges.add(e(10 + i, 10 + (i + 1) % 5, "fork-" + ((i + 1) % 5)));
        edges.add(e(20, 12, "x")); // waits for a deadlocked thread, but is not on the cycle
        List<DeadlockCycle> cs = CycleFinder.findCycles(WaitForGraph.fromEdges(edges));
        assertEquals(1, cs.size());
        assertEquals(List.of(10L, 11L, 12L, 13L, 14L), cs.get(0).threadIds());
        assertEquals(List.of("fork-1", "fork-2", "fork-3", "fork-4", "fork-0"), resources(cs.get(0)));
        assertEquals(Set.of(10L, 11L, 12L, 13L, 14L, 20L),
                CycleFinder.blockedForever(WaitForGraph.fromEdges(edges), cs.get(0).threadIds()));
    }

    @Test
    void twoDisjointCycles() {
        List<DeadlockCycle> cs = cycles(
                e(5, 6, "c"), e(6, 5, "d"),
                e(1, 2, "a"), e(2, 1, "b"),
                e(9, 1, "a"));
        assertEquals(2, cs.size());
        assertEquals(List.of(1L, 2L), cs.get(0).threadIds());
        assertEquals(List.of(5L, 6L), cs.get(1).threadIds());
    }

    @Test
    void twoCyclesSharingANode() {
        // 1 <-> 2 and 1 -> 3 -> 1 (possible only in a hand-built graph: thread 1 waits for two locks)
        List<DeadlockCycle> cs = cycles(e(1, 2, "a"), e(2, 1, "b"), e(1, 3, "c"), e(3, 1, "d"));
        assertEquals(2, cs.size());
        assertEquals(List.of(1L, 2L), cs.get(0).threadIds());
        assertEquals(List.of(1L, 3L), cs.get(1).threadIds());
    }

    @Test
    void overlappingCyclesAreAllElementaryCycles() {
        // 1 -> 2 -> 3 -> 1 and 2 -> 4 -> 3: cycles {1,2,3} and {1,2,4,3}
        List<DeadlockCycle> cs = cycles(e(1, 2, "a"), e(2, 3, "b"), e(3, 1, "c"), e(2, 4, "d"), e(4, 3, "e"));
        assertEquals(2, cs.size());
        assertEquals(List.of(1L, 2L, 3L), cs.get(0).threadIds());
        assertEquals(List.of(1L, 2L, 4L, 3L), cs.get(1).threadIds());
    }

    @Test
    void selfWait() {
        List<DeadlockCycle> cs = cycles(e(4, 4, "m"), e(5, 4, "n"));
        assertEquals(1, cs.size());
        assertEquals(List.of(4L), cs.get(0).threadIds());
        assertEquals(List.of("m"), resources(cs.get(0)));
    }

    @Test
    void parallelEdgesCountOnce() {
        List<DeadlockCycle> cs = cycles(e(1, 2, "z"), e(1, 2, "a"), e(2, 1, "b"));
        assertEquals(1, cs.size());
        assertEquals(List.of("a", "b"), resources(cs.get(0)));
    }

    @Test
    void outputIsDeterministicRegardlessOfInputOrder() {
        List<WaitEdge> edges = new ArrayList<>(List.of(
                e(1, 2, "a"), e(2, 3, "b"), e(3, 1, "c"), e(2, 4, "d"), e(4, 3, "e"), e(8, 9, "f"), e(9, 8, "g")));
        List<DeadlockCycle> expected = CycleFinder.findCycles(WaitForGraph.fromEdges(edges));
        java.util.Collections.reverse(edges);
        assertEquals(expected, CycleFinder.findCycles(WaitForGraph.fromEdges(edges)));
    }

    @Test
    void completeGraphIsBounded() {
        // K12 has millions of elementary cycles; the search must stop at its limits.
        List<WaitEdge> edges = new ArrayList<>();
        for (long i = 0; i < 12; i++) for (long j = 0; j < 12; j++) if (i != j) edges.add(e(i, j, "r" + j));
        long t0 = System.nanoTime();
        List<DeadlockCycle> cs = CycleFinder.findCycles(WaitForGraph.fromEdges(edges));
        assertFalse(cs.isEmpty());
        assertTrue(cs.size() <= CycleFinder.MAX_CYCLES);
        assertTrue(System.nanoTime() - t0 < 2_000_000_000L);
    }

    @Test
    void graphFromLockSnapshot() {
        List<LockInfo> snap = List.of(
                new LockInfo("fork-0", 1, "p0", 1, List.of(new ThreadRef(2, "p1"))),
                new LockInfo("fork-1", 2, "p1", 1, List.of(new ThreadRef(1, "p0"))),
                new LockInfo("free", -1, null, 0, List.of(new ThreadRef(3, "p2"))),
                new LockInfo("idle", -1, null, 0, List.of()));
        WaitForGraph g = WaitForGraph.fromLocks(snap);
        assertEquals(List.of(1L, 2L, 3L), g.nodeIds());
        assertEquals(List.of(new WaitEdge(1, "p0", 2, "p1", "fork-1"), new WaitEdge(2, "p1", 1, "p0", "fork-0")), g.edges());
        assertEquals(List.of(Map.of("id", 1L, "name", "p0"), Map.of("id", 2L, "name", "p1"), Map.of("id", 3L, "name", "p2")),
                g.nodesAsMaps());
        assertEquals(Map.of("from", 1L, "fromName", "p0", "to", 2L, "toName", "p1", "resource", "fork-1"),
                g.edgesAsMaps().get(0));
        List<DeadlockCycle> cs = CycleFinder.findCycles(g);
        assertEquals(1, cs.size());
        assertEquals(List.of(1L, 2L), cs.get(0).threadIds());
    }

    @Test
    void timedWaitersAreNotWaitForEdges() {
        // t1 owns a and waits for b; t2 owns b and waits for a, but only in tryLock(ms): it gives up by itself
        List<LockInfo> snap = List.of(
                new LockInfo("a", 1, "t1", 1, List.of(new ThreadRef(2, "t2", true))),
                new LockInfo("b", 2, "t2", 1, List.of(new ThreadRef(1, "t1"))));
        WaitForGraph g = WaitForGraph.fromLocks(snap);
        assertEquals(List.of(new WaitEdge(1, "t1", 2, "t2", "b")), g.edges());
        assertTrue(CycleFinder.findCycles(g).isEmpty());
    }
}
