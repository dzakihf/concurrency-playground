package playground.sync;

import playground.core.EventSink;
import playground.core.LockRegistry;
import playground.core.SyncFactory;
import playground.core.TracedLock;
import playground.core.TracedSemaphore;
import playground.core.TracedSharedInt;

import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Per-run factory. Locks, semaphores and shared ints share one name space: a resource name identifies
 * exactly one primitive in the event log, so creating two primitives with the same name throws
 * {@link IllegalArgumentException}. (Condition names are scoped to their lock and are not checked.)
 */
final class DefaultSyncFactory implements SyncFactory {

    private final EventSink sink;
    private final DefaultLockRegistry registry = new DefaultLockRegistry();
    private final Set<String> names = ConcurrentHashMap.newKeySet();

    DefaultSyncFactory(EventSink sink) {
        this.sink = Objects.requireNonNull(sink, "sink");
    }

    @Override
    public TracedLock lock(String name, boolean fair) {
        claim(name);
        DefaultTracedLock lock = new DefaultTracedLock(name, fair, sink);
        registry.register(lock);
        return lock;
    }

    @Override
    public TracedSemaphore semaphore(String name, int permits, boolean fair) {
        claim(name);
        return new DefaultTracedSemaphore(name, permits, fair, sink);
    }

    @Override
    public TracedSharedInt sharedInt(String name, int initialValue) {
        claim(name);
        return new DefaultTracedSharedInt(name, initialValue, sink);
    }

    @Override
    public LockRegistry registry() {
        return registry;
    }

    private void claim(String name) {
        Objects.requireNonNull(name, "name");
        if (!names.add(name)) {
            throw new IllegalArgumentException("a primitive named '" + name + "' already exists in this run");
        }
    }
}
