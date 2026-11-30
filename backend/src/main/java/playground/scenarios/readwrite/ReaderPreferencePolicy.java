package playground.scenarios.readwrite;

import playground.core.SyncFactory;
import playground.core.TracedLock;
import playground.core.TracedSemaphore;

/**
 * "First readers-writers problem" (Silberschatz): readers have priority.
 *
 * <pre>
 *   reader:  lock(read-count-mutex); readCount++; if (readCount == 1) P(db); unlock
 *            ... read ...
 *            lock(read-count-mutex); readCount--; if (readCount == 0) V(db); unlock
 *   writer:  P(db) ... write ... V(db)
 * </pre>
 *
 * The FIRST reader in locks the database against writers, the LAST reader out unlocks it. As long as
 * there is always some reader inside, readCount never drops to 0, so the semaphore "db" is never
 * released and a waiting writer is passed over forever: writer STARVATION. Nothing here is unfair
 * per se, there is simply no rule that says "a waiting writer blocks new readers".
 */
final class ReaderPreferencePolicy implements AccessPolicy {
    private final TracedLock readCountMutex;
    private final TracedSemaphore db;
    private int readCount; // protected by readCountMutex

    ReaderPreferencePolicy(SyncFactory sync) {
        this.readCountMutex = sync.lock("read-count-mutex");
        this.db = sync.semaphore("db", 1, false);
    }

    @Override
    public void startRead() throws InterruptedException {
        readCountMutex.lock();
        try {
            readCount++;
            if (readCount == 1) {
                // First reader: compete with the writers for the database on behalf of all readers.
                // Later readers queue on the mutex meanwhile (they wait for the first one).
                try {
                    db.acquire();
                } catch (InterruptedException e) {
                    readCount--; // we never got in: keep the counter consistent
                    throw e;
                }
            }
        } finally {
            readCountMutex.unlock();
        }
    }

    @Override
    public void endRead() {
        Locks.lockUninterruptibly(readCountMutex);
        try {
            readCount--;
            if (readCount == 0) db.release(); // last reader out lets the writers in
        } finally {
            readCountMutex.unlock();
        }
    }

    @Override
    public void startWrite() throws InterruptedException {
        db.acquire(); // a writer needs the database all for itself
    }

    @Override
    public void endWrite() {
        db.release();
    }
}
