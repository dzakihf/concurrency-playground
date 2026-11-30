package playground.core;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Everything a scenario needs during one run. Implemented by A3 (playground.run) and by the
 * stub in playground.stub for tests. All methods are thread-safe.
 */
public interface ScenarioContext {

    String runId();

    String scenarioId();

    /** Parameters after validation: every schema param is present, defaults applied, ints clamped. */
    Map<String, Object> params();

    int intParam(String name);

    String enumParam(String name);

    boolean boolParam(String name);

    /** Event sink of this run. */
    EventSink events();

    /** Factory for traced primitives of this run. */
    SyncFactory sync();

    /** Same as {@code sync().registry()}. */
    default LockRegistry locks() {
        return sync().registry();
    }

    /**
     * Creates (does NOT start) a named non-daemon PLATFORM thread registered as a worker of this run.
     * When it runs it emits THREAD_START then STATE RUNNING; when the body returns or throws it emits
     * STATE TERMINATED then THREAD_END. An InterruptedException escaping the body is a normal exit.
     * Any other exception is reported as a LOG with level "error".
     */
    Thread newThread(String name, InterruptibleRunnable body);

    /** Live and finished worker threads created by {@link #newThread}, in creation order. */
    List<Thread> workers();

    /** Worker thread by id. */
    Optional<Thread> worker(long threadId);

    /** Waits until every worker created so far has terminated. */
    void joinWorkers() throws InterruptedException;

    /**
     * Speed-aware sleep: sleeps {@code ms * delayScale()} milliseconds, emitting STATE SLEEPING before and
     * STATE RUNNING after (also when interrupted). Reacts to speed changes within ~100 ms.
     */
    void sleep(long ms) throws InterruptedException;

    /** Same as {@link #sleep} but emits no STATE events (for tiny injected delays inside a critical section). */
    void delay(long ms) throws InterruptedException;

    /**
     * Waits up to {@code realMs} real milliseconds (NOT scaled) or until a stop is requested.
     * @return true if a stop was requested
     */
    boolean awaitStop(long realMs) throws InterruptedException;

    /** True once Stop was pressed or the scenario called {@link #requestStop()}. Never goes back to false. */
    boolean isStopping();

    /** Sets the stop flag and interrupts every worker. Idempotent. */
    void requestStop();

    /** Current delay multiplier (0.1 to 10; 1 = normal, 2 = delays twice as long). */
    double delayScale();

    /** Counts one completed unit of work (e.g. one meal) for the current thread. */
    void recordAction();

    /** Completed units of work of a thread (0 if unknown). */
    long completedActions(long threadId);

    /**
     * Used by deadlock recovery: stores the signal for the target thread, then interrupts it.
     * The target sees InterruptedException while {@link #isStopping()} is false.
     */
    void signalRecovery(long threadId, RecoveryResult result);

    /** Called by the interrupted thread to learn why it was interrupted (consumes the signal). */
    Optional<RecoveryResult> takeRecoverySignal();

    /**
     * True while a recovery signal for that thread has not been consumed with {@link #takeRecoverySignal()}.
     * The deadlock detector uses it to know when a victim has unwound, so a cycle that forms again
     * right afterwards is reported (and recovered) as a new deadlock.
     */
    default boolean recoveryPending(long threadId) {
        return false;
    }
}
