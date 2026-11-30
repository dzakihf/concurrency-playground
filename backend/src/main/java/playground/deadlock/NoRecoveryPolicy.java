package playground.deadlock;

import playground.core.DeadlockCycle;
import playground.core.RecoveryMode;
import playground.core.RecoveryPolicy;
import playground.core.RecoveryResult;
import playground.core.ScenarioContext;

import java.util.Optional;

/**
 * NONE: detection only. The deadlock is reported but left alone, so the class can look at the frozen
 * threads and the red cycle in the wait-for graph. (Many real systems do exactly this: the JVM, for
 * example, reports a deadlock via jstack or ThreadMXBean but never breaks it.)
 */
public final class NoRecoveryPolicy implements RecoveryPolicy {

    @Override
    public RecoveryMode mode() {
        return RecoveryMode.NONE;
    }

    @Override
    public Optional<RecoveryResult> recover(DeadlockCycle cycle, ScenarioContext ctx) {
        return Optional.empty();
    }
}
