package playground.stub;

import playground.core.*;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Minimal but functional traced primitives, used until A2's real ones exist.
 * Emits the main events of the contract; waiter tracking is best effort.
 */
public class StubSyncProvider implements SyncProvider {

    @Override
    public SyncFactory create(EventSink sink) {
        return new Factory(sink);
    }

    static final class Factory implements SyncFactory {
        final EventSink sink;
        final Registry registry = new Registry();

        Factory(EventSink sink) {
            this.sink = sink;
        }

        @Override public TracedLock lock(String name, boolean fair) {
            Lock l = new Lock(name, fair, sink);
            registry.register(l);
            return l;
        }

        @Override public TracedSemaphore semaphore(String name, int permits, boolean fair) {
            return new Sem(name, permits, fair, sink);
        }

        @Override public TracedSharedInt sharedInt(String name, int initialValue) {
            return new SharedInt(name, initialValue, sink);
        }

        @Override public LockRegistry registry() { return registry; }
    }

    static final class Registry implements LockRegistry {
        final Map<String, Lock> locks = new ConcurrentHashMap<>();

        @Override public void register(TracedLock lock) { locks.put(lock.name(), (Lock) lock); }

        @Override public List<LockInfo> snapshot() {
            List<LockInfo> out = new ArrayList<>();
            for (Lock l : locks.values()) {
                Thread o = l.owner;
                out.add(new LockInfo(l.name, o == null ? -1 : o.threadId(), o == null ? null : o.getName(),
                        o == null ? 0 : l.lock.getHoldCount(), List.copyOf(l.waiters)));
            }
            return out;
        }

        @Override public Optional<TracedLock> find(String resource) { return Optional.ofNullable(locks.get(resource)); }

        @Override public List<String> heldBy(long threadId) {
            List<String> out = new ArrayList<>();
            for (Lock l : locks.values()) {
                Thread o = l.owner;
                if (o != null && o.threadId() == threadId) out.add(l.name);
            }
            return out;
        }

        @Override public List<String> releaseAllHeldByCurrentThread() {
            List<String> out = new ArrayList<>();
            for (Lock l : locks.values()) {
                while (l.isHeldByCurrentThread()) {
                    l.unlock();
                    if (!out.contains(l.name)) out.add(l.name);
                }
            }
            return out;
        }
    }

    static final class Lock implements TracedLock {
        final String name;
        final ReentrantLock lock;
        final EventSink sink;
        final List<LockInfo.ThreadRef> waiters = new CopyOnWriteArrayList<>();
        volatile Thread owner;

        Lock(String name, boolean fair, EventSink sink) {
            this.name = name;
            this.lock = new ReentrantLock(fair);
            this.sink = sink;
        }

        @Override public String name() { return name; }

        @Override public void lock() throws InterruptedException {
            sink.emit(EventType.LOCK_REQUEST, name, null);
            if (lock.tryLock()) {
                acquired();
                return;
            }
            Thread me = Thread.currentThread();
            LockInfo.ThreadRef ref = new LockInfo.ThreadRef(me.threadId(), me.getName());
            waiters.add(ref);
            sink.state(ThreadState.BLOCKED);
            try {
                lock.lockInterruptibly();
            } finally {
                waiters.remove(ref);
            }
            acquired();
            sink.state(ThreadState.RUNNING);
        }

        private void acquired() {
            owner = Thread.currentThread();
            sink.emit(EventType.LOCK_ACQUIRED, name, Map.of("holdCount", lock.getHoldCount()));
        }

        @Override public boolean tryLock(long timeoutMs) throws InterruptedException {
            sink.emit(EventType.LOCK_REQUEST, name, null);
            if (lock.tryLock(timeoutMs, TimeUnit.MILLISECONDS)) {
                acquired();
                return true;
            }
            sink.emitAs(Thread.currentThread().threadId(), Thread.currentThread().getName(), EventType.LOG, name, null,
                    Map.of("level", "info", "message", "tryLock timeout"));
            return false;
        }

