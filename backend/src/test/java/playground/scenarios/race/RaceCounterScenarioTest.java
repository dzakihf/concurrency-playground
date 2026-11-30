package playground.scenarios.race;

import org.junit.jupiter.api.Test;
import playground.core.EventType;
import playground.core.ScenarioInfo;
import playground.testkit.ScenarioHarness;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RaceCounterScenarioTest {

    private static Map<String, Object> runMetric(Map<String, Object> params, long maxMs) throws InterruptedException {
        var r = ScenarioHarness.run(new RaceCounterScenario(), params, maxMs);
        assertNull(r.error());
        assertFalse(r.timedOut());
        Map<String, Object> m = r.lastMetric("race");
        assertNotNull(m);
        assertEquals(true, m.get("final"));
        return m;
    }

    @Test
    void infoMatchesContract() {
        ScenarioInfo info = new RaceCounterScenario().info();
        assertEquals("race-counter", info.id());
        assertEquals(List.of("Bab 4", "Bab 6"), info.chapters());
        assertEquals(List.of("mode", "threads", "increments", "injectDelay", "sampleEvery"),
                info.params().stream().map(p -> p.name()).toList());
        assertEquals("UNSAFE", info.params().get(0).defaultValue());
        assertEquals(1_000_000, info.params().get(2).defaultValue());
        assertEquals(10_000_000, info.params().get(2).max());
        assertEquals(1000, info.params().get(4).defaultValue());
    }

    @Test
    void unsafeLosesUpdates() throws Exception {
        boolean lostSomething = false;
        for (int attempt = 0; attempt < 3 && !lostSomething; attempt++) {
            var m = runMetric(Map.of("mode", "UNSAFE", "threads", 8, "increments", 1_000_000), 60_000);
            long expected = ((Number) m.get("expected")).longValue();
            long actual = ((Number) m.get("actual")).longValue();
            assertEquals(8_000_000L, expected);
            assertEquals(expected - actual, ((Number) m.get("lost")).longValue());
            lostSomething = actual < expected;
        }
        assertTrue(lostSomething, "UNSAFE should lose updates in at least one of 3 runs");
    }

    @Test
    void mutexIsExact() throws Exception {
        var m = runMetric(Map.of("mode", "MUTEX", "threads", 8, "increments", 200_000), 60_000);
        assertEquals(1_600_000L, ((Number) m.get("actual")).longValue());
        assertEquals(0L, ((Number) m.get("lost")).longValue());
    }

    @Test
    void atomicIsExact() throws Exception {
        var m = runMetric(Map.of("mode", "ATOMIC", "threads", 8, "increments", 200_000), 60_000);
        assertEquals(1_600_000L, ((Number) m.get("actual")).longValue());
        assertEquals(0L, ((Number) m.get("lost")).longValue());
    }

    @Test
    void eventsAreSampled() throws Exception {
        var r = ScenarioHarness.run(new RaceCounterScenario(),
                Map.of("mode", "UNSAFE", "threads", 2, "increments", 50_000, "sampleEvery", 1000), 60_000);
        long reads = r.ofType(EventType.SHARED_READ).size();
        assertTrue(reads > 0 && reads <= 2 * 50 + 10, "sampled reads: " + reads);
    }

    @Test
    void stopEndsQuickly() throws Exception {
        long start = System.nanoTime();
        var r = ScenarioHarness.run(new RaceCounterScenario(),
                Map.of("mode", "MUTEX", "threads", 8, "increments", 10_000_000), 500);
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertTrue(r.timedOut());
        assertTrue(ms < 3500, "took " + ms + " ms");
        assertTrue(r.ctx().workers().stream().noneMatch(Thread::isAlive));
    }
}
