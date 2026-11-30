package playground.scenarios.race;

import playground.core.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Race condition demo (Bab 4 threads, Bab 6 synchronization).
 *
 * <p>N threads each increment ONE shared counter K times. {@code counter++} looks like one step but is
 * really three: read, add one, write. If two threads read the same value, both write value+1 and one
 * update is lost ("lost update"). The three modes:
 * <ul>
 *   <li>UNSAFE: plain shared int, no protection. Final value is usually less than N x K.</li>
 *   <li>MUTEX: the read-modify-write is a critical section guarded by a lock. Always exact.</li>
 *   <li>ATOMIC: a hardware atomic instruction (compare-and-swap / fetch-add). Always exact.</li>
 * </ul>
 *
 * <h2>Event sampling (why the UI does not drown)</h2>
 * 8 threads x 1,000,000 increments would be 8 million (UNSAFE: 16 million) events. So only every
 * {@code sampleEvery}-th increment of each thread is recorded (events carry {@code sampled:true}); all
 * other increments run "silently" at full speed. This also limits the probe effect: tracing every step
 * would slow the threads so much that they would rarely overlap and the race would be hidden.
 */
public class RaceCounterScenario implements Scenario {

    private static final String COUNTER = "counter";
    private static final String MUTEX = "mutex";
    /** Check the stop flag / publish progress every 1024 increments (cheap bit mask). */
    private static final int HOUSEKEEPING_MASK = 1023;
    /** Spacing of per-thread progress counters so they do not share a cache line (avoids false sharing). */
    private static final int PROGRESS_STRIDE = 16;
    private static final long PROGRESS_PERIOD_MS = 100;

    @Override
    public ScenarioInfo info() {
        return new ScenarioInfo(
                "race-counter",
                "Race Counter",
                "Many threads increment one shared counter. Without protection updates are lost; "
                        + "a mutex or an atomic variable keeps the result exact.",
                List.of("Bab 4", "Bab 6"),
                List.of(
                        ParamSchema.enumParam("mode", "Mode", List.of("UNSAFE", "MUTEX", "ATOMIC"), "UNSAFE"),
                        ParamSchema.intParam("threads", "Threads", 1, 64, 8),
                        ParamSchema.intParam("increments", "Increments per thread", 1, 10_000_000, 1_000_000),
                        ParamSchema.boolParam("injectDelay", "Widen race window (yield between read and write)", false),
                        ParamSchema.intParam("sampleEvery", "Record every k-th increment", 100, 1_000_000, 1000)));
    }

    /** Everything the worker threads share during one run. */
    private static final class Shared {
        final String mode;
        final int increments;
        final int sampleEvery;
        final boolean injectDelay;
        final TracedSharedInt counter;           // UNSAFE and MUTEX use this plain int field
        final ReentrantLock lock = new ReentrantLock();
        final AtomicInteger atomicCounter = new AtomicInteger();
        /** Increments each worker has completed (written every 1024 steps and at exit). */
        final AtomicLongArray progress;

        Shared(ScenarioContext ctx, int threads) {
            mode = ctx.enumParam("mode");
            increments = ctx.intParam("increments");
            sampleEvery = ctx.intParam("sampleEvery");
            injectDelay = ctx.boolParam("injectDelay");
            counter = ctx.sync().sharedInt(COUNTER, 0);
            progress = new AtomicLongArray(threads * PROGRESS_STRIDE);
        }

        long expected() {
            long sum = 0;
            for (int i = 0; i < progress.length(); i += PROGRESS_STRIDE) sum += progress.get(i);
            return sum;
        }

        int actual() {
            return mode.equals("ATOMIC") ? atomicCounter.get() : counter.readSilently();
        }
    }

    @Override
    public void run(ScenarioContext ctx) throws InterruptedException {
        int threads = ctx.intParam("threads");
        Shared shared = new Shared(ctx, threads);

        for (int i = 0; i < threads; i++) {
            int index = i;
            ctx.newThread("worker-" + i, () -> incrementLoop(ctx, shared, index)).start();
        }

        try {
            waitForWorkers(ctx, shared);
        } catch (InterruptedException e) {
            ctx.requestStop();
            ctx.joinWorkers();
            emitMetric(ctx, shared, true);
            throw e;
        }
        ctx.joinWorkers();
        emitMetric(ctx, shared, true);
    }

