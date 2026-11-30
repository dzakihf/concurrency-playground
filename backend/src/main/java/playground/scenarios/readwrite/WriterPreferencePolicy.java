package playground.scenarios.readwrite;

import playground.core.SyncFactory;
import playground.core.TracedCondition;
import playground.core.TracedLock;

/**
 * Second readers-writers problem: writers have priority. Implemented as a monitor
 * (one lock + two condition variables).
 *
 * <p>Rule: a reader may only enter when nobody writes AND no writer is waiting. So as soon as a writer
 * announces itself, every new reader stays outside, the readers inside drain out, and the writer goes
 * in. When a writer finishes it hands over to the next waiting writer first; readers only get a turn when
 * no writer is waiting. With a steady stream of writers the readers STARVE.
 */
final class WriterPreferencePolicy implements AccessPolicy {
    private final TracedLock monitor;
    private final TracedCondition canRead;
    private final TracedCondition canWrite;
    // state, protected by monitor
    private int activeReaders;
    private boolean activeWriter;
    private int waitingWriters;

    WriterPreferencePolicy(SyncFactory sync) {
        this.monitor = sync.lock("db-monitor");
        this.canRead = monitor.newCondition("can-read");
        this.canWrite = monitor.newCondition("can-write");
    }

    @Override
    public void startRead() throws InterruptedException {
        monitor.lock();
        try {
            // Always re-check the predicate in a loop (spurious wake-ups, other threads got in first).
            while (activeWriter || waitingWriters > 0) canRead.await();
            activeReaders++;
        } finally {
            monitor.unlock();
        }
    }

    @Override
    public void endRead() {
        Locks.lockUninterruptibly(monitor);
        try {
            activeReaders--;
            if (activeReaders == 0 && waitingWriters > 0) canWrite.signal(); // last reader out: a writer may go
        } finally {
            monitor.unlock();
        }
    }

    @Override
    public void startWrite() throws InterruptedException {
        monitor.lock();
        boolean entered = false;
        try {
            waitingWriters++; // announce: from now on new readers are held back
            try {
                while (activeWriter || activeReaders > 0) canWrite.await();
            } finally {
                waitingWriters--;
            }
            activeWriter = true;
            entered = true;
        } finally {
            if (!entered && !activeWriter && waitingWriters == 0) canRead.signalAll(); // gave up: free the readers
            monitor.unlock();
        }
    }

    @Override
    public void endWrite() {
        Locks.lockUninterruptibly(monitor);
        try {
            activeWriter = false;
            if (waitingWriters > 0) canWrite.signal(); // writers first ...
            else canRead.signalAll();                  // ... readers only if no writer waits
        } finally {
            monitor.unlock();
        }
    }
}
