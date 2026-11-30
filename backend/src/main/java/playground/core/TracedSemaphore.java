package playground.core;

/**
 * Counting semaphore (Bab 6: semaphores) that records every operation.
 *
 * <p>{@link #acquire()}: SEM_WAIT(resource, {permits: available-before}) → [STATE BLOCKED] →
 * SEM_ACQUIRED({permits: available-after}) → [STATE RUNNING].
 * {@link #release()}: SEM_RELEASE({permits: available-after}).
 * Semaphores have no owner, so they do not appear in the wait-for graph.
 */
public interface TracedSemaphore {

    String name();

    /** P / wait / down. Interruptible. */
    void acquire() throws InterruptedException;

    /** Non-blocking attempt. Emits SEM_WAIT and SEM_ACQUIRED only on success. */
    boolean tryAcquire();

    /** V / signal / up. */
    void release();

    int availablePermits();
}
