package playground.core;

/**
 * A condition variable bound to a {@link TracedLock} (Bab 6: monitors, wait/signal).
 *
 * <p>{@link #await()} event sequence (caller must hold the lock):
 * <pre>
 *   COND_WAIT(resource = condition name, data {lock})
 *   LOCK_RELEASED(lock)          the monitor is released while waiting
 *   STATE WAITING
 *   ... signalled ...
 *   COND_WAKE(condition)
 *   LOCK_ACQUIRED(lock)          re-acquired before returning
 *   STATE RUNNING
 * </pre>
 * Spurious wake-ups are possible, so callers must always wait in a {@code while (!predicate)} loop.
 */
public interface TracedCondition {

    String name();

    /** Waits until signalled or interrupted. On interrupt the lock is still re-acquired before throwing. */
    void await() throws InterruptedException;

    /** Like await, with a timeout. Returns false if the time elapsed. */
    boolean await(long timeoutMs) throws InterruptedException;

    /** Wakes one waiter. Emits COND_SIGNAL with data {all:false}. Caller must hold the lock. */
    void signal();

    /** Wakes all waiters. Emits COND_SIGNAL with data {all:true}. Caller must hold the lock. */
    void signalAll();
}
