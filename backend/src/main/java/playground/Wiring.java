package playground;

import playground.core.*;
import playground.stub.StubDeadlockDetectorProvider;
import playground.stub.StubEventBus;
import playground.stub.StubSyncProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Finds the real implementations by class name and falls back to stubs when a class does not exist
 * yet. This lets every package compile and run on its own during parallel development.
 * Implementation classes must have a public no-arg constructor.
 */
public final class Wiring {
    private Wiring() {
    }

    public static final String EVENT_BUS = "playground.events.DefaultEventBus";
    public static final String SYNC_PROVIDER = "playground.sync.DefaultSyncProvider";
    public static final String DETECTOR_PROVIDER = "playground.deadlock.DefaultDeadlockDetectorProvider";

    public static final List<String> SCENARIOS = List.of(
            "playground.scenarios.race.RaceCounterScenario",
            "playground.scenarios.prodcons.ProducerConsumerScenario",
            "playground.scenarios.dining.DiningPhilosophersScenario",
            "playground.scenarios.readwrite.ReadersWritersScenario");

    public static final List<String> ROUTES = List.of(
            "playground.server.ApiRoutes",
            "playground.bankers.BankersRoutes");

    public static EventBus eventBus() {
        return load(EventBus.class, EVENT_BUS, StubEventBus::new);
    }

    public static SyncProvider syncProvider() {
        return load(SyncProvider.class, SYNC_PROVIDER, StubSyncProvider::new);
    }

    public static DeadlockDetectorProvider detectorProvider() {
        return load(DeadlockDetectorProvider.class, DETECTOR_PROVIDER, StubDeadlockDetectorProvider::new);
    }

    public static List<Scenario> scenarios() {
        return loadAll(Scenario.class, SCENARIOS);
    }

    public static List<RouteRegistrar> routes() {
        return loadAll(RouteRegistrar.class, ROUTES);
    }

    /** Builds the services with the best implementations available. */
    public static AppServices services() {
        return new AppServices(eventBus(), scenarios(), syncProvider(), detectorProvider());
    }

    static <T> T load(Class<T> type, String className, Supplier<? extends T> fallback) {
        T t = tryLoad(type, className);
        return t != null ? t : fallback.get();
    }

    static <T> List<T> loadAll(Class<T> type, List<String> classNames) {
        List<T> out = new ArrayList<>();
        for (String n : classNames) {
            T t = tryLoad(type, n);
            if (t != null) out.add(t);
        }
        return List.copyOf(out);
    }

    private static <T> T tryLoad(Class<T> type, String className) {
        try {
            Class<?> c = Class.forName(className);
            return type.cast(c.getDeclaredConstructor().newInstance());
        } catch (ClassNotFoundException e) {
            return null;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot instantiate " + className, e);
        }
    }
}
