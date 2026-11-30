package playground.core;

/**
 * Starts the per-run deadlock detector (implemented by C1 as playground.deadlock.DefaultDeadlockDetectorProvider).
 *
 * <p>The detector thread polls {@link ScenarioContext#locks()} every ~200 ms, builds the wait-for graph,
 * emits METRIC {kind:"wfg"} on every poll, DEADLOCK_DETECTED for each NEW cycle (confirmed on two
 * consecutive polls), and applies the {@link RecoveryPolicy} chosen by the run's "recovery" param
 * (default NONE when the scenario has no such param). It is NOT a scenario worker (no THREAD_START).
 */
public interface DeadlockDetectorProvider {
    DeadlockDetector start(ScenarioContext ctx);
}
