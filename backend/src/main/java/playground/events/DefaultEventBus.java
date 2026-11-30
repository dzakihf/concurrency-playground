package playground.events;

import playground.core.Event;
import playground.core.EventBus;
import playground.core.EventSink;
import playground.core.RunListener;
import playground.core.Subscription;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The real event bus.
 *
 * <ul>
 *   <li><b>Recording</b> ({@link RunRecorder#emitAs}): lock-free. One CAS for the global seq, one
 *       lock-free enqueue, two volatile writes for the watermark slot. No I/O, no shared lock, no
 *       waiting for the flusher, so instrumentation barely disturbs the scheduling we want to show.</li>
 *   <li><b>Flushing</b>: one daemon platform thread ("event-flusher") wakes every ~50 ms, computes the
 *       watermark ({@link SeqClock}), moves every event at or below it into the run's log in seq order,
 *       and pushes the new log entries to subscribers.</li>
 *   <li><b>Replay</b>: the full log of every run stays in memory; a new subscriber starts at cursor 0.</li>
 * </ul>
 */
public final class DefaultEventBus implements EventBus {

    private static final System.Logger LOG = System.getLogger(DefaultEventBus.class.getName());
    static final long DEFAULT_FLUSH_INTERVAL_MS = 50;
    /** How long closeRun waits for in-flight emits (normally microseconds) before flushing anyway. */
    private static final long CLOSE_WAIT_NANOS = TimeUnit.SECONDS.toNanos(2);

    private final ConcurrentHashMap<String, RunRecorder> runs = new ConcurrentHashMap<>();
    private final long flushIntervalNanos;

    /**
     * Serializes flushes (periodic tick vs. closeRun). Not on the emit path, so a plain lock is fine.
     * Without it two flushers could each drain half of a queue and append to the log out of order.
     */
    private final ReentrantLock flushLock = new ReentrantLock();
    private long lastWatermark; // guarded by flushLock; never moves backwards

    private final Thread flusher;
    private volatile boolean running = true;

    public DefaultEventBus() {
        this(DEFAULT_FLUSH_INTERVAL_MS);
    }

    /** @param flushIntervalMs period of the flusher thread (tests use a few ms) */
    public DefaultEventBus(long flushIntervalMs) {
        if (flushIntervalMs <= 0) throw new IllegalArgumentException("flushIntervalMs must be > 0");
        this.flushIntervalNanos = TimeUnit.MILLISECONDS.toNanos(flushIntervalMs);
        // A platform daemon thread: it must never keep the JVM alive, and virtual threads are off-limits.
        this.flusher = Thread.ofPlatform().name("event-flusher").daemon(true).unstarted(this::flusherLoop);
        this.flusher.start();
    }

    // ------------------------------------------------------------------ EventBus

    @Override
    public EventSink openRun(String runId) {
        RunRecorder fresh = new RunRecorder(runId);
        if (runs.putIfAbsent(runId, fresh) != null) {
            throw new IllegalStateException("run already open: " + runId);
        }
        return fresh;
    }

    @Override
    public Optional<EventSink> sink(String runId) {
        return Optional.ofNullable(runs.get(runId));
    }

    @Override
    public Subscription subscribe(String runId, RunListener listener) {
        RunRecorder run = runs.get(runId);
        if (run == null) throw new NoSuchElementException("unknown run: " + runId);
        Subscriber sub = new Subscriber(run, listener);
        // Register first, then replay on the calling thread. The flusher may already try to serve the
        // new subscriber; the subscriber's cursor + delivery lock make sure every event is sent once.
        run.subscribers.add(sub);
        sub.pump(true);
        return sub;
    }

    @Override
    public List<Event> history(String runId) {
        RunRecorder run = runs.get(runId);
        return run == null ? List.of() : run.snapshot();
    }

    @Override
    public void dropRun(String runId) {
        // Close the run first (no-op if already closed) so subscribers get onEnd, then free its log.
        closeRun(runId);
        runs.remove(runId);
    }

    @Override
    public void closeRun(String runId) {
        RunRecorder run = runs.get(runId);
        if (run == null || run.isClosed()) return;

        // Everything emitted before this call (RUN_END included) has seq <= target. Wait until those
        // emits have all reached the inbox; usually they already have.
        long target = SeqClock.SEQ.get();
        long deadline = System.nanoTime() + CLOSE_WAIT_NANOS;
        while (SeqClock.watermark() < target && System.nanoTime() < deadline) {
            LockSupport.parkNanos(20_000);
        }

        flushLock.lock();
        try {
            long w = Math.max(target, currentWatermark());
            run.flush(w);
            run.markClosed();
        } finally {
            flushLock.unlock();
        }
        // Deliver the rest + onEnd() synchronously, so subscribers are done when closeRun returns.
        for (Subscriber sub : run.subscribers) sub.pump(true);
    }

    @Override
    public void shutdown() {
        running = false;
        LockSupport.unpark(flusher);
        if (Thread.currentThread() != flusher) {
            try {
                flusher.join(5_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // ------------------------------------------------------------------ flusher

    /** Package-private for tests. */
    Thread flusherThread() {
        return flusher;
    }

    /** Caller holds flushLock. */
    private long currentWatermark() {
        lastWatermark = Math.max(lastWatermark, SeqClock.watermark());
        return lastWatermark;
    }

    private void flusherLoop() {
        long next = System.nanoTime();
        while (running) {
            next += flushIntervalNanos;
            long sleep;
            while (running && (sleep = next - System.nanoTime()) > 0) {
                LockSupport.parkNanos(this, sleep); // unparked early by shutdown()
            }
            if (!running) break;
            try {
                tick();
            } catch (Throwable t) {
                // Keep flushing no matter what; a dead flusher would silently freeze every UI.
                LOG.log(System.Logger.Level.ERROR, "event flusher tick failed", t);
            }
            if (System.nanoTime() > next) next = System.nanoTime(); // don't try to "catch up" after a slow tick
        }
    }

    /** One flusher round: move ready events into logs, then serve subscribers. */
    void tick() {
        flushLock.lock();
        try {
            // Compute the watermark BEFORE draining any inbox (see SeqClock for why the order matters).
            long w = currentWatermark();
            for (RunRecorder run : runs.values()) run.flush(w);
        } finally {
            flushLock.unlock();
        }
        // Delivery happens outside flushLock, so a slow listener does not delay closeRun of other runs.
        // tryLock (pump(false)): a subscriber busy with its replay is skipped and re-checked next tick.
        for (RunRecorder run : runs.values()) {
            for (Subscriber sub : run.subscribers) sub.pump(false);
        }
    }
}
