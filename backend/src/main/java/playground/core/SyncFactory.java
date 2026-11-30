package playground.core;

/**
 * Per-run factory for traced synchronization primitives. All primitives created here emit into the
 * run's {@link EventSink} and locks register in {@link #registry()}.
 * Names must be unique within a run.
 */
public interface SyncFactory {

    /** Non-fair mutex. */
    default TracedLock lock(String name) {
        return lock(name, false);
    }

    TracedLock lock(String name, boolean fair);

    TracedSemaphore semaphore(String name, int permits, boolean fair);

    TracedSharedInt sharedInt(String name, int initialValue);

    LockRegistry registry();
}
