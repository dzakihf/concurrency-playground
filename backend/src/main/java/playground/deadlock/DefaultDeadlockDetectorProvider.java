package playground.deadlock;

import playground.core.DeadlockDetector;
import playground.core.DeadlockDetectorProvider;
import playground.core.ScenarioContext;

/**
 * Starts one {@link DeadlockDetectorThread} per run (thread name {@code deadlock-detector-<runId>}).
 * The recovery policy comes from the run's "recovery" param (NONE when absent).
 */
public class DefaultDeadlockDetectorProvider implements DeadlockDetectorProvider {

    public static final long DEFAULT_POLL_INTERVAL_MS = 200;

    private final long pollIntervalMs;

    public DefaultDeadlockDetectorProvider() {
        this(DEFAULT_POLL_INTERVAL_MS);
    }

    /** @param pollIntervalMs time between two snapshots of the lock registry */
    public DefaultDeadlockDetectorProvider(long pollIntervalMs) {
        if (pollIntervalMs <= 0) throw new IllegalArgumentException("poll interval must be > 0");
        this.pollIntervalMs = pollIntervalMs;
    }

    public long pollIntervalMs() {
        return pollIntervalMs;
    }

    @Override
    public DeadlockDetector start(ScenarioContext ctx) {
        DeadlockDetectorThread d = new DeadlockDetectorThread(ctx, pollIntervalMs);
        d.start();
        return d;
    }
}
