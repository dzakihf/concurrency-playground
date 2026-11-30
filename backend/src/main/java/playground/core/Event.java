package playground.core;

import java.util.Map;

/**
 * One recorded action of a run. Serialized to JSON exactly with these field names.
 *
 * @param seq        global monotonic sequence number (one AtomicLong for the whole process)
 * @param t          nanoseconds since the run started (RUN_START has t close to 0)
 * @param runId      run this event belongs to
 * @param threadId   Java thread id ({@code Thread.threadId()}) of the thread the event is about
 * @param threadName name of that thread
 * @param type       event type
 * @param resource   resource name (e.g. "fork-2", "mutex", "empty-slots") or null
 * @param state      new thread state, only for {@link EventType#STATE}; null otherwise
 * @param data       free-form payload, never null (use an empty map); see /contract/events.md
 */
public record Event(
        long seq,
        long t,
        String runId,
        long threadId,
        String threadName,
        EventType type,
        String resource,
        ThreadState state,
        Map<String, Object> data) {

    public Event {
        if (data == null) data = Map.of();
    }
}
