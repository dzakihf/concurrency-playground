package playground.run;

import playground.core.*;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The real {@link ScenarioContext}: owns the worker threads of one run, the stop flag, the live
 * speed scale and the per-thread bookkeeping (completed actions, recovery signals).
 */
public class DefaultScenarioContext implements ScenarioContext {

    /** Longest single nap inside sleep(): bounds how long a speed change takes to be noticed. */
    private static final long CHUNK_NANOS = 50_000_000L;

    private final String runId;
    private final ScenarioInfo info;
    private final Map<String, Object> params;
    private final EventSink sink;
    private final SyncFactory sync;

    private final List<Thread> workers = new CopyOnWriteArrayList<>();
    private final Map<Long, AtomicLong> actions = new ConcurrentHashMap<>();
    private final Map<Long, RecoveryResult> recovery = new ConcurrentHashMap<>();

    // Monitor used by awaitStop(): waiters sleep on it and requestStop() wakes them up.
    private final Object stopMonitor = new Object();
    // volatile = visibility guarantee: a worker polling isStopping() sees the write of the stopper
    // thread without any lock (the Java memory model gives no such promise for plain fields).
    private volatile boolean stopping;
    private volatile double delayScale = 1.0;

    public DefaultScenarioContext(String runId, ScenarioInfo info, Map<String, ?> rawParams,
                                  EventSink sink, SyncFactory sync) {
        this.runId = runId;
        this.info = info;
        this.params = Collections.unmodifiableMap(Params.normalize(info, rawParams));
        this.sink = sink;
        this.sync = sync;
    }

    @Override public String runId() { return runId; }
    @Override public String scenarioId() { return info.id(); }
    @Override public Map<String, Object> params() { return params; }
    @Override public int intParam(String name) { return (Integer) required(name); }
    @Override public String enumParam(String name) { return (String) required(name); }
    @Override public boolean boolParam(String name) { return (Boolean) required(name); }

    private Object required(String name) {
        Object v = params.get(name);
        if (v == null) throw new IllegalArgumentException("no param " + name);
        return v;
    }

    @Override public EventSink events() { return sink; }
    @Override public SyncFactory sync() { return sync; }

    // ---------------------------------------------------------------- threads

    @Override
    public Thread newThread(String name, InterruptibleRunnable body) {
        // Platform, non-daemon thread: a real OS thread, as taught in the course (never virtual).
        Thread t = Thread.ofPlatform().name(name).daemon(false).unstarted(() -> {
            sink.emit(EventType.THREAD_START, null, null);
            sink.state(ThreadState.RUNNING);
            try {
                // A thread created after Stop must not run freely: re-arm the interrupt here,
                // because an interrupt sent before start() may be lost.
                if (stopping) Thread.currentThread().interrupt();
                body.run();
            } catch (InterruptedException e) {
                // normal exit: stop or recovery
            } catch (Throwable e) {
                sink.log("error", name + " crashed: " + e);
            } finally {
                sink.state(ThreadState.TERMINATED);
                sink.emit(EventType.THREAD_END, null, null);
            }
        });
        workers.add(t);
        return t;
    }

    @Override public List<Thread> workers() { return List.copyOf(workers); }

    @Override
    public Optional<Thread> worker(long threadId) {
        return workers.stream().filter(t -> t.threadId() == threadId).findFirst();
    }

    @Override
    public void joinWorkers() throws InterruptedException {
        // Threads that were created but never started have nothing to join (join returns at once).
        // Once a stop was requested the wait is bounded (and keeps re-interrupting stragglers), so a
        // worker that swallows interrupts cannot hang the controller; RunManager reports leftovers.
        long deadline = System.nanoTime() + 2_000_000_000L;
        for (Thread t : workers) {
            while (t.isAlive()) {
                if (!isStopping()) {
                    t.join(100);
                    continue;
                }
                long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (leftMs <= 0) return;
                t.join(Math.min(leftMs, 100));
                if (t.isAlive()) t.interrupt();
            }
        }
    }

    // ---------------------------------------------------------------- time

    @Override
    public void sleep(long ms) throws InterruptedException {
        sink.state(ThreadState.SLEEPING);
        try {
            delay(ms);
        } finally {
            // Also runs when interrupted, so the timeline never shows a sleeping thread that is gone.
            sink.state(ThreadState.RUNNING);
        }
    }

    @Override
    public void delay(long ms) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        // "remaining" is measured in nominal (unscaled) nanoseconds. Every nap of at most 50 ms
        // re-reads the scale, so moving the speed slider takes effect almost immediately.
        double remaining = ms * 1_000_000.0;
        while (remaining > 0) {
            double scale = delayScale;
            double napReal = Math.min(CHUNK_NANOS, remaining * scale);
            long napNanos = Math.max(1, (long) napReal);
            Thread.sleep(napNanos / 1_000_000, (int) (napNanos % 1_000_000)); // throws on interrupt
            remaining -= napReal / scale;
        }
    }

    @Override
    public boolean awaitStop(long realMs) throws InterruptedException {
        long deadline = System.nanoTime() + realMs * 1_000_000L;
        synchronized (stopMonitor) {
            while (!stopping) {
                long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (leftMs <= 0) return false;
                stopMonitor.wait(leftMs);
            }
            return true;
        }
    }

    @Override public boolean isStopping() { return stopping; }

    @Override
    public void requestStop() {
        synchronized (stopMonitor) {
            stopping = true;          // 1. publish the flag
            stopMonitor.notifyAll();  // 2. wake awaitStop() callers
        }
        // 3. interrupt every worker so that blocking calls (sleep, lock, await) return at once.
        for (Thread t : workers) t.interrupt();
    }

    @Override public double delayScale() { return delayScale; }

    /** Live speed change; clamped to 0.1..10. */
    public void setDelayScale(double scale) {
        if (Double.isNaN(scale)) return;
        this.delayScale = Math.max(0.1, Math.min(10.0, scale));
    }

    // ---------------------------------------------------------------- bookkeeping

    @Override
    public void recordAction() {
        actions.computeIfAbsent(Thread.currentThread().threadId(), k -> new AtomicLong()).incrementAndGet();
    }

    @Override
    public long completedActions(long threadId) {
        AtomicLong a = actions.get(threadId);
        return a == null ? 0 : a.get();
    }

    @Override
    public void signalRecovery(long threadId, RecoveryResult result) {
        // Store first, interrupt second: the victim must find the signal when it wakes up.
        recovery.put(threadId, result);
        worker(threadId).ifPresent(Thread::interrupt);
    }

    @Override
    public Optional<RecoveryResult> takeRecoverySignal() {
        return Optional.ofNullable(recovery.remove(Thread.currentThread().threadId()));
    }

    @Override
    public boolean recoveryPending(long threadId) {
        return recovery.containsKey(threadId);
    }
}
