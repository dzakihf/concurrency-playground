package playground.stub;

import playground.core.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Functional ScenarioContext for tests (the real one is A3's playground.run.DefaultScenarioContext).
 * Use via {@link playground.testkit.ScenarioHarness}.
 */
public class StubScenarioContext implements ScenarioContext {
    private final String runId;
    private final ScenarioInfo info;
    private final Map<String, Object> params;
    private final EventSink sink;
    private final SyncFactory sync;
    private final List<Thread> workers = new CopyOnWriteArrayList<>();
    private final Map<Long, AtomicLong> actions = new ConcurrentHashMap<>();
    private final Map<Long, RecoveryResult> recovery = new ConcurrentHashMap<>();
    private final Object stopMonitor = new Object();
    private volatile boolean stopping;
    private volatile double delayScale = 1.0;

    public StubScenarioContext(String runId, ScenarioInfo info, Map<String, ?> rawParams, EventSink sink, SyncFactory sync) {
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

    @Override
    public Thread newThread(String name, InterruptibleRunnable body) {
        Thread t = Thread.ofPlatform().name(name).daemon(false).unstarted(() -> {
            sink.emit(EventType.THREAD_START, null, null);
            sink.state(ThreadState.RUNNING);
            try {
                body.run();
            } catch (InterruptedException e) {
                // normal exit on stop
            } catch (Throwable e) {
                sink.log("error", name + " crashed: " + e);
            } finally {
                sink.state(ThreadState.TERMINATED);
                sink.emit(EventType.THREAD_END, null, null);
            }
        });
        workers.add(t);
        if (stopping) t.interrupt();
        return t;
    }

    @Override public List<Thread> workers() { return List.copyOf(workers); }

    @Override public Optional<Thread> worker(long threadId) {
        return workers.stream().filter(t -> t.threadId() == threadId).findFirst();
    }

    @Override public void joinWorkers() throws InterruptedException {
        for (Thread t : workers) t.join();
    }

    @Override public void sleep(long ms) throws InterruptedException {
        sink.state(ThreadState.SLEEPING);
        try {
            delay(ms);
        } finally {
            sink.state(ThreadState.RUNNING);
        }
    }

    @Override public void delay(long ms) throws InterruptedException {
        long scaled = Math.round(ms * delayScale);
        if (scaled > 0) Thread.sleep(scaled);
        else if (Thread.interrupted()) throw new InterruptedException();
    }

    @Override public boolean awaitStop(long realMs) throws InterruptedException {
        long deadline = System.currentTimeMillis() + realMs;
        synchronized (stopMonitor) {
            while (!stopping) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) return false;
                stopMonitor.wait(left);
            }
            return true;
        }
    }

    @Override public boolean isStopping() { return stopping; }

    @Override public void requestStop() {
        synchronized (stopMonitor) {
            stopping = true;
            stopMonitor.notifyAll();
        }
        for (Thread t : workers) t.interrupt();
    }

    @Override public double delayScale() { return delayScale; }

    public void setDelayScale(double scale) { this.delayScale = Math.max(0.1, Math.min(10, scale)); }

    @Override public void recordAction() {
        actions.computeIfAbsent(Thread.currentThread().threadId(), k -> new AtomicLong()).incrementAndGet();
    }

    @Override public long completedActions(long threadId) {
        AtomicLong a = actions.get(threadId);
        return a == null ? 0 : a.get();
    }

    @Override public void signalRecovery(long threadId, RecoveryResult result) {
        recovery.put(threadId, result);
        worker(threadId).ifPresent(Thread::interrupt);
    }

    @Override public Optional<RecoveryResult> takeRecoverySignal() {
        return Optional.ofNullable(recovery.remove(Thread.currentThread().threadId()));
    }

    @Override
    public boolean recoveryPending(long threadId) {
        return recovery.containsKey(threadId);
    }
}
