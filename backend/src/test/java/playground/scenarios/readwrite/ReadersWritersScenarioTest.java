package playground.scenarios.readwrite;

import org.junit.jupiter.api.Test;
import playground.core.Event;
import playground.core.EventType;
import playground.core.ScenarioInfo;
import playground.testkit.ScenarioHarness;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ReadersWritersScenarioTest {

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> threads(Map<String, Object> metric, String role) {
        return ((List<Map<String, Object>>) metric.get("threads")).stream()
                .filter(t -> role.equals(t.get("role"))).toList();
    }

    private static double avg(List<Map<String, Object>> ts, String key) {
        return ts.stream().mapToLong(t -> ((Number) t.get(key)).longValue()).average().orElse(0);
    }

    /** In every published snapshot: if a writer is inside, it is the only one. */
    @SuppressWarnings("unchecked")
    private static void assertMutualExclusion(ScenarioHarness.Result r) {
        int seen = 0;
        for (Event e : r.ofType(EventType.METRIC)) {
            if (!"rw".equals(e.data().get("kind"))) continue;
            seen++;
            List<Map<String, Object>> inside = (List<Map<String, Object>>) e.data().get("inside");
            boolean writer = inside.stream().anyMatch(m -> "writer".equals(m.get("role")));
            if (writer) assertEquals(1, inside.size(), "writer must be alone: " + inside);
        }
        assertTrue(seen > 5, "expected several rw metrics, got " + seen);
    }

    private static ScenarioHarness.Result run(Map<String, Object> params) throws InterruptedException {
        ScenarioHarness.Result r = ScenarioHarness.run(new ReadersWritersScenario(), params, 20_000);
        assertNull(r.error());
        assertFalse(r.timedOut());
        assertMutualExclusion(r);
        return r;
    }

    @Test
    void infoMatchesContract() {
        ScenarioInfo info = new ReadersWritersScenario().info();
        assertEquals("readers-writers", info.id());
        assertEquals(List.of("Bab 6"), info.chapters());
        assertEquals(List.of("mode", "readers", "writers", "readMs", "writeMs", "readerThinkMs", "writerThinkMs", "durationSec"),
                info.params().stream().map(p -> p.name()).toList());
        assertEquals("READER_PREFERENCE", info.params().get(0).defaultValue());
        assertEquals(30, info.params().get(7).defaultValue());
    }

    @Test
    void readerPreferenceStarvesWriters() throws Exception {
        var r = run(Map.of("mode", "READER_PREFERENCE", "durationSec", 5));
        var m = r.lastMetric("rw");
        double writerWait = avg(threads(m, "writer"), "totalWaitMs");
        double readerWait = avg(threads(m, "reader"), "totalWaitMs");
        assertTrue(writerWait > 2 * Math.max(readerWait, 50), "writers " + writerWait + " readers " + readerWait);
        assertTrue(threads(m, "writer").stream().anyMatch(t -> ((Number) t.get("totalWaitMs")).longValue() > 2000));
    }

    @Test
    void writerPreferenceStarvesReaders() throws Exception {
        // two writers with no think time: there is always a writer waiting, so readers never get in again
        var r = run(Map.of("mode", "WRITER_PREFERENCE", "durationSec", 5, "writers", 2, "writerThinkMs", 0, "readers", 3));
        var m = r.lastMetric("rw");
        double readerMax = avg(threads(m, "reader"), "maxWaitMs");
        double readerAccesses = avg(threads(m, "reader"), "accesses");
        double writerAccesses = avg(threads(m, "writer"), "accesses");
        // readers sat outside for nearly the whole 5 s run and got in far less often than the writers
        assertTrue(readerMax > 3500, "readerMax " + readerMax);
        assertTrue(writerAccesses > 3 * readerAccesses, "writers " + writerAccesses + " readers " + readerAccesses);
    }

    @Test
    void fairLetsEverybodyIn() throws Exception {
        var r = run(Map.of("mode", "FAIR", "durationSec", 5, "readMs", 100, "writeMs", 100,
                "readerThinkMs", 20, "writerThinkMs", 50));
        var m = r.lastMetric("rw");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> all = (List<Map<String, Object>>) m.get("threads");
        assertEquals(7, all.size());
        for (var t : all) assertTrue(((Number) t.get("accesses")).longValue() > 0, "no access: " + t);
        assertTrue(r.ofType(EventType.LOCK_ACQUIRED).stream().anyMatch(e -> "db".equals(e.resource())));
    }

    @Test
    void stopEndsAllThreadsQuickly() throws Exception {
        for (String mode : List.of("READER_PREFERENCE", "WRITER_PREFERENCE", "FAIR")) {
            long t0 = System.nanoTime();
            var r = ScenarioHarness.run(new ReadersWritersScenario(), Map.of("mode", mode, "durationSec", 60), 1500);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(r.timedOut(), mode);
            assertTrue(ms < 1500 + 2500, mode + " took " + ms);
            for (Thread t : r.ctx().workers()) assertFalse(t.isAlive(), mode + " " + t.getName());
        }
    }
}
