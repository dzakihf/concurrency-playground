package playground.core;

/**
 * Scheduling state of a scenario thread as shown on the timeline (Bab 4/5: thread life cycle).
 * Only carried by {@link EventType#STATE} events.
 */
public enum ThreadState {
    /** Executing (or runnable) user code. */
    RUNNING,
    /** Blocked waiting to acquire a lock or semaphore permit. */
    BLOCKED,
    /** Waiting on a condition variable (released the monitor, waiting for a signal). */
    WAITING,
    /** Voluntarily sleeping (think time, eat time, injected delay). */
    SLEEPING,
    /** Finished. */
    TERMINATED
}
