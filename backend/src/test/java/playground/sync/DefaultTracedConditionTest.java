package playground.sync;

import org.junit.jupiter.api.Test;
import playground.core.LockInfo;
import playground.core.TracedCondition;
import playground.core.TracedLock;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static playground.sync.SyncTestSupport.Worker;
import static playground.sync.SyncTestSupport.await;
import static playground.sync.SyncTestSupport.awaitParked;
import static playground.sync.SyncTestSupport.hasWaiter;

class DefaultTracedConditionTest {

    @Test
    void awaitAndSignalEmitContractSequence() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock monitor = s.sync.lock("monitor");
        TracedCondition notEmpty = monitor.newCondition("not-empty");
        AtomicBoolean ready = new AtomicBoolean();

        Worker consumer = new Worker("consumer", () -> {
            monitor.lock();
            try {
                while (!ready.get()) notEmpty.await();
                assertTrue(monitor.isHeldByCurrentThread());
            } finally {
                monitor.unlock();
            }
        }).start();

        awaitParked(consumer.thread);
        // While waiting on the condition the consumer does NOT own the monitor and is not a lock waiter.
        assertEquals(new LockInfo("monitor", -1, null, 0, List.of()), s.info("monitor"));

        monitor.lock();
        ready.set(true);
        notEmpty.signal();
        monitor.unlock();
        consumer.join();

        assertEquals(List.of(
                "LOCK_REQUEST monitor", "LOCK_ACQUIRED monitor {holdCount=1}",
                "COND_WAIT not-empty {lock=monitor}", "LOCK_RELEASED monitor", "STATE WAITING",
                "COND_WAKE not-empty {lock=monitor}", "LOCK_ACQUIRED monitor {holdCount=1}", "STATE RUNNING",
                "LOCK_RELEASED monitor"), s.eventsOf(consumer.thread));
        assertEquals(List.of(
                "LOCK_REQUEST monitor", "LOCK_ACQUIRED monitor {holdCount=1}",
                "COND_SIGNAL not-empty {all=false, lock=monitor}",
                "LOCK_RELEASED monitor"), s.eventsOf(Thread.currentThread()));
    }

    @Test
    void signalledThreadIsListedAsLockWaiterUntilItReacquires() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock monitor = s.sync.lock("monitor");
        TracedCondition c = monitor.newCondition("c");
        Thread main = Thread.currentThread();

        Worker w = new Worker("waiter", () -> {
            monitor.lock();
            try {
                c.await();
            } finally {
                monitor.unlock();
            }
        }).start();
        awaitParked(w.thread);
        await("waiter released monitor", () -> s.info("monitor").ownerId() == -1);

        monitor.lock();
        c.signalAll();
        // Signalled but the monitor is still ours: the waiter now waits for the LOCK -> wait-for edge waiter -> main.
        await("waiter queued for monitor", () -> hasWaiter(s.info("monitor"), w.thread));
        LockInfo info = s.info("monitor");
        assertEquals(main.threadId(), info.ownerId());
        monitor.unlock();
        w.join();
        assertEquals(new LockInfo("monitor", -1, null, 0, List.of()), s.info("monitor"));
        assertTrue(s.eventsOf(main).contains("COND_SIGNAL c {all=true, lock=monitor}"));
    }

    @Test
    void interruptedAwaitReacquiresLockBeforeThrowing() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock monitor = s.sync.lock("monitor");
        TracedCondition c = monitor.newCondition("c");
        AtomicBoolean heldAfterInterrupt = new AtomicBoolean();

        Worker w = new Worker("waiter", () -> {
            monitor.lock();
            monitor.lock(); // reentrant: await releases and restores both holds
            try {
                c.await();
                fail("expected interrupt");
            } catch (InterruptedException e) {
                heldAfterInterrupt.set(monitor.isHeldByCurrentThread());
                assertEquals(2, s.info("monitor").holdCount());
            } finally {
                s.sync.registry().releaseAllHeldByCurrentThread();
            }
        }).start();
        awaitParked(w.thread);
        w.thread.interrupt();
        w.join();

        assertTrue(heldAfterInterrupt.get());
        assertEquals(List.of(
                "LOCK_REQUEST monitor", "LOCK_ACQUIRED monitor {holdCount=1}",
                "LOCK_REQUEST monitor", "LOCK_ACQUIRED monitor {holdCount=2}",
                "COND_WAIT c {lock=monitor}", "LOCK_RELEASED monitor", "STATE WAITING",
                "COND_WAKE c {lock=monitor}", "LOCK_ACQUIRED monitor {holdCount=2}", "STATE RUNNING",
                "LOCK_RELEASED monitor", "LOCK_RELEASED monitor"), s.eventsOf(w.thread));
        assertEquals(new LockInfo("monitor", -1, null, 0, List.of()), s.info("monitor"));
    }

    @Test
    void timedAwaitReturnsFalseOnTimeout() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock monitor = s.sync.lock("monitor");
        TracedCondition c = monitor.newCondition("c");
        monitor.lock();
        try {
            assertFalse(c.await(20));
            assertTrue(monitor.isHeldByCurrentThread());
        } finally {
            monitor.unlock();
        }
        assertEquals(List.of(
                "LOCK_REQUEST monitor", "LOCK_ACQUIRED monitor {holdCount=1}",
                "COND_WAIT c {lock=monitor}", "LOCK_RELEASED monitor", "STATE WAITING",
                "COND_WAKE c {lock=monitor}", "LOCK_ACQUIRED monitor {holdCount=1}", "STATE RUNNING",
                "LOCK_RELEASED monitor"), s.eventsOf(Thread.currentThread()));
    }

    @Test
    void usingConditionWithoutLockThrowsAndEmitsNothing() {
        SyncTestSupport s = new SyncTestSupport();
        TracedCondition c = s.sync.lock("monitor").newCondition("c");
        assertThrows(IllegalMonitorStateException.class, c::await);
        assertThrows(IllegalMonitorStateException.class, c::signal);
        assertThrows(IllegalMonitorStateException.class, c::signalAll);
        assertTrue(s.events().isEmpty());
    }
}
