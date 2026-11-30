package playground.core;

import java.util.List;
import java.util.Optional;

/** Process-wide services, built by playground.Wiring and handed to every {@link RouteRegistrar}. */
public record AppServices(
        EventBus eventBus,
        List<Scenario> scenarios,
        SyncProvider syncProvider,
        DeadlockDetectorProvider detectorProvider) {

    public Optional<Scenario> scenario(String id) {
        return scenarios.stream().filter(s -> s.info().id().equals(id)).findFirst();
    }
}
