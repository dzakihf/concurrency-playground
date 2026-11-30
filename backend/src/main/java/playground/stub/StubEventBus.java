package playground.stub;

import playground.core.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Simple, synchronized, non-performant EventBus for tests before the real one (A1) exists.
 * Delivers synchronously inside emit(), one event per batch.
 */
public class StubEventBus implements EventBus {
    private static final AtomicLong SEQ = new AtomicLong();
    private final Map<String, Run> runs = new HashMap<>();

    private final class Run implements EventSink {
        final String runId;
        final long start = System.nanoTime();
        final List<Event> log = new ArrayList<>();
        final List<RunListener> listeners = new ArrayList<>();
        boolean closed;

        Run(String runId) {
            this.runId = runId;
        }

        @Override public String runId() { return runId; }
        @Override public long nanosSinceStart() { return System.nanoTime() - start; }

        @Override
        public long emit(EventType type, String resource, ThreadState state, Map<String, Object> data) {
            Thread t = Thread.currentThread();
            return emitAs(t.threadId(), t.getName(), type, resource, state, data);
        }

        @Override
        public long emitAs(long threadId, String threadName, EventType type, String resource, ThreadState state, Map<String, Object> data) {
            synchronized (StubEventBus.this) {
                long seq = SEQ.incrementAndGet();
                Event e = new Event(seq, nanosSinceStart(), runId, threadId, threadName, type, resource, state, data);
                log.add(e);
                for (RunListener l : List.copyOf(listeners)) l.onBatch(List.of(e));
                return seq;
            }
        }

        @Override public synchronized long eventCount() { synchronized (StubEventBus.this) { return log.size(); } }
    }

    @Override
    public synchronized EventSink openRun(String runId) {
        if (runs.containsKey(runId)) throw new IllegalStateException("run already open: " + runId);
        Run r = new Run(runId);
        runs.put(runId, r);
        return r;
    }

    @Override
    public synchronized Optional<EventSink> sink(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    @Override
    public synchronized Subscription subscribe(String runId, RunListener listener) {
        Run r = runs.get(runId);
        if (r == null) throw new NoSuchElementException(runId);
        if (!r.log.isEmpty()) listener.onBatch(List.copyOf(r.log));
        if (r.closed) {
            listener.onEnd();
            return () -> { };
        }
        r.listeners.add(listener);
        return () -> { synchronized (StubEventBus.this) { r.listeners.remove(listener); } };
    }

    @Override
    public synchronized List<Event> history(String runId) {
        Run r = runs.get(runId);
        return r == null ? List.of() : List.copyOf(r.log);
    }

    @Override
    public synchronized void closeRun(String runId) {
        Run r = runs.get(runId);
        if (r == null || r.closed) return;
        r.closed = true;
        for (RunListener l : List.copyOf(r.listeners)) l.onEnd();
        r.listeners.clear();
    }

    @Override
    public synchronized void dropRun(String runId) {
        runs.remove(runId);
    }

    @Override
    public void shutdown() {
    }
}
