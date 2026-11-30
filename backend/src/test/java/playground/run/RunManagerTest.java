package playground.run;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import playground.Wiring;
import playground.core.*;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class RunManagerTest {
    private EventBus bus;
    private RunManager manager;

    @BeforeEach
    void setUp() {
        bus = Wiring.eventBus();
        manager = new RunManager(new AppServices(bus, TestScenarios.all(), Wiring.syncProvider(), Wiring.detectorProvider()));
    }

    @AfterEach
    void tearDown() throws Exception {
        manager.shutdown();
        awaitNoThreads(3000);
        bus.shutdown();
    }

    private static void awaitNoThreads(long ms) throws InterruptedException {
        long deadline = System.currentTimeMillis() + ms;
        while (!TestScenarios.liveScenarioThreads().isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(20);
    }

    private List<Event> awaitEnd(String runId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            List<Event> h = bus.history(runId);
            if (h.stream().anyMatch(e -> e.type() == EventType.RUN_END)) return h;
            Thread.sleep(20);
        }
        fail("no RUN_END for " + runId);
        return List.of();
    }

    private static Event runEnd(List<Event> events) {
        return events.stream().filter(e -> e.type() == EventType.RUN_END).findFirst().orElseThrow();
    }

    private void assertStopCleansUp(String scenarioId) throws Exception {
        String runId = manager.start(scenarioId, Map.of());
        Thread.sleep(300);
        assertFalse(TestScenarios.liveScenarioThreads().isEmpty());
        long t0 = System.nanoTime();
        assertTrue(manager.stop(runId));
        List<Event> events = awaitEnd(runId);
        awaitNoThreads(2000);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertEquals(List.of(), TestScenarios.liveScenarioThreads(), "threads left after stop");
        assertTrue(ms < 2500, "stop took " + ms + " ms");
        assertEquals("stopped", runEnd(events).data().get("reason"));
        assertEquals(EventType.RUN_START, events.get(0).type());
    }

    @Test
    void stopLeavesNoThreads_sleepers() throws Exception {
        assertStopCleansUp("t-sleepers");
    }

    @Test
    void stopLeavesNoThreads_workersBlockedInTracedLock() throws Exception {
        assertStopCleansUp("t-blocked");
    }

    @Test
    void stopLeavesNoThreads_scenarioIgnoringStopFlag() throws Exception {
        assertStopCleansUp("t-stubborn");
    }

    @Test
    void stopIsIdempotentAndUnknownRunIsReported() throws Exception {
        String runId = manager.start("t-sleepers", Map.of());
        assertTrue(manager.stop(runId));
        assertTrue(manager.stop(runId));
        awaitEnd(runId);
        assertTrue(manager.stop(runId));
        assertFalse(manager.stop("r-nope"));
    }

    @Test
    void oneActiveRunPerScenario() throws Exception {
        String runId = manager.start("t-sleepers", Map.of());
        assertThrows(RunManager.ScenarioBusyException.class, () -> manager.start("t-sleepers", Map.of()));
        String other = manager.start("t-quick", Map.of());
        awaitEnd(other);
        manager.stop(runId);
        awaitEnd(runId);
        // the slot is free again once RUN_END was emitted (short wait: the controller removes it right after)
        long deadline = System.currentTimeMillis() + 2000;
        while (true) {
            try {
                String again = manager.start("t-sleepers", Map.of());
                manager.stop(again);
                awaitEnd(again);
                break;
            } catch (RunManager.ScenarioBusyException e) {
                if (System.currentTimeMillis() > deadline) throw e;
                Thread.sleep(20);
            }
        }
    }

    @Test
    void unknownScenarioAndBadParams() {
        assertThrows(RunManager.UnknownScenarioException.class, () -> manager.start("nope", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> manager.start("t-sleepers", Map.of("mode", "Z")));
    }

    @Test
    void lifecycleEventsOfWorkers() throws Exception {
        String runId = manager.start("t-quick", Map.of());
        List<Event> events = awaitEnd(runId);
        assertEquals("completed", runEnd(events).data().get("reason"));
        assertEquals(EventType.RUN_START, events.get(0).type());
        assertEquals(1, events.stream().filter(e -> e.type() == EventType.THREAD_START).count());
        assertEquals(1, events.stream().filter(e -> e.type() == EventType.THREAD_END).count());
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.STATE && e.state() == ThreadState.SLEEPING));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.STATE && e.state() == ThreadState.TERMINATED));
        assertEquals("run-" + runId, events.get(0).threadName());
        assertEquals("t-quick", events.get(0).data().get("scenarioId"));
    }

    @Test
    void failingScenarioEndsWithError() throws Exception {
        String runId = manager.start("t-failing", Map.of());
        List<Event> events = awaitEnd(runId);
        Event end = runEnd(events);
        assertEquals("error", end.data().get("reason"));
        assertNotNull(end.data().get("error"));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.LOG && "error".equals(e.data().get("level"))));
    }

    // ---- context behaviour ------------------------------------------------

    private DefaultScenarioContext newContext() {
        EventSink sink = bus.openRun("ctx-" + System.nanoTime());
        return new DefaultScenarioContext(sink.runId(), new TestScenarios.Sleepers().info(), Map.of(), sink,
                Wiring.syncProvider().create(sink));
    }

    @Test
    void speedScaleAffectsSleep() throws Exception {
        DefaultScenarioContext ctx = newContext();
        ctx.setDelayScale(0.1);
        long t0 = System.nanoTime();
        ctx.sleep(1000);
        long fast = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(fast >= 80 && fast < 400, "scaled 0.1 sleep took " + fast);

        ctx.setDelayScale(3);
        t0 = System.nanoTime();
        ctx.sleep(100);
        long slow = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(slow >= 280 && slow < 700, "scaled 3 sleep took " + slow);
        assertEquals(10.0, clamp(ctx, 99), 0.0);
        assertEquals(0.1, clamp(ctx, 0.0001), 0.0);
    }

    private static double clamp(DefaultScenarioContext ctx, double v) {
        ctx.setDelayScale(v);
        return ctx.delayScale();
    }

    @Test
    void speedChangeDuringSleepIsNoticedQuickly() throws Exception {
        DefaultScenarioContext ctx = newContext();
        AtomicLong took = new AtomicLong();
        Thread t = new Thread(() -> {
            long t0 = System.nanoTime();
            try {
                ctx.delay(5000);
            } catch (InterruptedException e) {
                // fail below
            }
            took.set((System.nanoTime() - t0) / 1_000_000);
        });
        t.start();
        Thread.sleep(200);
        ctx.setDelayScale(0.1); // remaining ~4800 nominal ms now take ~480 ms
        t.join(3000);
        assertFalse(t.isAlive());
        assertTrue(took.get() < 1200, "took " + took.get());
    }

    @Test
    void sleepInterruptedStillEmitsRunningState() throws Exception {
        DefaultScenarioContext ctx = newContext();
        Thread t = ctx.newThread("tw-int", () -> ctx.sleep(60_000));
        t.start();
        Thread.sleep(100);
        t.interrupt();
        t.join(2000);
        assertFalse(t.isAlive());
        // The real EventBus flushes asynchronously (~50 ms), so wait until the history caught up.
        List<ThreadState> states = List.of();
        long deadline = System.currentTimeMillis() + 2000;
        while (System.currentTimeMillis() < deadline) {
            states = bus.history(ctx.runId()).stream().filter(e -> e.type() == EventType.STATE).map(Event::state).toList();
            if (states.size() >= 4) break;
            Thread.sleep(20);
        }
        assertEquals(List.of(ThreadState.RUNNING, ThreadState.SLEEPING, ThreadState.RUNNING, ThreadState.TERMINATED), states);
    }

    @Test
    void threadCreatedAfterStopIsInterruptedImmediately() throws Exception {
        DefaultScenarioContext ctx = newContext();
        ctx.requestStop();
        assertTrue(ctx.awaitStop(10));
        Thread t = ctx.newThread("tw-late", () -> ctx.sleep(60_000));
        t.start();
        t.join(1000);
        assertFalse(t.isAlive());
    }

    @Test
    void recoverySignalAndActions() throws Exception {
        DefaultScenarioContext ctx = newContext();
        AtomicLong seen = new AtomicLong(-1);
        Thread t = ctx.newThread("tw-victim", () -> {
            ctx.recordAction();
            ctx.recordAction();
            try {
                Thread.sleep(60_000);
            } catch (InterruptedException e) {
                assertFalse(ctx.isStopping());
                seen.set(ctx.takeRecoverySignal().map(RecoveryResult::victimId).orElse(-2L));
                assertTrue(ctx.takeRecoverySignal().isEmpty());
            }
        });
        t.start();
        Thread.sleep(100);
        assertEquals(2, ctx.completedActions(t.threadId()));
        assertEquals(0, ctx.completedActions(-5));
        ctx.signalRecovery(t.threadId(), new RecoveryResult(t.threadId(), "tw-victim", RecoveryMode.KILL_VICTIM, null));
        t.join(2000);
        assertEquals(t.threadId(), seen.get());
        assertTrue(ctx.worker(t.threadId()).isPresent());
    }

    @Test
    void awaitStopTimesOutAndWakes() throws Exception {
        DefaultScenarioContext ctx = newContext();
        long t0 = System.nanoTime();
        assertFalse(ctx.awaitStop(150));
        assertTrue((System.nanoTime() - t0) / 1_000_000 >= 140);
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(100);
            } catch (InterruptedException ignored) {
            }
            ctx.requestStop();
        });
        t.start();
        assertTrue(ctx.awaitStop(5000));
        assertTrue(ctx.isStopping());
    }
}
