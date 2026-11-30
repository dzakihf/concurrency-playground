package playground.core;

/** Handle returned by {@link EventBus#subscribe}. */
public interface Subscription extends AutoCloseable {
    /** Stops delivery. Idempotent. Never throws. */
    @Override
    void close();
}
