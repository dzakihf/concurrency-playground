package playground.core;

import java.util.Optional;

/**
 * Strategy to break a detected deadlock. Implemented by C1 (one implementation per {@link RecoveryMode}).
 * Called on the detector thread.
 */
public interface RecoveryPolicy {

    RecoveryMode mode();

    /**
     * Breaks the cycle, typically by choosing a victim and calling
     * {@link ScenarioContext#signalRecovery(long, RecoveryResult)}.
     *
     * @return what was done, or empty if nothing (NONE)
     */
    Optional<RecoveryResult> recover(DeadlockCycle cycle, ScenarioContext ctx);
}
