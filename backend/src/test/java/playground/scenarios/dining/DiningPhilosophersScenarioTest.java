package playground.scenarios.dining;

import org.junit.jupiter.api.Test;
import playground.Wiring;
import playground.core.*;
import playground.stub.StubScenarioContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

@SuppressWarnings("try")
class DiningPhilosophersScenarioTest {

    /** A running scenario with direct access to the context. */
    private static final class Live implements AutoCloseable {
        final EventBus bus = Wiring.eventBus();
        final StubScenarioContext ctx;
        final Thread controller;
        final DiningPhilosophersScenario scenario = new DiningPhilosophersScenario();

        Live(Map<String, Object> params) {
            String runId = "test-" + UUID.randomUUID();
            EventSink sink = bus.openRun(runId);
            SyncFactory sync = Wiring.syncProvider().create(sink);
            ctx = new StubScenarioContext(runId, scenario.info(), params, sink, sync);
            controller = Thread.ofPlatform().name("run-" + runId).unstarted(() -> {
                try {
                    scenario.run(ctx);
                } catch (InterruptedException ignored) {
                }
            });
            controller.start();
        }

        int n() {
            return ctx.intParam("philosophers");
        }

        /** Philosopher threads (they are created by the controller, so wait for them). */
        List<Thread> philosophers() throws InterruptedException {
            waitFor(5000, () -> ctx.workers().size() == n());
            return ctx.workers();
        }

        long meals() {
            return ctx.workers().stream().mapToLong(t -> ctx.completedActions(t.threadId())).sum();
        }

        /** Stops the run; returns the time it took in ms. */
        long stop() throws InterruptedException {
            long t0 = System.nanoTime();
            ctx.requestStop();
            controller.join(5000);
            for (Thread t : ctx.workers()) t.join(5000);
            return (System.nanoTime() - t0) / 1_000_000;
        }

        @Override
        public void close() throws InterruptedException {
            if (controller.isAlive()) stop();
            bus.shutdown();
        }
    }