    /** Controller: wait until every worker is done (or Stop), publishing progress about every 100 ms. */
    private void waitForWorkers(ScenarioContext ctx, Shared shared) throws InterruptedException {
        List<Thread> workers = new ArrayList<>(ctx.workers());
        while (workers.stream().anyMatch(Thread::isAlive)) {
            if (ctx.awaitStop(PROGRESS_PERIOD_MS)) return;
            emitMetric(ctx, shared, false);
        }
    }

    /** METRIC race. While running, "expected" = increments attempted so far, so lost is a live estimate. */
    private void emitMetric(ScenarioContext ctx, Shared shared, boolean isFinal) {
        long expected = shared.expected();
        long actual = shared.actual();
        ctx.events().metric(Map.of(
                "kind", "race",
                "mode", shared.mode,
                "expected", expected,
                "actual", actual,
                // "expected" is refreshed every 1024 increments while running, so the live estimate can
                // dip below zero for a moment; clamp it. The final value is exact.
                "lost", isFinal ? expected - actual : Math.max(0, expected - actual),
                "final", isFinal));
    }

    // ------------------------------------------------------------------ worker

    private void incrementLoop(ScenarioContext ctx, Shared s, int index) {
        int slot = index * PROGRESS_STRIDE;
        long done = 0;
        int untilSample = s.sampleEvery;
        try {
            for (int i = 1; i <= s.increments; i++) {
                if ((i & HOUSEKEEPING_MASK) == 0) {
                    s.progress.setOpaque(slot, done);
                    if (ctx.isStopping()) return;      // Stop must work even with 10M increments
                }
                boolean sampled = --untilSample == 0;
                if (sampled) untilSample = s.sampleEvery;

                switch (s.mode) {
                    case "MUTEX" -> incrementWithMutex(ctx, s, sampled);
                    case "ATOMIC" -> incrementAtomically(ctx, s, sampled);
                    default -> incrementUnsafely(s, sampled);
                }
                done = i;
            }
        } finally {
            s.progress.set(slot, done);
        }
    }

    /**
     * UNSAFE: read, (optionally yield), write, with nothing protecting the three steps.
     * If thread A reads 41, then thread B reads 41, both write 42: one increment vanished.
     */
    private void incrementUnsafely(Shared s, boolean sampled) {
        TracedSharedInt counter = s.counter;
        int value = sampled ? counter.read() : counter.readSilently();       // step 1: read
        if (s.injectDelay) {
            Thread.yield();      // give another thread the CPU inside the window: more lost updates
        }
        int next = value + 1;                                                // step 2: modify
        if (sampled) counter.write(next); else counter.writeSilently(next); // step 3: write
    }

    /**
     * MUTEX: the read-modify-write is a CRITICAL SECTION; only one thread may be inside at a time.
     *
     * <p>A TracedLock would emit 2 events per increment, so the hot path uses a plain ReentrantLock and
     * we emit the LOCK_* events by hand for sampled increments only (marked sampled:true). The sampled
     * increments are slightly slower than the rest (probe effect), which is acceptable at 1 in 1000.
     */
    private void incrementWithMutex(ScenarioContext ctx, Shared s, boolean sampled) {
        EventSink events = ctx.events();
        if (sampled) events.emit(EventType.LOCK_REQUEST, MUTEX, Map.of("sampled", true));
        s.lock.lock();                                   // enter critical section (others block here)
        try {
            if (sampled) events.emit(EventType.LOCK_ACQUIRED, MUTEX, Map.of("holdCount", 1, "sampled", true));
            if (s.injectDelay) Thread.yield();           // harmless now: nobody else can get in
            s.counter.writeSilently(s.counter.readSilently() + 1);
            if (sampled) events.emit(EventType.LOCK_RELEASED, MUTEX, Map.of("sampled", true));
        } finally {
            s.lock.unlock();                             // leave critical section
        }
    }

    /** ATOMIC: one indivisible fetch-and-add instruction; no lock, no lost update. */
    private void incrementAtomically(ScenarioContext ctx, Shared s, boolean sampled) {
        if (s.injectDelay) Thread.yield();
        int value = s.atomicCounter.incrementAndGet();
        if (sampled) {
            ctx.events().emit(EventType.SHARED_WRITE, COUNTER, Map.of("value", value, "sampled", true));
        }
    }
}
