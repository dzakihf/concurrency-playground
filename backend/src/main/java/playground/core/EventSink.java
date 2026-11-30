package playground.core;

import java.util.Map;

/**
 * Write side of the event bus for ONE run. Obtained from {@link EventBus#openRun(String)}.
 *
 * <p>Thread-safety: every method may be called concurrently from any number of threads.
 * Implementations must be cheap and must not take a lock shared by all threads on the hot path
 * (the probe effect: heavy instrumentation changes timing and can hide the very races we show).
 *
 * <p>The {@code seq} number is assigned at the moment of the call from the global AtomicLong,
 * and {@code t} is {@code System.nanoTime() - runStartNanos}.
 */
public interface EventSink {

    /** Run this sink belongs to. */
    String runId();

    /** Nanoseconds elapsed since the run was opened. */
    long nanosSinceStart();

    /**
     * Records an event about the CURRENT thread ({@code Thread.currentThread()} id and name).
     *
     * @param type     event type
     * @param resource resource name or null
     * @param state    only for STATE events, otherwise null
     * @param data     payload, may be null (treated as empty). The map must not be mutated afterwards.
     * @return the seq number assigned
     */
    long emit(EventType type, String resource, ThreadState state, Map<String, Object> data);

    /**
     * Records an event about ANOTHER thread (used e.g. by the deadlock detector or RunManager
     * when describing a thread that is not the caller).
     */
    long emitAs(long threadId, String threadName, EventType type, String resource,
                ThreadState state, Map<String, Object> data);

    /** Shorthand: {@code emit(type, resource, null, data)}. */
    default long emit(EventType type, String resource, Map<String, Object> data) {
        return emit(type, resource, null, data);
    }

    /** Shorthand for a STATE event about the current thread. */
    default long state(ThreadState state) {
        return emit(EventType.STATE, null, state, null);
    }

    /** Shorthand for a METRIC event; {@code data} must contain a "kind" key (see events.md). */
    default long metric(Map<String, Object> data) {
        return emit(EventType.METRIC, null, null, data);
    }

    /** Shorthand for a LOG event: data = {message, level}. level is "info" | "warn" | "error". */
    default long log(String level, String message) {
        return emit(EventType.LOG, null, null, Map.of("level", level, "message", message));
    }

    /** Number of events recorded so far in this run. */
    long eventCount();
}
