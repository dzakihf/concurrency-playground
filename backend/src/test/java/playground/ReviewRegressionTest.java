package playground;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import playground.core.*;
import playground.events.DefaultEventBus;
import playground.run.RunManager;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import static org.junit.jupiter.api.Assertions.*;

/** Lead-owned regression tests for the findings of the independent review. */
class ReviewRegressionTest {
    private final DefaultEventBus bus = new DefaultEventBus();

    @AfterEach
    void tearDown() {
        bus.shutdown();
    }

    private List<Event> awaitEnd(String runId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            List<Event> h = bus.history(runId);
            if (!h.isEmpty() && h.get(h.size() - 1).type() == EventType.RUN_END) return h;
            Thread.sleep(20);
        }
        fail("run did not end");
        return List.of();
    }

    /** M2: after Stop, scenarios still emit their final result (race metric with final:true). */
    @Test
    void stoppedRaceRunStillEmitsFinalMetric() throws Exception {
        AppServices services = new AppServices(bus, Wiring.scenarios(), Wiring.syncProvider(), Wiring.detectorProvider());
        RunManager rm = new RunManager(services);
        String runId = rm.start("race-counter", Map.of("mode", "MUTEX", "increments", 10_000_000));
        Thread.sleep(700);
        rm.stop(runId);
        List<Event> events = awaitEnd(runId);
        assertEquals("stopped", events.get(events.size() - 1).data().get("reason"));
        assertTrue(events.stream().anyMatch(e -> e.type() == EventType.METRIC
                && "race".equals(e.data().get("kind")) && Boolean.TRUE.equals(e.data().get("final"))),
                "final race metric missing after Stop");
        // and the live estimate never showed a negative number of lost updates
        assertTrue(events.stream().filter(e -> e.type() == EventType.METRIC && "race".equals(e.data().get("kind")))
                .allMatch(e -> ((Number) e.data().get("lost")).longValue() >= 0));
    }

    /** M1: a dropped run frees its log; unknown afterwards. */
    @Test
    void dropRunForgetsTheRun() {
        EventSink sink = bus.openRun("drop-me");
        sink.emit(EventType.RUN_START, null, Map.of());
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("drop-me");
        assertFalse(bus.history("drop-me").isEmpty());
        bus.dropRun("drop-me");
        assertTrue(bus.history("drop-me").isEmpty());
        assertThrows(NoSuchElementException.class, () -> bus.subscribe("drop-me", b -> { }));
    }

    /** M1: past the per-run cap, high-volume events are dropped but lifecycle/metrics are kept. */
    @Test
    void eventCapKeepsLifecycleEvents() {
        EventSink sink = bus.openRun("cap");
        for (int i = 0; i < 1_600_000; i++) sink.emit(EventType.SHARED_WRITE, "c", Map.of());
        sink.emit(EventType.METRIC, null, Map.of("kind", "race"));
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("cap");
        List<Event> h = bus.history("cap");
        assertTrue(h.size() < 1_510_000, "cap not applied: " + h.size());
        assertTrue(h.stream().anyMatch(e -> e.type() == EventType.LOG && String.valueOf(e.data().get("message")).contains("event cap")));
        assertEquals(EventType.RUN_END, h.get(h.size() - 1).type());
        assertTrue(h.stream().anyMatch(e -> e.type() == EventType.METRIC));
        bus.dropRun("cap");
    }
}
