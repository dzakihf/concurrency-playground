package playground.core;

import java.util.List;

/**
 * Point-in-time view of one traced lock, read by the deadlock detector.
 *
 * @param resource    lock name
 * @param ownerId     owner thread id or -1 if free
 * @param ownerName   owner thread name or null
 * @param holdCount   reentrant hold count of the owner (0 if free)
 * @param waiters     threads currently blocked in lock()/tryLock() on this lock (not condition waiters)
 */
public record LockInfo(String resource, long ownerId, String ownerName, int holdCount, List<ThreadRef> waiters) {

    /** A thread identity. */
    public record ThreadRef(long id, String name) {
    }
}
