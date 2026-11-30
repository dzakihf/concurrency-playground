package playground.scenarios.prodcons;

import org.junit.jupiter.api.Test;
import playground.core.ScenarioInfo;
import playground.testkit.ScenarioHarness;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ProducerConsumerScenarioTest {

    private static Map<String, Object> params(String mode) {
        return Map.of("mode", mode, "producers", 4, "consumers", 4, "bufferSize", 3,
                "itemsPerProducer", 40, "produceMs", 0, "consumeMs", 0, "durationSec", 60);
    }

    private static Map<String, Object> runFinal(String mode, long maxMs) throws InterruptedException {
        var r = ScenarioHarness.run(new ProducerConsumerScenario(), params(mode), maxMs);
        assertNull(r.error());
        assertFalse(r.timedOut(), mode + " did not terminate");
        Map<String, Object> m = r.lastMetric("buffer");
        assertNotNull(m);
        assertEquals(true, m.get("final"));
        assertTrue(r.ctx().workers().stream().noneMatch(Thread::isAlive));
        return m;
    }

    private static void assertExactlyOnce(Map<String, Object> m) {
        assertEquals(160, m.get("produced"));
        assertEquals(160, m.get("consumed"));
        assertEquals(List.of(), m.get("duplicates"));
        assertEquals(List.of(), m.get("lost"));
        assertTrue(((List<?>) m.get("slots")).stream().allMatch(s -> s == null));
    }

    @Test
    void infoMatchesContract() {
        ScenarioInfo info = new ProducerConsumerScenario().info();
        assertEquals("producer-consumer", info.id());
        assertEquals(List.of("Bab 6"), info.chapters());
        assertEquals(List.of("mode", "producers", "consumers", "bufferSize", "itemsPerProducer",
                "produceMs", "consumeMs", "durationSec"), info.params().stream().map(p -> p.name()).toList());
        assertEquals(List.of("UNSAFE", "BUSY_WAIT", "SEMAPHORE", "MONITOR"), info.params().get(0).options());
        assertEquals("SEMAPHORE", info.params().get(0).defaultValue());
        assertEquals(16, info.params().get(3).max());
    }

    @Test
    void unsafeShowsLostOrDuplicateItems() throws Exception {
        var m = runFinal("UNSAFE", 60_000);
        int problems = ((List<?>) m.get("lost")).size() + ((List<?>) m.get("duplicates")).size();
        assertTrue(problems > 0, "UNSAFE should lose or duplicate items: " + m);
    }

    @Test
    void semaphoreIsExactlyOnce() throws Exception {
        assertExactlyOnce(runFinal("SEMAPHORE", 60_000));
    }

    @Test
    void monitorIsExactlyOnce() throws Exception {
        assertExactlyOnce(runFinal("MONITOR", 60_000));
    }

    @Test
    void busyWaitIsExactlyOnce() throws Exception {
        assertExactlyOnce(runFinal("BUSY_WAIT", 60_000));
    }

    @Test
    void stopEndsQuickly() throws Exception {
        for (String mode : List.of("UNSAFE", "BUSY_WAIT", "SEMAPHORE", "MONITOR")) {
            long start = System.nanoTime();
            // slow producers so the run is still going when the harness stops it
            var r = ScenarioHarness.run(new ProducerConsumerScenario(),
                    Map.of("mode", mode, "produceMs", 500, "consumeMs", 500, "durationSec", 60), 600);
            long ms = (System.nanoTime() - start) / 1_000_000;
            assertTrue(r.timedOut(), mode);
            assertTrue(ms < 3500, mode + " took " + ms + " ms");
            assertTrue(r.ctx().workers().stream().noneMatch(Thread::isAlive), mode);
            assertNotNull(r.lastMetric("buffer"), mode);
        }
    }
}
