package playground.testkit;

import playground.Wiring;
import playground.core.*;
import playground.stub.StubScenarioContext;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Runs a scenario outside the server, for JUnit tests. Uses the best EventBus / SyncProvider /
 * detector that {@link Wiring} can find (stubs while other packages are not built yet) and the
 * stub ScenarioContext. Emits RUN_START / RUN_END like the RunManager does.
 *
 * <pre>
 *   var r = ScenarioHarness.run(new DiningPhilosophersScenario(), Map.of("mode", "ORDERED"), 20_000);
 *   assertEquals(0, r.lastMetric("race").get("lost"));
 * </pre>
 */
public final class ScenarioHarness {
    private ScenarioHarness() {
    }

    /** Result of a harness run. */
    public record Result(String runId, List<Event> events, boolean timedOut, Throwable error, StubScenarioContext ctx) {

        /** data of the last METRIC with the given kind, or null. */
        public Map<String, Object> lastMetric(String kind) {
            for (int i = events.size() - 1; i >= 0; i--) {
                Event e = events.get(i);
                if (e.type() == EventType.METRIC && kind.equals(e.data().get("kind"))) return e.data();
            }
            return null;
        }

        public List<Event> ofType(EventType type) {
            return events.stream().filter(e -> e.type() == type).toList();
        }
    }

    /**
     * Runs the scenario until it returns, or until {@code maxMs} elapses (then requests stop and waits
     * up to 2 s more). Deadlock detector included.
     */
    public static Result run(Scenario scenario, Map<String, ?> params, long maxMs) throws InterruptedException {
        EventBus bus = Wiring.eventBus();
        String runId = "test-" + UUID.randomUUID();
        EventSink sink = bus.openRun(runId);
        SyncFactory sync = Wiring.syncProvider().create(sink);
        StubScenarioContext ctx = new StubScenarioContext(runId, scenario.info(), params, sink, sync);
        sink.emit(EventType.RUN_START, null, Map.of("scenarioId", scenario.info().id(), "params", ctx.params()));
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread controller = Thread.ofPlatform().name("run-" + runId).unstarted(() -> {
            try {
                scenario.run(ctx);
            } catch (InterruptedException e) {
                // stopped
            } catch (Throwable t) {
                error.set(t);
            }
        });
        DeadlockDetector detector = Wiring.detectorProvider().start(ctx);
        controller.start();
        controller.join(maxMs);
        boolean timedOut = controller.isAlive();
        if (timedOut) {
            ctx.requestStop();
            controller.interrupt();
            controller.join(2000);
        }
        detector.close();
        for (Thread t : ctx.workers()) t.join(2000);
        sink.emit(EventType.RUN_END, null, Map.of("reason", timedOut ? "stopped" : (error.get() == null ? "completed" : "error")));
        bus.closeRun(runId);
        // give an asynchronous bus time to flush
        long deadline = System.currentTimeMillis() + 2000;
        List<Event> events = bus.history(runId);
        while (events.stream().noneMatch(e -> e.type() == EventType.RUN_END) && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
            events = bus.history(runId);
        }
        bus.shutdown();
        return new Result(runId, events, timedOut, error.get(), ctx);
    }
}
