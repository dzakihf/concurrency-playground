package playground.sync;

import playground.core.LockInfo;
import playground.core.LockRegistry;
import playground.core.TracedLock;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Per-run registry of every traced lock: the "resource allocation" view used by the deadlock detector (Bab 7).
 *
 * <p>Thread-safety: locks are kept in concurrent collections and each lock's owner/waiters live in one immutable
 * object behind an atomic reference (see {@link DefaultTracedLock}), so {@link #snapshot()} can be called from any
 * thread at any time without blocking scenario threads, and every {@link LockInfo} is internally consistent.
 * The snapshot is not atomic ACROSS locks; the detector confirms a cycle on two polls.
 *
 * <p>{@link #releaseAllHeldByCurrentThread()} releases locks in reverse acquisition order (like nested unlocks) and
 * calls {@code unlock()} once per hold, so it emits one LOCK_RELEASED <b>per hold</b>, matching the one
 * LOCK_ACQUIRED per hold emitted by {@code lock()}. It returns each lock name once.
 */
final class DefaultLockRegistry implements LockRegistry {

    private final ConcurrentHashMap<String, DefaultTracedLock> byName = new ConcurrentHashMap<>();
    /** Registration order, so snapshots list locks in a stable order (fork-0, fork-1, ...). */
    private final List<DefaultTracedLock> inOrder = new CopyOnWriteArrayList<>();

    @Override
    public void register(TracedLock lock) {
        if (!(lock instanceof DefaultTracedLock traced)) {
            throw new IllegalArgumentException("only locks created by this SyncFactory can be registered: " + lock);
        }
        if (byName.putIfAbsent(traced.name(), traced) != null) {
            throw new IllegalArgumentException("a lock named '" + traced.name() + "' is already registered");
        }
        inOrder.add(traced);
    }

    @Override
    public List<LockInfo> snapshot() {
        List<LockInfo> out = new ArrayList<>(inOrder.size());
        for (DefaultTracedLock lock : inOrder) {
            out.add(lock.info());
        }
        return out;
    }

    @Override
    public Optional<TracedLock> find(String resource) {
        return Optional.ofNullable(byName.get(resource));
    }

    @Override
    public List<String> heldBy(long threadId) {
        List<String> names = new ArrayList<>();
        for (DefaultTracedLock lock : locksOwnedBy(threadId)) {
            names.add(lock.name());
        }
        return names;
    }

    @Override
    public List<String> releaseAllHeldByCurrentThread() {
        List<DefaultTracedLock> held = locksOwnedBy(Thread.currentThread().threadId());
        List<String> released = new ArrayList<>(held.size());
        // Release in reverse acquisition order (last locked, first unlocked).
        for (int i = held.size() - 1; i >= 0; i--) {
            DefaultTracedLock lock = held.get(i);
            boolean any = false;
            while (lock.isHeldByCurrentThread()) {
                lock.unlock(); // one LOCK_RELEASED per hold
                any = true;
            }
            if (any) released.add(lock.name());
        }
        return released;
    }

    /** Locks whose bookkeeping says {@code threadId} owns them, in that thread's acquisition order. */
    private List<DefaultTracedLock> locksOwnedBy(long threadId) {
        record Owned(DefaultTracedLock lock, long order) {
        }
        List<Owned> owned = new ArrayList<>();
        for (DefaultTracedLock lock : inOrder) {
            DefaultTracedLock.Book b = lock.book(); // one consistent read per lock
            if (b.owner() != null && b.owner().threadId() == threadId) {
                owned.add(new Owned(lock, b.order()));
            }
        }
        owned.sort(Comparator.comparingLong(Owned::order));
        List<DefaultTracedLock> out = new ArrayList<>(owned.size());
        for (Owned o : owned) out.add(o.lock());
        return out;
    }
}
