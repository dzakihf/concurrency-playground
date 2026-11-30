package playground.sync;

import playground.core.EventSink;
import playground.core.EventType;
import playground.core.ThreadState;
import playground.core.TracedCondition;

import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;

/**
 * Condition variable of a monitor (Bab 6): a thread holding the monitor lock can wait until another thread signals
 * that the state it waits for may have changed.
 *
 * <pre>
 *   await():   COND_WAIT{lock} → LOCK_RELEASED(lock) → STATE WAITING → … → COND_WAKE{lock} → LOCK_ACQUIRED(lock) → STATE RUNNING
 *   signal():  COND_SIGNAL{lock, all:false}      signalAll(): COND_SIGNAL{lock, all:true}
 * </pre>
 * The tail COND_WAKE → LOCK_ACQUIRED → STATE RUNNING is emitted in every case (signalled, timed out, spurious
 * wake-up or interrupted), because in every case the monitor has been re-acquired when await returns or throws.
 * One LOCK_RELEASED / LOCK_ACQUIRED pair is emitted even if the lock was held reentrantly: await releases and
 * restores all holds at once ({@code holdCount} in LOCK_ACQUIRED shows the restored count).
 */
final class DefaultTracedCondition implements TracedCondition {

    private final String name;
    private final DefaultTracedLock lock;
    private final Condition condition;
    private final EventSink sink;

    DefaultTracedCondition(String name, DefaultTracedLock lock) {
        this.name = java.util.Objects.requireNonNull(name, "name");
        this.lock = lock;
        this.condition = lock.mutex().newCondition();
        this.sink = lock.sink();
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public void await() throws InterruptedException {
        doAwait(false, 0);
    }

    @Override
    public boolean await(long timeoutMs) throws InterruptedException {
        return doAwait(true, timeoutMs);
    }

    private boolean doAwait(boolean timed, long timeoutMs) throws InterruptedException {
        requireHeld();
        // Like Condition.await(): an already interrupted thread throws at once, still holding the monitor.
        if (Thread.interrupted()) throw new InterruptedException();

        Map<String, Object> data = Map.of("lock", lock.name());
        sink.emit(EventType.COND_WAIT, name, data);
        int holds = lock.beforeConditionWait(); // emits LOCK_RELEASED
        sink.state(ThreadState.WAITING);
        boolean signalled = true;
        try {
            // Monitor wait: ATOMICALLY release the monitor lock and sleep until signalled, so a signal sent right
            // after we released cannot be lost. Before returning (even on interrupt) the lock is re-acquired.
            if (timed) {
                signalled = condition.await(timeoutMs, TimeUnit.MILLISECONDS);
            } else {
                condition.await();
            }
        } finally {
            // Here we own the monitor again, whatever happened.
            sink.emit(EventType.COND_WAKE, name, data);
            lock.afterConditionWait(holds); // emits LOCK_ACQUIRED
            sink.state(ThreadState.RUNNING);
        }
        return signalled;
    }

    @Override
    public void signal() {
        requireHeld();
        sink.emit(EventType.COND_SIGNAL, name, Map.of("lock", lock.name(), "all", false));
        // Signal: move ONE waiting thread from the condition queue to the lock queue. It runs only once it gets
        // the monitor, so it must re-check its predicate (Mesa semantics: signal-and-continue).
        condition.signal();
    }

    @Override
    public void signalAll() {
        requireHeld();
        sink.emit(EventType.COND_SIGNAL, name, Map.of("lock", lock.name(), "all", true));
        // Broadcast: every waiting thread competes for the monitor again.
        condition.signalAll();
    }

    private void requireHeld() {
        if (!lock.isHeldByCurrentThread()) {
            throw new IllegalMonitorStateException(
                    "condition '" + name + "' used without holding lock '" + lock.name() + "'");
        }
    }

    @Override
    public String toString() {
        return "TracedCondition[" + name + " of " + lock.name() + "]";
    }
}
