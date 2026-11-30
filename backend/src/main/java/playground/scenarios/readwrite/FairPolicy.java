package playground.scenarios.readwrite;

import playground.core.EventSink;
import playground.core.EventType;
import playground.core.ThreadState;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * FAIR mode: {@link ReentrantReadWriteLock} with fairness = true. Waiting threads are served roughly
 * in arrival order (FIFO queue): a reader that arrives behind a waiting writer queues up behind it
 * instead of overtaking, and a writer that waits is eventually served, so nobody starves. The price
 * is lower throughput (fewer readers share the lock at once).
 *
 * <p>This lock is not a traced primitive, so we emit the lock events ourselves, following the same
 * sequence as TracedLock: LOCK_REQUEST, [STATE BLOCKED], LOCK_ACQUIRED, [STATE RUNNING], LOCK_RELEASED.
 */
final class FairPolicy implements AccessPolicy {
    private static final String DB = "db";
    private final ReentrantReadWriteLock rw = new ReentrantReadWriteLock(true);
    private final EventSink events;

    FairPolicy(EventSink events) {
        this.events = events;
    }

    @Override
    public void startRead() throws InterruptedException {
        acquire(rw.readLock(), "read");
    }

    @Override
    public void endRead() {
        release(rw.readLock(), "read");
    }

    @Override
    public void startWrite() throws InterruptedException {
        acquire(rw.writeLock(), "write");
    }

    @Override
    public void endWrite() {
        release(rw.writeLock(), "write");
    }

    private void acquire(Lock lock, String mode) throws InterruptedException {
        events.emit(EventType.LOCK_REQUEST, DB, Map.of("mode", mode));
        boolean blocked = false;
        // A timed tryLock with 0 ns still respects the fair queue (the untimed tryLock() would barge in).
        if (!lock.tryLock(0, TimeUnit.NANOSECONDS)) {
            blocked = true;
            events.state(ThreadState.BLOCKED);
            try {
                lock.lockInterruptibly();
            } catch (InterruptedException e) {
                events.state(ThreadState.RUNNING);
                throw e;
            }
        }
        int hold = mode.equals("read") ? rw.getReadHoldCount() : rw.getWriteHoldCount();
        events.emit(EventType.LOCK_ACQUIRED, DB, Map.of("holdCount", hold, "mode", mode));
        if (blocked) events.state(ThreadState.RUNNING);
    }

    private void release(Lock lock, String mode) {
        events.emit(EventType.LOCK_RELEASED, DB, Map.of("mode", mode));
        lock.unlock();
    }
}
