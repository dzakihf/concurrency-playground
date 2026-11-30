package playground.core;

/**
 * A runnable concurrency demo. Implementations must have a public no-arg constructor and be stateless
 * between runs (all per-run state lives in local variables / objects created inside {@link #run}).
 *
 * <h2>Rules for scenario code</h2>
 * <ul>
 *   <li>Create every worker with {@link ScenarioContext#newThread} (platform threads only, never virtual).</li>
 *   <li>Use traced primitives from {@link ScenarioContext#sync()} so the UI can see what happens.</li>
 *   <li>Use {@link ScenarioContext#sleep} for think/eat/work time so the speed slider works.</li>
 *   <li>Loop until {@link ScenarioContext#isStopping()}; on {@link InterruptedException}:
 *       if stopping → release what you hold (try/finally) and return;
 *       else → this thread was picked by deadlock recovery: release all held traced locks
 *       ({@link LockRegistry#releaseAllHeldByCurrentThread()}), back off briefly, and retry.</li>
 *   <li>Call {@link ScenarioContext#recordAction()} after each completed unit of work (used to pick victims).</li>
 *   <li>Keep a short comment at each synchronization point explaining the OS concept (student readability).</li>
 * </ul>
 */
public interface Scenario {

    /** Static metadata, including the params schema. Must be cheap and constant. */
    ScenarioInfo info();

    /**
     * Executes one run. Called on a dedicated controller thread created by the RunManager.
     * Starts worker threads, waits for them (or for the duration to elapse, then calls
     * {@link ScenarioContext#requestStop()}), emits final METRICs and returns.
     * The RunManager emits RUN_START before and RUN_END after; the scenario must not.
     *
     * @throws InterruptedException if the run is stopped while waiting
     */
    void run(ScenarioContext ctx) throws InterruptedException;
}
