package playground.core;

import java.util.List;
import java.util.Optional;

/**
 * Process-wide event bus. One instance per server.
 *
 * <p>Recording model (implemented by A1):
 * <ul>
 *   <li>{@link #openRun} creates the per-run {@link EventSink}; its clock (t = 0) starts now.</li>
 *   <li>Emitting is lock-free (per-thread buffers or a ConcurrentLinkedQueue) to keep the probe effect small.</li>
 *   <li>A flusher thread delivers new events to subscribers every ~50 ms, as batches sorted by seq.</li>
 *   <li>The full log of every run is kept in memory so late subscribers get a replay.</li>
 * </ul>
 *
 * <p>Ordering guarantee: within a subscription, events are delivered exactly once and in seq order
 * (the flusher must not deliver seq N+1 before seq N if N was already assigned; a watermark or a short
 * grace period is acceptable). Consumers should still be tolerant and sort by seq.
 */
public interface EventBus {

    /** Starts recording a new run. Throws IllegalStateException if the runId is already open. */
    EventSink openRun(String runId);

    /** The sink of an open or finished run. */
    Optional<EventSink> sink(String runId);

    /**
     * Subscribes to a run. The listener first receives every event recorded so far (replay), then live
     * batches, with no gaps and no duplicates. If the run already ended, the listener receives the full
     * replay followed by {@link RunListener#onEnd()}.
     *
     * @throws java.util.NoSuchElementException if the run is unknown
     */
    Subscription subscribe(String runId, RunListener listener);

    /** Snapshot of all events of a run recorded and flushed so far, sorted by seq. Empty list if unknown. */
    List<Event> history(String runId);

    /**
     * Marks the run finished: flushes everything immediately. The caller must have emitted RUN_END before.
     * After this, subscribers receive {@link RunListener#onEnd()}. Events emitted after close are still recorded and delivered.
     */
    void closeRun(String runId);

    /**
     * Forgets a finished run and frees its event log (the RunManager calls this when it evicts old runs,
     * so memory stays bounded). Later subscribe() calls for this id fail as for an unknown run.
     */
    default void dropRun(String runId) {
    }

    /** Stops the flusher thread. Used on server shutdown and in tests. */
    void shutdown();
}
