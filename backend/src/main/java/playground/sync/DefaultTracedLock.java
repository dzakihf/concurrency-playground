package playground.sync;

import playground.core.EventSink;
import playground.core.EventType;
import playground.core.LockInfo;
import playground.core.LockInfo.ThreadRef;
import playground.core.ThreadState;
import playground.core.TracedCondition;
import playground.core.TracedLock;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * A mutex (Bab 6) built on {@link java.util.concurrent.locks.ReentrantLock} that records what it does.
 *
 * <h2>Events</h2>
 * <pre>
 *   lock():       LOCK_REQUEST → [STATE BLOCKED → ] LOCK_ACQUIRED{holdCount} [→ STATE RUNNING]
 *                 interrupted while blocked: LOCK_REQUEST → STATE BLOCKED → STATE RUNNING, then InterruptedException
 *   tryLock(ms):  LOCK_REQUEST → [STATE BLOCKED → ] LOCK_ACQUIRED | LOG "tryLock timeout" [→ STATE RUNNING]
 *                 (BLOCKED/RUNNING only when ms &gt; 0 and the lock was not immediately free)
 *   unlock():     LOCK_RELEASED  (one per hold)
 * </pre>
 * STATE BLOCKED is emitted only when the thread really has to wait: we always try a non-blocking acquire first.
 *
 * <h2>Bookkeeping for the deadlock detector</h2>
 * Owner, hold count and the list of waiting threads live together in ONE immutable {@link Book} object behind an
 * {@link AtomicReference}. Every change is a compare-and-set of a whole new Book, so a reader on another thread
 * (the detector) always sees a consistent combination, never e.g. "T is owner and waiter at the same time".
 * The book is conservative: the owner is recorded AFTER the real lock is taken and cleared BEFORE the real lock is
 * released, so whenever the book says "T owns it", T really does.
 *
 * <h2>Event order vs. the probe effect</h2>
 * LOCK_ACQUIRED is emitted after the real acquisition and LOCK_RELEASED before the real release, i.e. while the
 * caller holds the mutex. This costs a tiny bit of extra time inside the critical section but guarantees that in the
 * log a release always comes before the next owner's acquire (no "two owners at once" on the timeline). No internal
 * lock of ours is ever held while emitting.
 */
final class DefaultTracedLock implements TracedLock {

    /** ReentrantLock that exposes its wait queue (protected in the JDK) for the registry snapshot. */
    static final class InspectableReentrantLock extends java.util.concurrent.locks.ReentrantLock {
        InspectableReentrantLock(boolean fair) {
            super(fair);
        }

        Collection<Thread> queuedThreads() {
            return getQueuedThreads();
        }
    }

    /**
     * Immutable bookkeeping state.
     *
     * @param owner     owning thread or null
     * @param holdCount reentrant hold count of the owner (0 when free)
     * @param order     per-thread acquisition ticket of the owner, used to sort {@code heldBy} in acquisition order
     * @param waiters   threads about to block or blocked in lock()/tryLock(ms), in arrival order
     */
    record Book(Thread owner, int holdCount, long order, List<ThreadRef> waiters) {
        static final Book FREE = new Book(null, 0, 0, List.of());
    }

    /** Per-thread acquisition counter: only the owning thread reads/writes its own slot, so no sharing. */
    private static final ThreadLocal<long[]> ACQUISITION_TICKET = ThreadLocal.withInitial(() -> new long[1]);

    private final String name;
    private final boolean fair;
    private final EventSink sink;
    private final InspectableReentrantLock mutex;
    private final AtomicReference<Book> book = new AtomicReference<>(Book.FREE);
    /** Threads currently inside await() of one of this lock's conditions (they do not own the lock meanwhile). */
    private final Set<Thread> conditionWaiters = ConcurrentHashMap.newKeySet();

    DefaultTracedLock(String name, boolean fair, EventSink sink) {
        this.name = name;
        this.fair = fair;
        this.sink = sink;
        this.mutex = new InspectableReentrantLock(fair);
    }

    @Override
    public String name() {
        return name;
    }

    boolean isFair() {
        return fair;
    }

    // ------------------------------------------------------------------ acquire / release

