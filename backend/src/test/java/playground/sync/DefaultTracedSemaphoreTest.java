package playground.sync;

import org.junit.jupiter.api.Test;
import playground.core.TracedSemaphore;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static playground.sync.SyncTestSupport.Worker;
import static playground.sync.SyncTestSupport.awaitParked;

class DefaultTracedSemaphoreTest {

    @Test
    void acquireWithoutWaitingAndRelease() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedSemaphore sem = s.sync.semaphore("slots", 2, false);
        sem.acquire();
        assertEquals(1, sem.availablePermits());
        sem.release();
        assertEquals(List.of("SEM_WAIT slots {permits=2}", "SEM_ACQUIRED slots {permits=1}", "SEM_RELEASE slots {permits=2}"),
                s.eventsOf(Thread.currentThread()));
        assertTrue(s.sync.registry().snapshot().isEmpty(), "semaphores are not in the lock registry");
    }

    @Test
    void acquireBlocksUntilRelease() throws Exception {
        for (boolean fair : new boolean[] {false, true}) {
            SyncTestSupport s = new SyncTestSupport();
            TracedSemaphore sem = s.sync.semaphore("full-slots", 0, fair);
            Worker consumer = new Worker("consumer", sem::acquire).start();
            awaitParked(consumer.thread);
            sem.release();
            consumer.join();

            assertEquals(List.of("SEM_WAIT full-slots {permits=0}", "STATE BLOCKED",
                    "SEM_ACQUIRED full-slots {permits=0}", "STATE RUNNING"), s.eventsOf(consumer.thread), "fair=" + fair);
            assertEquals(List.of("SEM_RELEASE full-slots {permits=1}"), s.eventsOf(Thread.currentThread()));
            assertTrue(s.first(Thread.currentThread(), "SEM_RELEASE full-slots {permits=1}").seq()
                    < s.first(consumer.thread, "SEM_ACQUIRED full-slots {permits=0}").seq());
        }
    }

    @Test
    void interruptedWhileBlocked() throws Exception {
        SyncTestSupport s = new SyncTestSupport();
        TracedSemaphore sem = s.sync.semaphore("s", 0, false);
        Worker w = new Worker("waiter", () -> assertThrows(InterruptedException.class, sem::acquire)).start();
        awaitParked(w.thread);
        w.thread.interrupt();
        w.join();
        assertEquals(List.of("SEM_WAIT s {permits=0}", "STATE BLOCKED", "STATE RUNNING"), s.eventsOf(w.thread));
        assertEquals(0, sem.availablePermits());
    }

    @Test
    void tryAcquireEmitsOnlyOnSuccess() {
        SyncTestSupport s = new SyncTestSupport();
        TracedSemaphore sem = s.sync.semaphore("waiter", 1, true);
        assertTrue(sem.tryAcquire());
        assertFalse(sem.tryAcquire());
        assertEquals(List.of("SEM_WAIT waiter {permits=1}", "SEM_ACQUIRED waiter {permits=0}"),
                s.eventsOf(Thread.currentThread()));
    }
}
