package playground.core;

import java.util.List;

/** A cycle in the wait-for graph (Bab 7: circular wait). threadIds in cycle order; edges[i] goes threadIds[i] → threadIds[i+1 mod n]. */
public record DeadlockCycle(List<Long> threadIds, List<WaitEdge> edges) {
}
