package playground.run;

import playground.core.*;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Starts, stops and tracks runs. Every run gets one controller platform thread "run-&lt;runId&gt;"
 * that executes {@link Scenario#run}; the workers are created by the scenario via the context.
 * At most one active run per scenario. The last {@value #KEEP_RUNS} runs stay known (their events
 * stay in the EventBus for replay), as long as the finished ones fit in {@link EventBudget#retained()}.
 */
public class RunManager {

    static final int KEEP_RUNS = 20;
    /** How long a stopped controller may take to emit its final results before it is interrupted. */
    static final long STOP_GRACE_MS = 800;
    /** How long the controller waits for workers to die after a stop. */
    static final long JOIN_TIMEOUT_MS = 2000;

    /** Unknown scenario id. */
    public static class UnknownScenarioException extends RuntimeException {
        public UnknownScenarioException(String id) { super("unknown scenario: " + id); }
    }

    /** The scenario already has an active run. */
    public static class ScenarioBusyException extends RuntimeException {
        public ScenarioBusyException(String id) { super("scenario already running: " + id); }
    }

    private static final class Run {
        final String runId;
        final Scenario scenario;
        final DefaultScenarioContext ctx;
        final EventSink sink;
        Thread controller;
        final AtomicBoolean userStopped = new AtomicBoolean();
        volatile boolean finished;

        Run(String runId, Scenario scenario, DefaultScenarioContext ctx, EventSink sink) {
            this.runId = runId;
            this.scenario = scenario;
            this.ctx = ctx;
            this.sink = sink;
        }
    }

    private final AppServices services;
    // Guarded by "this": all runs in creation order, and the active run id per scenario id.
    private final LinkedHashMap<String, Run> runs = new LinkedHashMap<>();
    private final Map<String, String> activeByScenario = new HashMap<>();

    public RunManager(AppServices services) {
        this.services = services;
    }

    /** @return the new run id */
    public String start(String scenarioId, Map<String, ?> rawParams) {
        Scenario scenario = services.scenario(scenarioId).orElseThrow(() -> new UnknownScenarioException(scenarioId));
        // Throws IllegalArgumentException on bad params -> HTTP 400. Done before touching any state.
        Map<String, Object> normalized = Params.normalize(scenario.info(), rawParams);

        Run run;
        synchronized (this) {
            if (activeByScenario.containsKey(scenarioId)) throw new ScenarioBusyException(scenarioId);
            String runId = "r-" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
            EventSink sink = services.eventBus().openRun(runId);
            DefaultScenarioContext ctx;
            try {
                SyncFactory sync = services.syncProvider().create(sink);
                ctx = new DefaultScenarioContext(runId, scenario.info(), normalized, sink, sync);
            } catch (RuntimeException e) {
                services.eventBus().closeRun(runId);
                throw e;
            }
            run = new Run(runId, scenario, ctx, sink);
            runs.put(runId, run);
            activeByScenario.put(scenarioId, runId);
            evictOldRuns();
            Run r = run;
            run.controller = Thread.ofPlatform().name("run-" + runId).daemon(false).unstarted(() -> control(r));
        }
        run.controller.start();
        return run.runId;
    }

    /**
     * Drops the oldest FINISHED runs while there are more than {@value #KEEP_RUNS} runs or the finished
     * runs hold more events than the memory budget allows (never the newest run). Caller holds the monitor.
     */
    private void evictOldRuns() {
        long retained = 0;
        for (Run r : runs.values()) if (r.finished) retained += r.sink.eventCount();
        Iterator<Run> it = runs.values().iterator();
        while (it.hasNext() && (runs.size() > KEEP_RUNS || retained > EventBudget.retained())) {
            Run old = it.next();
            // The newest run is always kept, so the run that just ended can still be replayed.
            if (old.finished && it.hasNext()) {
                it.remove();
                retained -= old.sink.eventCount();
                services.eventBus().dropRun(old.runId); // free its event log too
            }
        }
    }

    public synchronized boolean isKnown(String runId) {
        return runs.containsKey(runId);
    }

    private synchronized Run find(String runId) {
        return runs.get(runId);
    }

    /** Idempotent. @return false if the run id is unknown. */
    public boolean stop(String runId) {
        Run run = find(runId);
        if (run == null) return false;
        if (!run.finished && run.userStopped.compareAndSet(false, true)) {
            // Raise the stop flag and interrupt the workers. The controller wakes from awaitStop()
            // by itself (notifyAll) and then still emits the scenario's final metrics; interrupting
            // it right away would skip them. Only a controller that is still busy after a grace
            // period gets interrupted, so Stop stays bounded even for a misbehaving scenario.
            run.ctx.requestStop();
            Thread controller = run.controller;
            Thread.ofPlatform().name("stop-watchdog-" + run.runId).daemon(true).start(() -> {
                try {
                    controller.join(STOP_GRACE_MS);
                } catch (InterruptedException ignored) {
                    return;
                }
                if (controller.isAlive()) controller.interrupt();
            });
        }
        return true;
    }

    /** @return false if the run id is unknown. */
    public boolean setSpeed(String runId, double scale) {
        Run run = find(runId);
        if (run == null) return false;
        run.ctx.setDelayScale(scale);
        return true;
    }

    /** Stops every active run (server shutdown). */
    public void shutdown() {
        List<String> ids;
        synchronized (this) {
            ids = new ArrayList<>(runs.keySet());
        }
        for (String id : ids) stop(id);
    }

    // ------------------------------------------------------------------ controller thread

    private void control(Run run) {
        DefaultScenarioContext ctx = run.ctx;
        EventSink sink = run.sink;
        String reason = "completed";
        String error = null;
        DeadlockDetector detector = null;
        try {
            sink.emit(EventType.RUN_START, null, Map.of("scenarioId", ctx.scenarioId(), "params", ctx.params()));
            detector = services.detectorProvider().start(ctx);
            if (!run.userStopped.get()) run.scenario.run(ctx); // Stop before start: skip
        } catch (InterruptedException e) {
            // Stop pressed while the scenario was waiting: expected.
        } catch (Throwable t) {
            reason = "error";
            error = t.toString();
            sink.log("error", "scenario failed: " + t);
        }

        // Cleanup: whatever happened, make sure no worker outlives the run.
        Thread.interrupted(); // clear a pending interrupt so join() below works
        ctx.requestStop();    // sets the stop flag and interrupts all workers
        joinWorkersWithTimeout(ctx, sink);
        if (detector != null) {
            try {
                detector.close();
            } catch (RuntimeException e) {
                sink.log("warn", "detector close failed: " + e);
            }
        }
        if (!reason.equals("error") && run.userStopped.get()) reason = "stopped";
        Map<String, Object> end = new LinkedHashMap<>();
        end.put("reason", reason);
        if (error != null) end.put("error", error);
        sink.emit(EventType.RUN_END, null, end);
        run.finished = true;
        synchronized (this) {
            activeByScenario.remove(ctx.scenarioId(), run.runId);
            evictOldRuns();
        }
        services.eventBus().closeRun(run.runId);
    }

    private void joinWorkersWithTimeout(DefaultScenarioContext ctx, EventSink sink) {
        long deadline = System.nanoTime() + JOIN_TIMEOUT_MS * 1_000_000L;
        for (Thread w : ctx.workers()) {
            while (w.isAlive()) {
                long leftMs = (deadline - System.nanoTime()) / 1_000_000L;
                if (leftMs <= 0) break;
                try {
                    w.join(Math.min(leftMs, 100));
                } catch (InterruptedException e) {
                    // a second Stop: keep waiting, the deadline still bounds us
                }
                // A worker may swallow the interrupt; keep poking it until it leaves.
                if (w.isAlive()) w.interrupt();
            }
            if (w.isAlive()) sink.log("warn", "worker did not stop in time: " + w.getName());
        }
    }
}
