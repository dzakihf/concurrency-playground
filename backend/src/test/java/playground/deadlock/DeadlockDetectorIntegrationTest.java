package playground.deadlock;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import playground.core.*;
import playground.stub.StubEventBus;
import playground.stub.StubScenarioContext;
import playground.stub.StubSyncProvider;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Real threads, real (stub) traced locks, real detector thread. Wired like ScenarioHarness does, but the
 * scenario is written inline so the tests control exactly when the deadlock forms.
 */
class DeadlockDetectorIntegrationTest {

    private static final long POLL_MS = 50;

    private static final ScenarioInfo INFO = new ScenarioInfo("deadlock-test", "Deadlock test", "", List.of("Bab 7"),
            List.of(ParamSchema.enumParam("mode", "Mode", List.of("X"), "X"), ParamSchema.recoveryParam()));

    /** One run: bus + sink + traced locks + context + detector. */
    private static final class Fixture {
        final StubEventBus bus = new StubEventBus();
        final String runId = "c1-" + UUID.randomUUID();
        final EventSink sink = bus.openRun(runId);
        final StubScenarioContext ctx;
        final DeadlockDetectorThread detector;
        final List<RecoveryResult> signals = new CopyOnWriteArrayList<>();

        Fixture(String recovery, long pollMs) {
            this(recovery, pollMs, f -> new StubSyncProvider().create(f.sink));
        }

        Fixture(String recovery, long pollMs, java.util.function.Function<Fixture, SyncFactory> syncMaker) {
            ctx = new StubScenarioContext(runId, INFO, Map.of("recovery", recovery), sink, syncMaker.apply(this));
            detector = (DeadlockDetectorThread) new DefaultDeadlockDetectorProvider(pollMs).start(ctx);
        }

        List<Event> events() {
            return bus.history(runId);
        }

        List<Event> ofType(EventType t) {
            return events().stream().filter(e -> e.type() == t).toList();
        }

        List<Event> wfg() {
            return events().stream().filter(e -> e.type() == EventType.METRIC && "wfg".equals(e.data().get("kind"))).toList();
        }

        boolean awaitEvent(Predicate<Event> p, long timeoutMs) throws InterruptedException {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                if (events().stream().anyMatch(p)) return true;
                Thread.sleep(10);
            }
            return events().stream().anyMatch(p);
        }

        void shutdown() throws InterruptedException {
            ctx.requestStop();
            detector.close();
            for (Thread t : ctx.workers()) t.join(2000);
        }

        /**
         * Worker of a lock ring: lock {@code first}, wait until every ring member holds its first lock (so the
         * deadlock is certain), then lock {@code second}, do one action, release. Follows the recovery
         * protocol of events.md section 5.
         *
         * @param ignoreSignals how many recovery interrupts to ignore (a badly written victim)
         */
        InterruptibleRunnable ringWorker(TracedLock first, TracedLock second, CountDownLatch allHoldFirst,
                                         int priorActions, int ignoreSignals) {
            return () -> {
                for (int i = 0; i < priorActions; i++) ctx.recordAction();
                boolean firstAttempt = true;
                int ignored = 0;
                while (true) {
                    try {
                        if (!first.isHeldByCurrentThread()) first.lock();
                        if (firstAttempt) {
                            firstAttempt = false;
                            allHoldFirst.countDown();
                            allHoldFirst.await();
                        }
                        second.lock();
                        ctx.recordAction();
                        second.unlock();
                        first.unlock();
                        return;
                    } catch (InterruptedException e) {
                        if (ctx.isStopping()) throw e;          // stop pressed: exit normally
                        ctx.takeRecoverySignal().ifPresent(signals::add);
                        if (ignored < ignoreSignals) {          // misbehaving victim: keeps its lock, retries
                            ignored++;
                            continue;
                        }
                        ctx.locks().releaseAllHeldByCurrentThread(); // rollback: give up every lock
                        Thread.sleep(100);                          // back-off, then start over
                    }
                }
            };
        }

