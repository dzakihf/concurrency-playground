package playground.sync;

import org.junit.jupiter.api.Test;
import playground.core.LockInfo;
import playground.core.LockRegistry;
import playground.core.SyncFactory;
import playground.core.TracedLock;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static playground.sync.SyncTestSupport.Worker;
import static playground.sync.SyncTestSupport.awaitParked;

class DefaultLockRegistryTest {

    @Test
    void namesAreUniquePerRun() {
        SyncTestSupport s = new SyncTestSupport();
        s.sync.lock("fork-0");
        assertThrows(IllegalArgumentException.class, () -> s.sync.lock("fork-0"));
        assertThrows(IllegalArgumentException.class, () -> s.sync.semaphore("fork-0", 1, false));
        assertThrows(IllegalArgumentException.class, () -> s.sync.sharedInt("fork-0", 0));
        assertEquals(1, s.sync.registry().snapshot().size());

        // A different run has its own name space and registry.
        SyncFactory other = new DefaultSyncProvider().create(s.sink);
        other.lock("fork-0");
        assertNotSame(s.sync.registry(), other.registry());
    }

    @Test
    void findAndSnapshotInRegistrationOrder() {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock f0 = s.sync.lock("fork-0");
        s.sync.lock("fork-1");
        LockRegistry r = s.sync.registry();
        assertSame(f0, r.find("fork-0").orElseThrow());
        assertTrue(r.find("nope").isEmpty());
        assertEquals(List.of(new LockInfo("fork-0", -1, null, 0, List.of()), new LockInfo("fork-1", -1, null, 0, List.of())),
                r.snapshot());
    }

    @Test
    void heldByIsInAcquisitionOrder() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock a = s.sync.lock("a");
        TracedLock b = s.sync.lock("b");
        TracedLock c = s.sync.lock("c");
        long me = Thread.currentThread().threadId();
        c.lock();
        a.lock();
        b.lock();
        a.lock(); // reentrant hold does not change the order
        assertEquals(List.of("c", "a", "b"), s.sync.registry().heldBy(me));
        b.unlock();
        assertEquals(List.of("c", "a"), s.sync.registry().heldBy(me));
        s.sync.registry().releaseAllHeldByCurrentThread();
        assertEquals(List.of(), s.sync.registry().heldBy(me));
    }

    @Test
    void releaseAllWithReentrantHoldsEmitsOneReleasePerHold() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedLock a = s.sync.lock("a");
        TracedLock b = s.sync.lock("b");
        TracedLock unrelated = s.sync.lock("unrelated");
        a.lock();
        a.lock();
        b.lock();
        Worker other = new Worker("other", unrelated::lock).start(); // held by another thread: must stay held
        other.join();

        int before = s.events().size();
        List<String> released = s.sync.registry().releaseAllHeldByCurrentThread();

        assertEquals(List.of("b", "a"), released, "reverse acquisition order, each name once");
        List<String> releaseEvents = s.events().subList(before, s.events().size()).stream()
                .map(SyncTestSupport::describe).toList();
        assertEquals(List.of("LOCK_RELEASED b", "LOCK_RELEASED a", "LOCK_RELEASED a"), releaseEvents);
        assertFalse(a.isHeldByCurrentThread());
        assertFalse(b.isHeldByCurrentThread());
        assertEquals(-1, a.ownerThreadId());
        assertEquals(other.thread.threadId(), unrelated.ownerThreadId());
        assertEquals(List.of(), s.sync.registry().releaseAllHeldByCurrentThread());
    }

    @Test
    void snapshotShowsCircularWait() throws Exception {
        // Two threads each hold one lock and wait for the other's: the registry must expose the cycle.
        SyncTestSupport s = new SyncTestSupport();
        TracedLock f0 = s.sync.lock("fork-0");
        TracedLock f1 = s.sync.lock("fork-1");
        java.util.concurrent.CountDownLatch bothHoldFirst = new java.util.concurrent.CountDownLatch(2);
        Worker p0 = new Worker("philosopher-0", () -> grab(f0, f1, bothHoldFirst, s));
        Worker p1 = new Worker("philosopher-1", () -> grab(f1, f0, bothHoldFirst, s));
        p0.start();
        p1.start();
        awaitParked(p0.thread);
        awaitParked(p1.thread);
        SyncTestSupport.await("both waiters listed", () ->
                SyncTestSupport.hasWaiter(s.info("fork-1"), p0.thread) && SyncTestSupport.hasWaiter(s.info("fork-0"), p1.thread));

        LockInfo i0 = s.info("fork-0");
        LockInfo i1 = s.info("fork-1");
        assertEquals(p0.thread.threadId(), i0.ownerId());
        assertEquals(p1.thread.threadId(), i1.ownerId());
        assertEquals(List.of(new LockInfo.ThreadRef(p1.thread.threadId(), "philosopher-1")), i0.waiters());
        assertEquals(List.of(new LockInfo.ThreadRef(p0.thread.threadId(), "philosopher-0")), i1.waiters());

        // Recovery: interrupt both; each releases what it holds and exits.
        p0.thread.interrupt();
        p1.thread.interrupt();
        p0.join();
        p1.join();
        assertEquals(new LockInfo("fork-0", -1, null, 0, List.of()), s.info("fork-0"));
        assertEquals(new LockInfo("fork-1", -1, null, 0, List.of()), s.info("fork-1"));
    }

    private static void grab(TracedLock first, TracedLock second, java.util.concurrent.CountDownLatch latch,
                             SyncTestSupport s) throws Exception {
        try {
            first.lock();
            latch.countDown();
            latch.await();
            second.lock();
            fail("should deadlock");
        } catch (InterruptedException expected) {
            // recovery path
        } finally {
            s.sync.registry().releaseAllHeldByCurrentThread();
        }
    }
}
