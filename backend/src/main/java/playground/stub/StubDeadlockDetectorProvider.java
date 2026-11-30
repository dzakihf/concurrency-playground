package playground.stub;

import playground.core.DeadlockDetector;
import playground.core.DeadlockDetectorProvider;
import playground.core.ScenarioContext;

/** Does nothing. Replaced by playground.deadlock.DefaultDeadlockDetectorProvider (C1). */
public class StubDeadlockDetectorProvider implements DeadlockDetectorProvider {
    @Override
    public DeadlockDetector start(ScenarioContext ctx) {
        return () -> { };
    }
}
