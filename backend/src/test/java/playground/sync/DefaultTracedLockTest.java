package playground.sync;

import org.junit.jupiter.api.Test;
import playground.Wiring;
import playground.core.LockInfo;
import playground.core.TracedLock;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static playground.sync.SyncTestSupport.Worker;
import static playground.sync.SyncTestSupport.awaitParked;
import static playground.sync.SyncTestSupport.hasWaiter;

class DefaultTracedLockTest {

    @Test
    void wiringPicksUpTheRealProvider() {
        assertInstanceOf(DefaultSyncProvider.class, Wiring.syncProvider());
    }

    @Test
    void uncontendedLockEmitsNoStateEvents() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        m.lock();
        assertTrue(m.isHeldByCurrentThread());
        assertEquals(Thread.currentThread().threadId(), m.ownerThreadId());
        m.unlock();
        assertEquals(-1, m.ownerThreadId());

        assertEquals(List.of("LOCK_REQUEST m", "LOCK_ACQUIRED m {holdCount=1}", "LOCK_RELEASED m"),
                s.eventsOf(Thread.currentThread()));
    }

    @Test
    void reentrantLockReportsHoldCount() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        m.lock();
        m.lock();
        LockInfo info = s.info("m");
        assertEquals(2, info.holdCount());
        assertEquals(Thread.currentThread().threadId(), info.ownerId());
        m.unlock();
        assertEquals(1, s.info("m").holdCount());
        m.unlock();
        assertEquals(new LockInfo("m", -1, null, 0, List.of()), s.info("m"));

        assertEquals(List.of(
                "LOCK_REQUEST m", "LOCK_ACQUIRED m {holdCount=1}",
                "LOCK_REQUEST m", "LOCK_ACQUIRED m {holdCount=2}",
                "LOCK_RELEASED m", "LOCK_RELEASED m"), s.eventsOf(Thread.currentThread()));
    }

    @Test
    void contendedLockBlocksAndRegistryShowsOwnerAndWaiter() throws Exception {
        for (boolean fair : new boolean[] {false, true}) {
            SyncTestSupport s = new SyncTestSupport();
            TracedLock m = s.sync.lock("m", fair);
            Thread main = Thread.currentThread();
            m.lock();

            Worker w = new Worker("contender", () -> {
                m.lock();
                m.unlock();
            }).start();
            awaitParked(w.thread);

            LockInfo info = s.info("m");
            assertEquals(main.threadId(), info.ownerId());
            assertEquals(main.getName(), info.ownerName());
            assertEquals(1, info.holdCount());
            assertEquals(List.of(new LockInfo.ThreadRef(w.thread.threadId(), "contender")), info.waiters());

            m.unlock();
            w.join();

            assertEquals(List.of(
                    "LOCK_REQUEST m", "STATE BLOCKED", "LOCK_ACQUIRED m {holdCount=1}", "STATE RUNNING",
                    "LOCK_RELEASED m"), s.eventsOf(w.thread), "fair=" + fair);
            // Causality in the log: the release by main comes before the contender's acquire.
            assertTrue(s.first(main, "LOCK_RELEASED m").seq() < s.first(w.thread, "LOCK_ACQUIRED m {holdCount=1}").seq());
            assertEquals(new LockInfo("m", -1, null, 0, List.of()), s.info("m"));
        }
    }

    @Test
    void tryLockSucceedsImmediately() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        assertTrue(m.tryLock(0));
        assertTrue(m.tryLock(100));
        m.unlock();
        m.unlock();
        assertEquals(List.of(
                "LOCK_REQUEST m", "LOCK_ACQUIRED m {holdCount=1}",
                "LOCK_REQUEST m", "LOCK_ACQUIRED m {holdCount=2}",
                "LOCK_RELEASED m", "LOCK_RELEASED m"), s.eventsOf(Thread.currentThread()));
    }

    @Test
    void tryLockTimesOut() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        m.lock();
        AtomicReference<Boolean> zero = new AtomicReference<>();
        AtomicReference<Boolean> timed = new AtomicReference<>();
        Worker w = new Worker("trier", () -> {
            zero.set(m.tryLock(0));
            timed.set(m.tryLock(50));
            assertFalse(m.isHeldByCurrentThread());
        }).start();
        w.join();
        m.unlock();

        assertFalse(zero.get());
        assertFalse(timed.get());
        assertEquals(List.of(
                "LOCK_REQUEST m", "LOG m {level=info, message=tryLock timeout}",
                "LOCK_REQUEST m", "STATE BLOCKED", "LOG m {level=info, message=tryLock timeout}", "STATE RUNNING"),
                s.eventsOf(w.thread));
        assertTrue(s.info("m").waiters().isEmpty());
    }

    @Test
    void tryLockWithTimeoutSucceedsAfterWaiting() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        m.lock();
        Worker w = new Worker("trier", () -> {
            assertTrue(m.tryLock(5_000));
            m.unlock();
        }).start();
        awaitParked(w.thread);
        assertTrue(hasWaiter(s.info("m"), w.thread));
        m.unlock();
        w.join();
        assertEquals(List.of(
                "LOCK_REQUEST m", "STATE BLOCKED", "LOCK_ACQUIRED m {holdCount=1}", "STATE RUNNING", "LOCK_RELEASED m"),
                s.eventsOf(w.thread));
    }

    @Test
    void unlockWithoutHoldingThrowsAndEmitsNothing() {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        assertThrows(IllegalMonitorStateException.class, m::unlock);
        assertTrue(s.events().isEmpty());
    }

    @Test
    void alreadyInterruptedThreadDoesNotAcquire() {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        Thread.currentThread().interrupt();
        assertThrows(InterruptedException.class, m::lock);
        assertFalse(Thread.currentThread().isInterrupted());
        assertFalse(m.isHeldByCurrentThread());
        assertTrue(s.events().isEmpty());
    }

    /**
     * Deadlock-recovery path: a thread holding "a" blocks on "b" and is interrupted. It must leave lock() without
     * acquiring "b", disappear from b's waiters, keep "a" until it releases everything, then exit cleanly.
     */
    @Test
    void interruptedWhileBlockedExitsCleanlyAndReleasesHeldLocks() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock a = s.sync.lock("a");
        TracedLock b = s.sync.lock("b");
        Thread main = Thread.currentThread();
        b.lock();

        AtomicBoolean interrupted = new AtomicBoolean();
        AtomicReference<List<String>> heldAfterInterrupt = new AtomicReference<>();
        AtomicReference<List<String>> released = new AtomicReference<>();
        Worker victim = new Worker("victim", () -> {
            a.lock();
            try {
                b.lock();
                fail("b must not be acquired");
            } catch (InterruptedException e) {
                interrupted.set(true);
                assertFalse(b.isHeldByCurrentThread());
                assertTrue(a.isHeldByCurrentThread());
                heldAfterInterrupt.set(s.sync.registry().heldBy(Thread.currentThread().threadId()));
            } finally {
                released.set(s.sync.registry().releaseAllHeldByCurrentThread());
            }
        }).start();

        awaitParked(victim.thread);
        LockInfo whileBlocked = s.info("b");
        assertEquals(main.threadId(), whileBlocked.ownerId());
        assertTrue(hasWaiter(whileBlocked, victim.thread));
        assertEquals(victim.thread.threadId(), s.info("a").ownerId());

        victim.thread.interrupt();
        victim.join();

        assertTrue(interrupted.get());
        assertEquals(List.of("a"), heldAfterInterrupt.get());
        assertEquals(List.of("a"), released.get());
        assertEquals(List.of(
                "LOCK_REQUEST a", "LOCK_ACQUIRED a {holdCount=1}",
                "LOCK_REQUEST b", "STATE BLOCKED", "STATE RUNNING",
                "LOCK_RELEASED a"), s.eventsOf(victim.thread));

        // Registry: victim owns nothing and waits for nothing; b still belongs to main.
        assertEquals(List.of(), s.sync.registry().heldBy(victim.thread.threadId()));
        assertEquals(new LockInfo("a", -1, null, 0, List.of()), s.info("a"));
        assertEquals(new LockInfo("b", main.threadId(), main.getName(), 1, List.of()), s.info("b"));
        b.unlock();

        // The freed lock is usable by someone else.
        Worker next = new Worker("next", () -> {
            a.lock();
            a.unlock();
        }).start();
        next.join();
    }

    @Test
    void interruptedWhileWaitingInTryLock() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        m.lock();
        Worker w = new Worker("trier", () -> assertThrows(InterruptedException.class, () -> m.tryLock(10_000))).start();
        awaitParked(w.thread);
        w.thread.interrupt();
        w.join();
        m.unlock();
        assertEquals(List.of("LOCK_REQUEST m", "STATE BLOCKED", "STATE RUNNING"), s.eventsOf(w.thread));
        assertTrue(s.info("m").waiters().isEmpty());
    }

    @Test
    void mutualExclusionHoldsUnderContention() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock m = s.sync.lock("m");
        int[] counter = {0};
        Worker[] workers = new Worker[4];
        for (int i = 0; i < workers.length; i++) {
            workers[i] = new Worker("w-" + i, () -> {
                for (int k = 0; k < 500; k++) {
                    m.lock();
                    try {
                        counter[0]++; // protected by the traced mutex
                    } finally {
                        m.unlock();
                    }
                }
            }).start();
        }
        for (Worker w : workers) w.join();
        assertEquals(2000, counter[0]);
        assertEquals(new LockInfo("m", -1, null, 0, List.of()), s.info("m"));
    }
}
