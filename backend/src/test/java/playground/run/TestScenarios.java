package playground.run;

import playground.core.*;

import java.util.List;
import java.util.Map;

/** Tiny scenarios used by the server and run-manager tests. Worker threads are named "tw-...". */
public final class TestScenarios {
    private TestScenarios() {
    }

    public static final String WORKER_PREFIX = "tw-";

    private static ScenarioInfo infoOf(String id) {
        return new ScenarioInfo(id, id, "test scenario", List.of("Bab 1"),
                List.of(ParamSchema.enumParam("mode", "Mode", List.of("A", "B"), "A"),
                        ParamSchema.intParam("workers", "Workers", 1, 8, 3)));
    }

    /** Workers sleep in a loop until stopped; the controller waits for them. */
    public static class Sleepers implements Scenario {
        @Override public ScenarioInfo info() { return infoOf("t-sleepers"); }

        @Override
        public void run(ScenarioContext ctx) throws InterruptedException {
            for (int i = 0; i < ctx.intParam("workers"); i++) {
                ctx.newThread(WORKER_PREFIX + "sleeper-" + i, () -> {
                    while (!ctx.isStopping()) {
                        ctx.sleep(50);
                        ctx.recordAction();
                    }
                }).start();
            }
            ctx.joinWorkers();
        }
    }

    /** One worker holds a traced lock forever, the others block on it. */
    public static class Blocked implements Scenario {
        @Override public ScenarioInfo info() { return infoOf("t-blocked"); }

        @Override
        public void run(ScenarioContext ctx) throws InterruptedException {
            TracedLock m = ctx.sync().lock("m");
            ctx.newThread(WORKER_PREFIX + "holder", () -> {
                m.lock();
                try {
                    ctx.sleep(600_000);
                } finally {
                    m.unlock();
                }
            }).start();
            Thread.sleep(100); // let the holder win
            for (int i = 0; i < 3; i++) {
                ctx.newThread(WORKER_PREFIX + "waiter-" + i, () -> {
                    m.lock();
                    m.unlock();
                }).start();
            }
            ctx.joinWorkers();
        }
    }

    /** Ignores the stop flag completely and only reacts to interrupts (restarts its nap once). */
    public static class Stubborn implements Scenario {
        @Override public ScenarioInfo info() { return infoOf("t-stubborn"); }

        @Override
        public void run(ScenarioContext ctx) throws InterruptedException {
            ctx.newThread(WORKER_PREFIX + "stubborn", () -> Thread.sleep(600_000)).start();
            ctx.joinWorkers();
        }
    }

    /** Throws right away. */
    public static class Failing implements Scenario {
        @Override public ScenarioInfo info() { return infoOf("t-failing"); }

        @Override
        public void run(ScenarioContext ctx) {
            throw new IllegalStateException("boom");
        }
    }

    /** Finishes by itself after one short worker. */
    public static class Quick implements Scenario {
        @Override public ScenarioInfo info() { return infoOf("t-quick"); }

        @Override
        public void run(ScenarioContext ctx) throws InterruptedException {
            ctx.newThread(WORKER_PREFIX + "quick", () -> ctx.sleep(20)).start();
            ctx.joinWorkers();
            ctx.events().metric(Map.of("kind", "test"));
        }
    }

    public static List<Scenario> all() {
        return List.of(new Sleepers(), new Blocked(), new Stubborn(), new Failing(), new Quick());
    }

    /** Names of live threads that belong to scenarios or controllers of any run. */
    public static List<String> liveScenarioThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(Thread::isAlive)
                .map(Thread::getName)
                .filter(n -> n.startsWith(WORKER_PREFIX) || n.startsWith("run-r-"))
                .toList();
    }
}