    @Override
    public void lock() throws InterruptedException {
        // Same contract as lockInterruptibly(): an already interrupted thread does not even try.
        if (Thread.interrupted()) throw new InterruptedException();
        sink.emit(EventType.LOCK_REQUEST, name, Map.of());

        // Fast path: the mutex is free (or we already own it) -> enter the critical section without blocking.
        if (tryAcquireWithoutWaiting()) {
            recordAcquired();
            return;
        }

        // Slow path: someone else holds the mutex. We are listed as a waiter BEFORE we block, so the
        // wait-for graph (thread -> resource -> owner) is visible while we sleep.
        ThreadRef me = currentRef();
        addWaiter(me);
        sink.state(ThreadState.BLOCKED);
        try {
            // Blocking: the OS/JVM parks this thread until the owner unlocks. lockInterruptibly (not lock) so that
            // deadlock recovery can break the wait by interrupting the thread.
            mutex.lockInterruptibly();
        } catch (InterruptedException e) {
            // Aborted wait: we never got the mutex. Stop being a waiter and go back to RUNNING to handle it.
            removeWaiter(me);
            sink.state(ThreadState.RUNNING);
            throw e;
        }
        recordAcquired(); // also removes us from the waiters, atomically
        sink.state(ThreadState.RUNNING);
    }

    @Override
    public boolean tryLock(long timeoutMs) throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        sink.emit(EventType.LOCK_REQUEST, name, Map.of());

        if (tryAcquireWithoutWaiting()) {
            recordAcquired();
            return true;
        }
        if (timeoutMs <= 0) {
            logTimeout();
            return false;
        }

        // Bounded waiting: block for at most timeoutMs, then give up (a classic way to avoid deadlock:
        // breaking the "hold and wait" condition by not waiting forever). Registered as a TIMED waiter, so
        // the deadlock detector knows this wait ends by itself.
        Thread self = Thread.currentThread();
        ThreadRef me = new ThreadRef(self.threadId(), self.getName(), true);
        addWaiter(me);
        sink.state(ThreadState.BLOCKED);
        boolean acquired;
        try {
            acquired = mutex.tryLock(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            removeWaiter(me);
            sink.state(ThreadState.RUNNING);
            throw e;
        }
        if (acquired) {
            recordAcquired();
        } else {
            removeWaiter(me);
            logTimeout();
        }
        sink.state(ThreadState.RUNNING);
        return acquired;
    }

    @Override
    public void unlock() {
        if (!mutex.isHeldByCurrentThread()) {
            throw new IllegalMonitorStateException("lock '" + name + "' is not held by " + Thread.currentThread().getName());
        }
        // Leaving the critical section. Emit and clear the bookkeeping BEFORE the real release, so nobody can
        // observe (in the log or in the registry) a new owner while we are still recorded as owner.
        sink.emit(EventType.LOCK_RELEASED, name, Map.of());
        int remaining = mutex.getHoldCount() - 1;
        update(b -> remaining == 0
                ? new Book(null, 0, 0, b.waiters())
                : new Book(b.owner(), remaining, b.order(), b.waiters()));
        // Release: if threads are blocked on this mutex, one of them is woken up.
        mutex.unlock();
    }

    /**
     * Non-blocking acquisition attempt. A fair lock must not let us barge ahead of queued threads, so we use
     * tryLock(0, ns), which honours fairness; plain tryLock() always barges.
     */
    private boolean tryAcquireWithoutWaiting() throws InterruptedException {
        return fair ? mutex.tryLock(0, TimeUnit.NANOSECONDS) : mutex.tryLock();
    }

    /** Called by the new owner right after the real acquisition: record ownership, then emit LOCK_ACQUIRED. */
    private void recordAcquired() {
        Thread me = Thread.currentThread();
        int holds = mutex.getHoldCount();
        long ticket = holds == 1 ? nextTicket() : -1;
        long id = me.threadId();
        update(b -> new Book(me, holds, holds == 1 ? ticket : b.order(), without(b.waiters(), id)));
        sink.emit(EventType.LOCK_ACQUIRED, name, Map.of("holdCount", holds));
    }

    private void logTimeout() {
        sink.emit(EventType.LOG, name, Map.of("level", "info", "message", "tryLock timeout"));
    }

    // ------------------------------------------------------------------ condition support (used by DefaultTracedCondition)

