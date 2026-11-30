package playground.core;

/** Handle of a running per-run deadlock detector thread. */
public interface DeadlockDetector extends AutoCloseable {
    /** Stops and joins the detector thread (within ~1 s). Idempotent. */
    @Override
    void close();
}
