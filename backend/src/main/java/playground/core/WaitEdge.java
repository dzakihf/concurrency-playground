package playground.core;

/** Wait-for graph edge: thread {@code from} waits for {@code resource}, which is owned by thread {@code to}. */
public record WaitEdge(long from, String fromName, long to, String toName, String resource) {
}