    private static boolean waitFor(long ms, BooleanSupplier cond) throws InterruptedException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (cond.getAsBoolean()) return true;
            Thread.sleep(20);
        }
        return cond.getAsBoolean();
    }

    /** True if every philosopher holds exactly its left fork and waits for its right fork. */
    private static boolean isDeadlocked(Live r) throws InterruptedException {
        List<Thread> ps = r.philosophers();
        for (int i = 0; i < ps.size(); i++) {
            long id = ps.get(i).threadId();
            if (!r.ctx.locks().heldBy(id).equals(List.of("fork-" + i))) return false;
            if (ps.get(i).getState() != Thread.State.WAITING && ps.get(i).getState() != Thread.State.TIMED_WAITING
                    && ps.get(i).getState() != Thread.State.BLOCKED) return false;
        }
        return true;
    }

    private static Map<String, Object> params(String mode, int think, int eat, int forkDelay) {
        return Map.of("mode", mode, "thinkMs", think, "eatMs", eat, "forkDelayMs", forkDelay, "durationSec", 60);
    }

    @Test
    void infoMatchesContract() {
        ScenarioInfo info = new DiningPhilosophersScenario().info();
        assertEquals("dining-philosophers", info.id());
        assertEquals(List.of("Bab 6", "Bab 7"), info.chapters());
        assertEquals(List.of("mode", "recovery", "philosophers", "thinkMs", "eatMs", "forkDelayMs", "durationSec"),
                info.params().stream().map(ParamSchema::name).toList());
        ParamSchema mode = info.params().get(0);
        assertEquals(List.of("NAIVE", "ORDERED", "WAITER", "TRY_LOCK"), mode.options());
        assertEquals("NAIVE", mode.defaultValue());
        assertEquals(5, info.params().get(2).defaultValue());
        assertEquals(2, info.params().get(2).min());
        assertEquals(10, info.params().get(2).max());
        assertEquals(100, info.params().get(3).defaultValue());
        assertEquals(100, info.params().get(4).defaultValue());
        // think/eat time can not be 0: a zero-delay run would spin and use a whole CPU core
        assertEquals(10, info.params().get(3).min());
        assertEquals(10, info.params().get(4).min());
        assertEquals(50, info.params().get(5).defaultValue());
        assertEquals(60, info.params().get(6).defaultValue());
    }

    private void assertProgress(String mode) throws Exception {
        try (Live r = new Live(params(mode, 5, 5, 3))) {
            List<Thread> ps = r.philosophers();
            Thread.sleep(2500);
            long meals1 = r.meals();
            long[] each1 = ps.stream().mapToLong(t -> r.ctx.completedActions(t.threadId())).toArray();
            Thread.sleep(2500);
            long meals2 = r.meals();
            assertTrue(meals1 > 0, mode + ": no meals");
            assertTrue(meals2 > meals1 + 5, mode + ": meals stopped increasing " + meals1 + " -> " + meals2);
            for (int i = 0; i < ps.size(); i++) {
                assertTrue(r.ctx.completedActions(ps.get(i).threadId()) > 0, mode + ": philosopher-" + i + " never ate");
                assertTrue(r.ctx.completedActions(ps.get(i).threadId()) >= each1[i]);
            }
            long ms = r.stop();
            assertTrue(ms < 2000, "stop took " + ms + " ms");
            for (Thread t : ps) {
                assertFalse(t.isAlive());
                assertTrue(r.ctx.locks().heldBy(t.threadId()).isEmpty());
            }
        }
    }

    @Test
    void orderedMakesProgress() throws Exception {
        assertProgress("ORDERED");
    }

    @Test
    void waiterMakesProgress() throws Exception {
        assertProgress("WAITER");
    }

    @Test
    void tryLockMakesProgress() throws Exception {
        assertProgress("TRY_LOCK");
    }

    @Test
    void naiveDeadlocks() throws Exception {
        try (Live r = new Live(params("NAIVE", 0, 5, 30))) {
            assertTrue(waitFor(10_000, () -> {
                try {
                    return isDeadlocked(r);
                } catch (InterruptedException e) {
                    return false;
                }
            }), "NAIVE should reach a state where every philosopher holds its left fork");
            long meals = r.meals();
            Thread.sleep(500);
            assertEquals(meals, r.meals(), "meals must not increase while deadlocked");
            assertTrue(isDeadlocked(r));
            // last published metric shows every fork held by its left philosopher
            long ms = r.stop();
            assertTrue(ms < 2000, "stop took " + ms + " ms");
            for (Thread t : r.ctx.workers()) {
                assertFalse(t.isAlive());
                assertTrue(r.ctx.locks().heldBy(t.threadId()).isEmpty(), "forks released on stop");
            }
        }
    }

    @Test
    void recoveryBreaksDeadlockAndMealsResume() throws Exception {
        try (Live r = new Live(params("NAIVE", 0, 5, 30))) {
            List<Thread> ps = r.philosophers();
            int recoveries = 0;
            long deadline = System.currentTimeMillis() + 25_000;
            while (r.meals() < 15 && System.currentTimeMillis() < deadline) {
                if (waitFor(1000, () -> {
                    try {
                        return isDeadlocked(r);
                    } catch (InterruptedException e) {
                        return false;
                    }
                })) {
                    Thread victim = ps.get(recoveries % ps.size());
                    r.ctx.signalRecovery(victim.threadId(),
                            new RecoveryResult(victim.threadId(), victim.getName(), RecoveryMode.KILL_VICTIM, null));
                    recoveries++;
                    Thread.sleep(300);
                }
            }
            assertTrue(recoveries >= 1, "expected at least one deadlock to be recovered");
            assertTrue(r.meals() >= 15, "meals did not resume after recovery: " + r.meals());
            long ms = r.stop();
            assertTrue(ms < 2000, "stop took " + ms + " ms");
            for (Thread t : ps) assertFalse(t.isAlive());
        }
    }
}
