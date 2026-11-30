package playground.core;

import java.util.List;
import java.util.Optional;

/**
 * Per-run registry of every {@link TracedLock}. Lets the deadlock detector read owners and waiters
 * of all traced locks in the run, and lets recovery force-release locks.
 *
 * <p>Thread-safety: all methods may be called from any thread. {@link #snapshot()} need not be an atomic
 * snapshot across all locks (each LockInfo is internally consistent); the detector compensates by
 * confirming a cycle on two consecutive polls.
 */
public interface LockRegistry {

    /** Called by TracedLock implementations on creation. */
    void register(TracedLock lock);

    /** Owners and waiters of every registered lock. */
    List<LockInfo> snapshot();

    /** Lock by resource name. */
    Optional<TracedLock> find(String resource);

    /** Names of the traced locks currently held by the given thread (in acquisition order). */
    List<String> heldBy(long threadId);

    /**
     * Releases, on behalf of the CURRENT thread, every traced lock it holds (all hold counts),
     * emitting LOCK_RELEASED for each. Used in recovery/stop paths: "release everything I hold and retry".
     * Returns the names released.
     */
    List<String> releaseAllHeldByCurrentThread();
}