        /** Starts an n-thread ring; thread i locks lock-i then lock-(i+1 mod n). */
        List<Thread> startRing(int n, int[] priorActions, int[] ignoreSignals) {
            List<TracedLock> locks = new ArrayList<>();
            for (int i = 0; i < n; i++) locks.add(ctx.sync().lock("lock-" + i));
            CountDownLatch latch = new CountDownLatch(n);
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                threads.add(ctx.newThread("w-" + i, ringWorker(locks.get(i), locks.get((i + 1) % n), latch,
                        priorActions[i], ignoreSignals[i])));
            }
            threads.forEach(Thread::start);
            return threads;
        }
    }

    private Fixture fixture;

    @AfterEach
    void tearDown() throws InterruptedException {
        if (fixture != null) fixture.shutdown();
    }

    @SuppressWarnings("unchecked")
    private static List<Long> cycleOf(Event e) {
        return (List<Long>) e.data().get("cycle");
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> edgesOf(Event e) {
        return (List<Map<String, Object>>) e.data().get("edges");
    }

    private static Set<Long> ids(List<Thread> threads) {
        Set<Long> s = new HashSet<>();
        for (Thread t : threads) s.add(t.threadId());
        return s;
    }

    @Test
    void noneDetectsThreeThreadCycleOnceAndStaysDeadlocked() throws Exception {
        fixture = new Fixture("NONE", POLL_MS);
        Thread.sleep(3 * POLL_MS); // a few polls of an idle run first
        List<Thread> ws = fixture.startRing(3, new int[3], new int[3]);

        assertTrue(fixture.awaitEvent(e -> e.type() == EventType.DEADLOCK_DETECTED, 5000), "no DEADLOCK_DETECTED");
        Thread.sleep(15 * POLL_MS); // many more polls: still deadlocked, still reported only once

        List<Event> detected = fixture.ofType(EventType.DEADLOCK_DETECTED);
        assertEquals(1, detected.size(), "a persisting cycle must be reported once");
        Event d = detected.get(0);
        assertEquals("deadlock-detector-" + fixture.runId, d.threadName());
        assertEquals("NONE", d.data().get("policy"));
        List<Long> cycle = cycleOf(d);
        assertEquals(ids(ws), new HashSet<>(cycle));
        // every consecutive pair of the cycle is an edge of the snapshot
        for (int i = 0; i < cycle.size(); i++) {
            long from = cycle.get(i), to = cycle.get((i + 1) % cycle.size());
            assertTrue(edgesOf(d).stream().anyMatch(m -> m.get("from").equals(from) && m.get("to").equals(to)),
                    "missing edge " + from + "->" + to);
        }
        assertEquals(3, ((List<?>) d.data().get("nodes")).size());

        // NONE: nobody is touched
        assertTrue(fixture.ofType(EventType.DEADLOCK_RECOVERED).isEmpty());
        assertTrue(fixture.signals.isEmpty());
        for (Thread t : ws) assertTrue(t.isAlive());

        // wfg metrics: empty cycle before the detection, the cycle afterwards
        List<Event> wfg = fixture.wfg();
        assertTrue(wfg.stream().anyMatch(e -> e.seq() < d.seq() && cycleOf(e).isEmpty()));
        Event last = wfg.get(wfg.size() - 1);
        assertEquals(new HashSet<>(cycle), new HashSet<>(cycleOf(last)));
        assertEquals(3, edgesOf(last).size());
        assertTrue(wfg.size() >= 10, "wfg metric must be emitted on every poll");
    }

    @Test
    void killVictimInterruptsThreadWithFewestActionsAndBothFinish() throws Exception {
        fixture = new Fixture("KILL_VICTIM", POLL_MS);
        // w-0 has done nothing yet, w-1 has completed 3 actions -> w-0 is the cheaper victim.
        List<Thread> ws = fixture.startRing(2, new int[]{0, 3}, new int[]{0, 0});
        for (Thread t : ws) t.join(5000);
        for (Thread t : ws) assertFalse(t.isAlive(), t.getName() + " did not finish");

        Event detected = fixture.ofType(EventType.DEADLOCK_DETECTED).get(0);
        assertEquals("KILL_VICTIM", detected.data().get("policy"));
        assertEquals(ids(ws), new HashSet<>(cycleOf(detected)));

        List<Event> rec = fixture.ofType(EventType.DEADLOCK_RECOVERED);
        assertEquals(1, rec.size());
        Map<String, Object> data = rec.get(0).data();
        assertEquals(ws.get(0).threadId(), data.get("victim"));
        assertEquals("w-0", data.get("victimName"));
        assertEquals("KILL_VICTIM", data.get("policy"));
        assertNull(data.get("resource"));
        assertTrue(data.containsKey("resource"));
        assertTrue(rec.get(0).seq() > detected.seq());

        assertEquals(1, fixture.signals.size());
        assertEquals(ws.get(0).threadId(), fixture.signals.get(0).victimId());
        assertEquals(1, fixture.ctx.completedActions(ws.get(0).threadId()));
        assertEquals(4, fixture.ctx.completedActions(ws.get(1).threadId()));

        // after recovery the graph empties again and the cycle is not reported a second time
        Thread.sleep(5 * POLL_MS);
        List<Event> wfg = fixture.wfg();
        assertTrue(cycleOf(wfg.get(wfg.size() - 1)).isEmpty());
        assertEquals(1, fixture.ofType(EventType.DEADLOCK_DETECTED).size());
    }

    @Test
    void preemptTakesALockFromTheCheapestOwner() throws Exception {
        fixture = new Fixture("PREEMPT", POLL_MS);
        // w-0 owns lock-0 and waits for lock-1 (owned by w-1, 5 actions); w-0 has 1 action -> preempt lock-0.
        List<Thread> ws = fixture.startRing(2, new int[]{1, 5}, new int[]{0, 0});
        for (Thread t : ws) t.join(5000);
        for (Thread t : ws) assertFalse(t.isAlive(), t.getName() + " did not finish");

        List<Event> rec = fixture.ofType(EventType.DEADLOCK_RECOVERED);
        assertEquals(1, rec.size());
        Map<String, Object> data = rec.get(0).data();
        assertEquals("PREEMPT", data.get("policy"));
        assertEquals("lock-0", data.get("resource"));
        assertEquals("lock-0", rec.get(0).resource());
        assertEquals(ws.get(0).threadId(), data.get("victim"));
        assertEquals("w-0", data.get("victimName"));
        assertEquals(Optional.of("lock-0"), Optional.ofNullable(fixture.signals.get(0).resource()));
    }

    @Test
    void victimThatIgnoresTheSignalGetsASecondAttempt() throws Exception {
        fixture = new Fixture("KILL_VICTIM", POLL_MS);
        List<Thread> ws = fixture.startRing(2, new int[]{0, 3}, new int[]{1, 0});
        for (Thread t : ws) t.join(DeadlockDetectorThread.RETRY_AFTER_MS + 5000);
        for (Thread t : ws) assertFalse(t.isAlive(), t.getName() + " did not finish");

        // The bad victim consumed its signal but kept its lock and re-entered the ring. Once a victim has
        // consumed its signal the detector treats a ring that is still (or again) there as a NEW deadlock:
        // reported again and recovered again (with victim rotation, so the other thread goes next).
        assertEquals(2, fixture.ofType(EventType.DEADLOCK_RECOVERED).size());
        assertEquals(2, fixture.ofType(EventType.DEADLOCK_DETECTED).size());
        List<Event> rec = fixture.ofType(EventType.DEADLOCK_RECOVERED);
        assertNotEquals(rec.get(0).data().get("victim"), rec.get(1).data().get("victim"), "victims should rotate");
    }

    @Test
    void closeStopsTheDetectorThread() throws Exception {
        fixture = new Fixture("NONE", POLL_MS);
        Thread t = fixture.detector.thread();
        assertEquals("deadlock-detector-" + fixture.runId, t.getName());
        assertTrue(t.isDaemon());
        assertFalse(t.isVirtual());
        assertTrue(fixture.awaitEvent(e -> e.type() == EventType.METRIC, 2000));
        assertTrue(t.isAlive());
        long t0 = System.nanoTime();
        fixture.detector.close();
        assertTrue(System.nanoTime() - t0 < 1_000_000_000L, "close took too long");
        assertFalse(t.isAlive());
        fixture.detector.close(); // idempotent
        int count = fixture.wfg().size();
        Thread.sleep(3 * POLL_MS);
        assertEquals(count, fixture.wfg().size(), "no polls after close");
        // the detector is not a worker of the run
        assertTrue(fixture.ctx.workers().isEmpty());
        assertTrue(fixture.ofType(EventType.THREAD_START).isEmpty());
    }

    @Test
    void defaultProviderUses200ms() {
        assertEquals(200, new DefaultDeadlockDetectorProvider().pollIntervalMs());
        assertThrows(IllegalArgumentException.class, () -> new DefaultDeadlockDetectorProvider(0));
    }

    @Test
    void noFalsePositiveUnderHeavyOrderedContention() throws Exception {
        fixture = new Fixture("KILL_VICTIM", 10); // poll fast to give phantom cycles every chance
        StubScenarioContext ctx = fixture.ctx;
        int nLocks = 4;
        List<TracedLock> locks = new ArrayList<>();
        for (int i = 0; i < nLocks; i++) locks.add(ctx.sync().lock("r-" + i));
        long end = System.currentTimeMillis() + 3000;
        AtomicInteger rounds = new AtomicInteger();
        List<Thread> ws = new ArrayList<>();
        for (int w = 0; w < 8; w++) {
            ws.add(ctx.newThread("h-" + w, () -> {
                ThreadLocalRandom rnd = ThreadLocalRandom.current();
                while (System.currentTimeMillis() < end) {
                    int a = rnd.nextInt(nLocks), b = rnd.nextInt(nLocks);
                    if (a == b) b = (a + 1) % nLocks;
                    // Prevention by resource ordering: always the lower index first -> no circular wait.
                    TracedLock lo = locks.get(Math.min(a, b)), hi = locks.get(Math.max(a, b));
                    lo.lock();
                    try {
                        hi.lock();
                        try {
                            LockSupport.parkNanos(200_000);
                            ctx.recordAction();
                        } finally {
                            hi.unlock();
                        }
                    } finally {
                        lo.unlock();
                    }
                    rounds.incrementAndGet();
                    LockSupport.parkNanos(rnd.nextInt(300_000));
                }
            }));
        }
        ws.forEach(Thread::start);
        for (Thread t : ws) t.join(10_000);
        for (Thread t : ws) assertFalse(t.isAlive());

        assertTrue(rounds.get() > 100, "workers did too little work: " + rounds.get());
        assertTrue(fixture.wfg().stream().anyMatch(e -> !edgesOf(e).isEmpty()), "contention never showed up in the graph");
        assertTrue(fixture.ofType(EventType.DEADLOCK_DETECTED).isEmpty(), "false positive deadlock");
        assertTrue(fixture.ofType(EventType.DEADLOCK_RECOVERED).isEmpty(), "false recovery");
        assertTrue(fixture.signals.isEmpty());
        assertTrue(fixture.ofType(EventType.LOG).stream().noneMatch(e -> !"info".equals(e.data().get("level"))),
                "unexpected warn/error log: " + fixture.ofType(EventType.LOG));
    }

    @Test
    void crossCheckReportsDeadlockOutsideTracedLocks() throws Exception {
        fixture = new Fixture("NONE", POLL_MS);
        StubScenarioContext ctx = fixture.ctx;
        // Plain (untraced) ReentrantLocks: invisible to our wait-for graph, visible to ThreadMXBean.
        ReentrantLock a = new ReentrantLock(), b = new ReentrantLock();
        CountDownLatch latch = new CountDownLatch(2);
        InterruptibleRunnable r1 = () -> twoLocks(a, b, latch);
        InterruptibleRunnable r2 = () -> twoLocks(b, a, latch);
        ctx.newThread("plain-0", r1).start();
        ctx.newThread("plain-1", r2).start();
        assertTrue(fixture.awaitEvent(e -> e.type() == EventType.LOG && "warn".equals(e.data().get("level"))
                && String.valueOf(e.data().get("message")).contains("JVM-only"), 3000), "no cross-check warning");
        Thread.sleep(5 * POLL_MS);
        long warns = fixture.ofType(EventType.LOG).stream().filter(e -> "warn".equals(e.data().get("level"))).count();
        assertEquals(1, warns, "a persisting mismatch is logged once");
        assertTrue(fixture.ofType(EventType.DEADLOCK_DETECTED).isEmpty());
    }

    private static void twoLocks(ReentrantLock first, ReentrantLock second, CountDownLatch latch) throws InterruptedException {
        first.lockInterruptibly();
        try {
            latch.countDown();
            latch.await();
            second.lockInterruptibly();
            second.unlock();
        } finally {
            first.unlock();
        }
    }

    @Test
    void detectorSurvivesExceptions() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        fixture = new Fixture("NONE", POLL_MS, (Fixture f) -> {
            SyncFactory real = new StubSyncProvider().create(f.sink);
            LockRegistry flaky = new LockRegistry() {
                @Override public void register(TracedLock lock) { real.registry().register(lock); }
                @Override public List<LockInfo> snapshot() {
                    if (calls.incrementAndGet() <= 3) throw new IllegalStateException("boom");
                    return real.registry().snapshot();
                }
                @Override public Optional<TracedLock> find(String r) { return real.registry().find(r); }
                @Override public List<String> heldBy(long id) { return real.registry().heldBy(id); }
                @Override public List<String> releaseAllHeldByCurrentThread() { return real.registry().releaseAllHeldByCurrentThread(); }
            };
            return new SyncFactory() {
                @Override public TracedLock lock(String name, boolean fair) { return real.lock(name, fair); }
                @Override public TracedSemaphore semaphore(String n, int p, boolean f) { return real.semaphore(n, p, f); }
                @Override public TracedSharedInt sharedInt(String n, int v) { return real.sharedInt(n, v); }
                @Override public LockRegistry registry() { return flaky; }
            };
        });
        assertTrue(fixture.awaitEvent(e -> e.type() == EventType.METRIC, 3000), "detector died after an exception");
        List<Event> errors = fixture.ofType(EventType.LOG).stream().filter(e -> "error".equals(e.data().get("level"))).toList();
        assertEquals(1, errors.size(), "same error logged once: " + errors);
        assertTrue(String.valueOf(errors.get(0).data().get("message")).contains("boom"));
        assertTrue(fixture.detector.thread().isAlive());
    }
}
