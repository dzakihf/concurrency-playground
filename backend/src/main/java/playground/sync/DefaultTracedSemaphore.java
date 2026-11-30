package playground.sync;

import playground.core.EventSink;
import playground.core.EventType;
import playground.core.ThreadState;
import playground.core.TracedSemaphore;

import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Counting semaphore (Bab 6) on top of {@link Semaphore}.
 *
 * <pre>
 *   acquire():     SEM_WAIT{permits before} → [STATE BLOCKED → ] SEM_ACQUIRED{permits after} [→ STATE RUNNING]
 *                  interrupted while blocked: SEM_WAIT → STATE BLOCKED → STATE RUNNING, then InterruptedException
 *   tryAcquire():  SEM_WAIT → SEM_ACQUIRED on success, nothing on failure
 *   release():     SEM_RELEASE{permits after}
 * </pre>
 * Permit counts are read without extra locking, so under contention they are a best-effort picture (adding a lock
 * just to make the numbers exact would change the timing we want to show: the probe effect).
 * Semaphores have no owner, so they are not part of the lock registry / wait-for graph.
 */
final class DefaultTracedSemaphore implements TracedSemaphore {

    private final String name;
    private final boolean fair;
    private final Semaphore semaphore;
    private final EventSink sink;

    DefaultTracedSemaphore(String name, int permits, boolean fair, EventSink sink) {
        this.name = name;
        this.fair = fair;
        this.semaphore = new Semaphore(permits, fair);
        this.sink = sink;
    }

    @Override
    public String name() {
        return name;
    }

    /** P(S) / wait / down: take a permit, blocking while the count is zero. */
    @Override
    public void acquire() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
        sink.emit(EventType.SEM_WAIT, name, Map.of("permits", semaphore.availablePermits()));

        // Fast path: a permit is available -> decrement the counter and continue without blocking.
        if (tryAcquireWithoutWaiting()) {
            sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", semaphore.availablePermits()));
            return;
        }

        sink.state(ThreadState.BLOCKED);
        try {
            // Blocking: counter is 0, the thread sleeps in the semaphore's queue until some V(S) adds a permit.
            semaphore.acquire();
        } catch (InterruptedException e) {
            sink.state(ThreadState.RUNNING);
            throw e;
        }
        sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", semaphore.availablePermits()));
        sink.state(ThreadState.RUNNING);
    }

    @Override
    public boolean tryAcquire() {
        int before = semaphore.availablePermits();
        boolean acquired;
        try {
            acquired = tryAcquireWithoutWaiting();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // keep the interrupt for the caller; tryAcquire() cannot throw it
            return false;
        }
        if (!acquired) return false;
        int after = semaphore.availablePermits();
        sink.emit(EventType.SEM_WAIT, name, Map.of("permits", Math.max(before, after + 1)));
        sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", after));
        return true;
    }

    /** V(S) / signal / up: add a permit, waking one blocked thread if there is one. */
    @Override
    public void release() {
        // Emitted before the real release so the log shows the V before the P it unblocks.
        sink.emit(EventType.SEM_RELEASE, name, Map.of("permits", semaphore.availablePermits() + 1));
        semaphore.release();
    }

    @Override
    public int availablePermits() {
        return semaphore.availablePermits();
    }

    /** A fair semaphore must not let us overtake queued threads: tryAcquire(0, ns) honours fairness, tryAcquire() barges. */
    private boolean tryAcquireWithoutWaiting() throws InterruptedException {
        return fair ? semaphore.tryAcquire(0, TimeUnit.NANOSECONDS) : semaphore.tryAcquire();
    }

    @Override
    public String toString() {
        return "TracedSemaphore[" + name + ", permits=" + availablePermits() + "]";
    }
}
