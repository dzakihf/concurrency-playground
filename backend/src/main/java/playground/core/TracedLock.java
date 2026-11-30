package playground.core;

/**
 * A mutual-exclusion lock (Bab 6: mutex) that records everything it does.
 * Implemented by A2 on top of {@link java.util.concurrent.locks.ReentrantLock}.
 *
 * <p>Event sequence for {@link #lock()} (all about the calling thread):
 * <pre>
 *   LOCK_REQUEST(resource)
 *   [STATE BLOCKED]            only if the lock is not immediately available
 *   LOCK_ACQUIRED(resource)
 *   [STATE RUNNING]            only if BLOCKED was emitted
 * </pre>
 * If the wait is interrupted: the thread is removed from the waiters, STATE RUNNING is emitted,
 * then {@link InterruptedException} is thrown (no LOCK_ACQUIRED).
 * {@link #unlock()} emits LOCK_RELEASED.
 *
 * <p>The lock registers itself in the run's {@link LockRegistry} so the deadlock detector can see its
 * owner and waiters at any time.
 */
public interface TracedLock {

    /** Resource name, unique within the run (e.g. "fork-2"). */
    String name();

    /**
     * Acquires the lock, blocking interruptibly (uses lockInterruptibly so deadlock recovery can
     * interrupt a blocked thread). Reentrant: a nested lock by the owner just increments the hold count.
     */
    void lock() throws InterruptedException;

    /**
     * Tries to acquire within {@code timeoutMs} (0 = do not wait). Emits LOCK_REQUEST, then LOCK_ACQUIRED on
     * success or a LOG {"level":"info","message":"tryLock timeout"} with resource on failure.
     * Used by the TRY_LOCK dining mode.
     */
    boolean tryLock(long timeoutMs) throws InterruptedException;

    /** Releases one hold. Emits LOCK_RELEASED. Throws IllegalMonitorStateException if not held by the caller. */
    void unlock();

    boolean isHeldByCurrentThread();

    /** Thread id of the current owner, or -1 if free. */
    long ownerThreadId();

    /** Creates a condition variable bound to this lock (Bab 6: monitor). */
    TracedCondition newCondition(String name);
}
