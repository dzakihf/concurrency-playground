package playground.events;

import playground.core.Event;
import playground.core.EventBudget;
import playground.core.EventSink;
import playground.core.EventType;
import playground.core.ThreadState;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.LongAdder;

/**
 * Recording state of ONE run. It is the run's {@link EventSink} (write side, called by any thread)
 * and holds the run's full log (read side, filled by the flusher).
 *
 * <p>Data flow:
 * <pre>
 *   many threads ──emit──▶ inbox (lock-free queue) ──flusher──▶ pending (sort) ──watermark──▶ log ──▶ subscribers
 * </pre>
 */
final class RunRecorder implements EventSink {

    private final String runId;
    private final long startNanos = System.nanoTime();

    /**
     * Lock-free multi-producer queue (CAS on the tail). Emitting threads never block each other and never
     * wait for the flusher: this keeps the <i>probe effect</i> small, i.e. recording an event barely
     * changes the timing of the program we are observing.
     */
    private final ConcurrentLinkedQueue<Event> inbox = new ConcurrentLinkedQueue<>();

    /** Striped counter: cheaper than an AtomicLong under contention. */
    private final LongAdder count = new LongAdder();

    /** Drained but not yet deliverable (seq above the watermark). Touched only under the bus' flushLock. */
    private final ArrayList<Event> pending = new ArrayList<>();

    /**
     * The full, seq-sorted log. Appended only by a flusher (under the bus' flushLock), read by
     * subscribers / history(); both sides synchronize on {@code logLock} for memory visibility.
     */
    private final ArrayList<Event> log = new ArrayList<>();
    private final Object logLock = new Object();
    private boolean closed; // guarded by logLock

    /** Live subscriptions. Copy-on-write: iterated every tick, modified rarely. */
    final CopyOnWriteArrayList<Subscriber> subscribers = new CopyOnWriteArrayList<>();

    RunRecorder(String runId) {
        this.runId = runId;
    }

    // ------------------------------------------------------------------ write side (hot path)

    @Override
    public String runId() {
        return runId;
    }

    @Override
    public long nanosSinceStart() {
        return System.nanoTime() - startNanos;
    }

    @Override
    public long emit(EventType type, String resource, ThreadState state, Map<String, Object> data) {
        Thread me = Thread.currentThread();
        return emitAs(me.threadId(), me.getName(), type, resource, state, data);
    }

    @Override
    public long emitAs(long threadId, String threadName, EventType type, String resource,
                       ThreadState state, Map<String, Object> data) {
        // Memory guard: past MAX_EVENTS only the events that keep the run understandable are kept
        // (run/thread lifecycle, metrics, deadlock reports, logs). Checking a volatile flag is cheap.
        if (capped && isHighVolume(type, state)) return -1;
        SeqClock.Slot slot = SeqClock.mySlot();
        // 1. Announce "I am about to take a seq >= low" so the flusher will not overtake us (see SeqClock).
        slot.low = SeqClock.SEQ.get() + 1;
        try {
            // 2. Take the global seq at the moment of the call (one CAS, no lock).
            long seq = SeqClock.SEQ.incrementAndGet();
            long t = System.nanoTime() - startNanos;
            // 3. Hand the event over with a lock-free enqueue.
            inbox.offer(new Event(seq, t, runId, threadId, threadName, type, resource, state, data));
            count.increment();
            if ((seq & 1023) == 0 && !capped && count.sum() >= MAX_EVENTS) {
                capped = true;
                inbox.offer(new Event(SeqClock.SEQ.incrementAndGet(), System.nanoTime() - startNanos, runId,
                        threadId, threadName, EventType.LOG, null, null, Map.of("level", "warn", "message",
                        "event cap of " + MAX_EVENTS + " reached: lock/state/shared-variable events are no longer recorded for this run")));
                count.increment();
            }
            return seq;
        } finally {
            // 4. Done: the event is visible in the inbox, the flusher may now pass our seq.
            slot.low = SeqClock.IDLE;
        }
    }

    /** Upper bound of recorded events per run, scaled to the heap (see {@link EventBudget}). */
    static final long MAX_EVENTS = EventBudget.perRun();
    private volatile boolean capped;

    private static boolean isHighVolume(EventType type, ThreadState state) {
        return switch (type) {
            case RUN_START, RUN_END, THREAD_START, THREAD_END, METRIC, DEADLOCK_DETECTED, DEADLOCK_RECOVERED, LOG -> false;
            case STATE -> state != ThreadState.TERMINATED;
            default -> true;
        };
    }

    @Override
    public long eventCount() {
        return count.sum();
    }

    // ------------------------------------------------------------------ flusher side

    /**
     * Moves every enqueued event with {@code seq <= watermark} into the log, in seq order.
     * Caller must hold the bus' flushLock (so two flushes never interleave).
     *
     * @return true if the log grew
     */
    boolean flush(long watermark) {
        for (Event e; (e = inbox.poll()) != null; ) pending.add(e);
        if (pending.isEmpty()) return false;
        pending.sort(Comparator.comparingLong(Event::seq));
        int ready = 0;
        while (ready < pending.size() && pending.get(ready).seq() <= watermark) ready++;
        if (ready == 0) return false;
        List<Event> batch = pending.subList(0, ready);
        synchronized (logLock) {
            log.addAll(batch);
        }
        batch.clear(); // removes them from pending
        return true;
    }

    /** Marks the run closed (after its final flush); subscribers that have caught up then get onEnd(). */
    void markClosed() {
        synchronized (logLock) {
            closed = true;
        }
    }

    boolean isClosed() {
        synchronized (logLock) {
            return closed;
        }
    }

    // ------------------------------------------------------------------ read side

    List<Event> snapshot() {
        synchronized (logLock) {
            return List.copyOf(log);
        }
    }

    /**
     * Copies up to {@code max} log entries starting at {@code from}. Returns an empty list when
     * {@code from} is at the end of the log; {@code closedOut[0]} then tells whether the run is closed
     * (read atomically with the size check, so "caught up AND closed" is a consistent observation).
     */
    List<Event> readFrom(int from, int max, boolean[] closedOut) {
        synchronized (logLock) {
            int size = log.size();
            closedOut[0] = closed;
            if (from >= size) return List.of();
            // Copy, because the ArrayList keeps growing after we release the lock.
            return List.copyOf(log.subList(from, Math.min(size, from + max)));
        }
    }
}