        @Override public void unlock() {
            if (lock.getHoldCount() == 1) owner = null;
            lock.unlock();
            sink.emit(EventType.LOCK_RELEASED, name, null);
        }

        @Override public boolean isHeldByCurrentThread() { return lock.isHeldByCurrentThread(); }

        @Override public long ownerThreadId() {
            Thread o = owner;
            return o == null ? -1 : o.threadId();
        }

        @Override public TracedCondition newCondition(String condName) {
            Condition c = lock.newCondition();
            Lock self = this;
            return new TracedCondition() {
                @Override public String name() { return condName; }

                @Override public void await() throws InterruptedException {
                    await(0);
                }

                @Override public boolean await(long timeoutMs) throws InterruptedException {
                    sink.emit(EventType.COND_WAIT, condName, Map.of("lock", name));
                    owner = null;
                    sink.emit(EventType.LOCK_RELEASED, name, null);
                    sink.state(ThreadState.WAITING);
                    boolean ok = true;
                    try {
                        if (timeoutMs <= 0) c.await();
                        else ok = c.await(timeoutMs, TimeUnit.MILLISECONDS);
                    } finally {
                        owner = Thread.currentThread();
                        sink.emit(EventType.COND_WAKE, condName, Map.of("lock", name));
                        sink.emit(EventType.LOCK_ACQUIRED, name, Map.of("holdCount", self.lock.getHoldCount()));
                        sink.state(ThreadState.RUNNING);
                    }
                    return ok;
                }

                @Override public void signal() {
                    sink.emit(EventType.COND_SIGNAL, condName, Map.of("all", false, "lock", name));
                    c.signal();
                }

                @Override public void signalAll() {
                    sink.emit(EventType.COND_SIGNAL, condName, Map.of("all", true, "lock", name));
                    c.signalAll();
                }
            };
        }
    }

    static final class Sem implements TracedSemaphore {
        final String name;
        final Semaphore sem;
        final EventSink sink;

        Sem(String name, int permits, boolean fair, EventSink sink) {
            this.name = name;
            this.sem = new Semaphore(permits, fair);
            this.sink = sink;
        }

        @Override public String name() { return name; }

        @Override public void acquire() throws InterruptedException {
            sink.emit(EventType.SEM_WAIT, name, Map.of("permits", sem.availablePermits()));
            if (sem.tryAcquire()) {
                sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", sem.availablePermits()));
                return;
            }
            sink.state(ThreadState.BLOCKED);
            try {
                sem.acquire();
            } finally {
                sink.state(ThreadState.RUNNING);
            }
            sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", sem.availablePermits()));
        }

        @Override public boolean tryAcquire() {
            int before = sem.availablePermits();
            if (!sem.tryAcquire()) return false;
            sink.emit(EventType.SEM_WAIT, name, Map.of("permits", before));
            sink.emit(EventType.SEM_ACQUIRED, name, Map.of("permits", sem.availablePermits()));
            return true;
        }

        @Override public void release() {
            sem.release();
            sink.emit(EventType.SEM_RELEASE, name, Map.of("permits", sem.availablePermits()));
        }

        @Override public int availablePermits() { return sem.availablePermits(); }
    }

    static final class SharedInt implements TracedSharedInt {
        final String name;
        final EventSink sink;
        int value; // deliberately plain: races must be possible

        SharedInt(String name, int value, EventSink sink) {
            this.name = name;
            this.value = value;
            this.sink = sink;
        }

        @Override public String name() { return name; }

        @Override public int read() {
            int v = value;
            sink.emit(EventType.SHARED_READ, name, Map.of("value", v));
            return v;
        }

        @Override public void write(int v) {
            value = v;
            sink.emit(EventType.SHARED_WRITE, name, Map.of("value", v));
        }

        @Override public int readSilently() { return value; }

        @Override public void writeSilently(int v) { value = v; }
    }
}
