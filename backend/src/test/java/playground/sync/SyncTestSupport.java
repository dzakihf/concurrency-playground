package playground.sync;

import playground.core.Event;
import playground.core.EventSink;
import playground.core.LockInfo;
import playground.core.SyncFactory;
import playground.stub.StubEventBus;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.fail;

/** Shared helpers: a fresh run on the stub bus and compact event descriptions for exact sequence assertions. */
final class SyncTestSupport {

    private static int runCounter;

    final StubEventBus bus = new StubEventBus();
    final String runId;
    final EventSink sink;
    final SyncFactory sync;

    SyncTestSupport() {
        synchronized (SyncTestSupport.class) {
            runId = "sync-test-" + (++runCounter);
        }
        sink = bus.openRun(runId);
        sync = new DefaultSyncProvider().create(sink);
    }

    List<Event> events() {
        return bus.history(runId);
    }

    /** Events about one thread, described as e.g. "LOCK_ACQUIRED m {holdCount=1}" or "STATE BLOCKED". */
    List<String> eventsOf(Thread t) {
        return eventsOf(t.threadId());
    }

    List<String> eventsOf(long threadId) {
        List<String> out = new ArrayList<>();
        for (Event e : events()) {
            if (e.threadId() == threadId) out.add(describe(e));
        }
        return out;
    }

    static String describe(Event e) {
        StringBuilder sb = new StringBuilder(e.type().name());
        if (e.resource() != null) sb.append(' ').append(e.resource());
        if (e.state() != null) sb.append(' ').append(e.state());
        if (!e.data().isEmpty()) sb.append(' ').append(new TreeMap<>(e.data()));
        return sb.toString();
    }

    Event first(Thread t, String description) {
        for (Event e : events()) {
            if (e.threadId() == t.threadId() && describe(e).equals(description)) return e;
        }
        fail("no event '" + description + "' for " + t.getName() + " in " + eventsOf(t));
        return null;
    }

    LockInfo info(String resource) {
        return sync.registry().snapshot().stream()
                .filter(i -> i.resource().equals(resource))
                .findFirst()
                .orElseThrow();
    }

    static boolean hasWaiter(LockInfo info, Thread t) {
        return info.waiters().stream().anyMatch(w -> w.id() == t.threadId());
    }

    static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) fail("timed out waiting for: " + what);
            try {
                Thread.sleep(2);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("interrupted");
            }
        }
    }

    /** Waits until the thread is parked (it really sleeps inside the primitive, not just listed). */
    static void awaitParked(Thread t) {
        await(t.getName() + " parked", () -> {
            Thread.State s = t.getState();
            return s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING;
        });
    }

    /** A platform thread whose body may throw; the failure is rethrown by {@link Worker#join()}. */
    static final class Worker {
        final Thread thread;
        final AtomicReference<Throwable> failure = new AtomicReference<>();

        Worker(String name, ThrowingRunnable body) {
            thread = new Thread(() -> {
                try {
                    body.run();
                } catch (Throwable e) {
                    failure.set(e);
                }
            }, name);
        }

        Worker start() {
            thread.start();
            return this;
        }

        void join() throws Exception {
            thread.join(TimeUnit.SECONDS.toMillis(5));
            if (thread.isAlive()) fail(thread.getName() + " did not finish");
            Throwable f = failure.get();
            if (f instanceof Exception ex) throw ex;
            if (f instanceof Error err) throw err;
        }
    }

    @FunctionalInterface
    interface ThrowingRunnable {
        void run() throws Exception;
    }
}