    /**
     * Before a condition wait: the monitor is about to be released completely (all holds). Emits LOCK_RELEASED,
     * clears the owner in the book and returns the hold count to restore later.
     */
    int beforeConditionWait() {
        int holds = mutex.getHoldCount();
        sink.emit(EventType.LOCK_RELEASED, name, Map.of());
        update(b -> new Book(null, 0, 0, b.waiters()));
        conditionWaiters.add(Thread.currentThread());
        return holds;
    }

    /** After a condition wait returned or threw: we own the monitor again with the original hold count. */
    void afterConditionWait(int holds) {
        Thread me = Thread.currentThread();
        conditionWaiters.remove(me);
        long ticket = nextTicket();
        long id = me.threadId();
        update(b -> new Book(me, holds, ticket, without(b.waiters(), id)));
        sink.emit(EventType.LOCK_ACQUIRED, name, Map.of("holdCount", holds));
    }

    InspectableReentrantLock mutex() {
        return mutex;
    }

    EventSink sink() {
        return sink;
    }

    @Override
    public TracedCondition newCondition(String conditionName) {
        return new DefaultTracedCondition(conditionName, this);
    }

    // ------------------------------------------------------------------ queries

    @Override
    public boolean isHeldByCurrentThread() {
        return mutex.isHeldByCurrentThread();
    }

    @Override
    public long ownerThreadId() {
        Thread owner = book.get().owner();
        return owner == null ? -1 : owner.threadId();
    }

    /** Current bookkeeping (one volatile read; immutable, so safe to inspect from any thread). */
    Book book() {
        return book.get();
    }

    /**
     * Consistent view for the deadlock detector. Besides the threads blocked in lock()/tryLock(), threads that were
     * woken from a condition wait and are now queued to re-acquire the monitor are listed as waiters too: they really
     * are waiting for this lock, so the wait-for graph stays truthful.
     */
    LockInfo info() {
        Book b = book.get();
        Thread owner = b.owner();
        List<ThreadRef> waiters = b.waiters();
        if (!conditionWaiters.isEmpty()) {
            List<ThreadRef> all = new ArrayList<>(waiters);
            for (Thread t : mutex.queuedThreads()) {
                if (t != owner && conditionWaiters.contains(t) && !contains(all, t.threadId())) {
                    all.add(new ThreadRef(t.threadId(), t.getName()));
                }
            }
            waiters = List.copyOf(all);
        }
        return owner == null
                ? new LockInfo(name, -1, null, 0, waiters)
                : new LockInfo(name, owner.threadId(), owner.getName(), b.holdCount(), waiters);
    }

    // ------------------------------------------------------------------ helpers

    private void addWaiter(ThreadRef me) {
        update(b -> {
            List<ThreadRef> w = new ArrayList<>(b.waiters().size() + 1);
            w.addAll(b.waiters());
            w.add(me);
            return new Book(b.owner(), b.holdCount(), b.order(), List.copyOf(w));
        });
    }

    private void removeWaiter(ThreadRef me) {
        update(b -> new Book(b.owner(), b.holdCount(), b.order(), without(b.waiters(), me.id())));
    }

    /** Lock-free update: retry the compare-and-set until no other thread changed the book in between. */
    private void update(UnaryOperator<Book> change) {
        Book current;
        Book next;
        do {
            current = book.get();
            next = change.apply(current);
        } while (!book.compareAndSet(current, next));
    }

    private static List<ThreadRef> without(List<ThreadRef> waiters, long threadId) {
        if (!contains(waiters, threadId)) return waiters;
        List<ThreadRef> w = new ArrayList<>(waiters.size());
        for (ThreadRef r : waiters) {
            if (r.id() != threadId) w.add(r);
        }
        return List.copyOf(w);
    }

    private static boolean contains(List<ThreadRef> refs, long threadId) {
        for (ThreadRef r : refs) {
            if (r.id() == threadId) return true;
        }
        return false;
    }

    private static ThreadRef currentRef() {
        Thread t = Thread.currentThread();
        return new ThreadRef(t.threadId(), t.getName());
    }

    private static long nextTicket() {
        long[] counter = ACQUISITION_TICKET.get();
        return ++counter[0];
    }

    @Override
    public String toString() {
        return "TracedLock[" + name + ", owner=" + ownerThreadId() + "]";
    }
}
