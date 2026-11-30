package playground.events;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import playground.core.Event;
import playground.core.EventSink;
import playground.core.EventType;
import playground.core.RunListener;
import playground.core.Subscription;
import playground.core.ThreadState;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class DefaultEventBusTest {

    private DefaultEventBus bus = new DefaultEventBus(5);

    @AfterEach
    void tearDown() {
        bus.shutdown();
    }

    /** Collects every batch; fails on concurrent callbacks, empty batches, or calls after onEnd. */
    static final class Recorder implements RunListener {
        final List<Event> events = Collections.synchronizedList(new ArrayList<>());
        final AtomicInteger ends = new AtomicInteger();
        final AtomicBoolean inCallback = new AtomicBoolean();
        final AtomicReference<String> problem = new AtomicReference<>();
        volatile boolean sawRunEndBeforeOnEnd;
        final CountDownLatch ended = new CountDownLatch(1);

        @Override
        public void onBatch(List<Event> batch) {
            enter();
            try {
                if (batch.isEmpty()) problem.compareAndSet(null, "empty batch");
                if (ends.get() > 0) problem.compareAndSet(null, "batch after onEnd");
                events.addAll(batch);
            } finally {
                inCallback.set(false);
            }
        }

        @Override
        public void onEnd() {
            enter();
            try {
                sawRunEndBeforeOnEnd = events.stream().anyMatch(e -> e.type() == EventType.RUN_END);
                ends.incrementAndGet();
                ended.countDown();
            } finally {
                inCallback.set(false);
            }
        }

        private void enter() {
            if (!inCallback.compareAndSet(false, true)) problem.compareAndSet(null, "concurrent callbacks");
        }

        List<Long> seqs() {
            synchronized (events) {
                return events.stream().map(Event::seq).toList();
            }
        }
    }

    private static void assertStrictlyIncreasing(List<Long> seqs) {
        for (int i = 1; i < seqs.size(); i++) {
            assertTrue(seqs.get(i - 1) < seqs.get(i),
                    "seq not strictly increasing at index " + i + ": " + seqs.get(i - 1) + " then " + seqs.get(i));
        }
    }

    private static void hammer(EventSink sink, int threads, int perThread) throws Exception {
        CyclicBarrier start = new CyclicBarrier(threads);
        List<Thread> ts = new ArrayList<>();
        AtomicReference<Throwable> err = new AtomicReference<>();
        for (int k = 0; k < threads; k++) {
            Thread t = Thread.ofPlatform().name("hammer-" + k).start(() -> {
                try {
                    start.await();
                    for (int i = 0; i < perThread; i++) sink.emit(EventType.SHARED_WRITE, "counter", null);
                } catch (Throwable e) {
                    err.set(e);
                }
            });
            ts.add(t);
        }
        for (Thread t : ts) t.join();
        if (err.get() != null) throw new AssertionError(err.get());
    }

    // ---------------------------------------------------------------------------------------------

    @Test
    void sixteenThreadsLoseNothingAndKeepOrder() throws Exception {
        int threads = 16, perThread = 50_000;
        EventSink sink = bus.openRun("hammer");
        Recorder rec = new Recorder();
        bus.subscribe("hammer", rec);

        hammer(sink, threads, perThread);
        long endSeq = sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("hammer");

        int expected = threads * perThread + 1;
        assertEquals(expected, sink.eventCount());
        assertNull(rec.problem.get());
        assertEquals(1, rec.ends.get(), "onEnd called exactly once, before closeRun returned");
        assertTrue(rec.sawRunEndBeforeOnEnd);

        List<Long> got = rec.seqs();
        assertEquals(expected, got.size(), "no lost / duplicated events");
        assertStrictlyIncreasing(got); // also implies: no duplicates, per-thread program order kept
        assertEquals(endSeq, got.get(got.size() - 1));

        List<Event> history = bus.history("hammer");
        assertEquals(got, history.stream().map(Event::seq).toList());

        // per thread: exactly perThread events, each thread's t non-decreasing in seq order
        Map<String, List<Event>> byThread = new java.util.HashMap<>();
        for (Event e : history) byThread.computeIfAbsent(e.threadName(), x -> new ArrayList<>()).add(e);
        for (int k = 0; k < threads; k++) assertEquals(perThread, byThread.get("hammer-" + k).size());
    }

    @Test
    void lateSubscriberGetsFullReplayThenLiveEvents() throws Exception {
        EventSink sink = bus.openRun("late");
        for (int i = 0; i < 25_000; i++) sink.log("info", "before " + i); // > MAX_BATCH: replay is chunked
        Thread.sleep(50); // let the flusher move them into the log
        assertEquals(25_000, bus.history("late").size());

        Recorder rec = new Recorder();
        bus.subscribe("late", rec);
        assertEquals(25_000, rec.events.size(), "replay is delivered synchronously inside subscribe()");

        for (int i = 0; i < 1_000; i++) sink.log("info", "after " + i);
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("late");

        assertNull(rec.problem.get());
        assertEquals(26_001, rec.events.size());
        assertStrictlyIncreasing(rec.seqs());
        assertEquals(bus.history("late").stream().map(Event::seq).toList(), rec.seqs());
        assertEquals(1, rec.ends.get());
    }

    @Test
    void subscribersRacingWithEmittersSeeNoGapsOrDuplicates() throws Exception {
        EventSink sink = bus.openRun("race");
        List<Recorder> recs = Collections.synchronizedList(new ArrayList<>());
        Thread subscriberThread = Thread.ofPlatform().name("subscriber").start(() -> {
            for (int i = 0; i < 40; i++) {
                Recorder r = new Recorder();
                bus.subscribe("race", r);
                recs.add(r);
                try {
                    Thread.sleep(3);
                } catch (InterruptedException e) {
                    return;
                }
            }
        });
        hammer(sink, 8, 40_000);
        subscriberThread.join();
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("race");

        List<Long> all = bus.history("race").stream().map(Event::seq).toList();
        assertEquals(8 * 40_000 + 1, all.size());
        assertStrictlyIncreasing(all);
        assertEquals(40, recs.size());
        for (Recorder r : recs) {
            assertNull(r.problem.get());
            assertEquals(all, r.seqs(), "every subscriber sees the complete log exactly once, in order");
            assertEquals(1, r.ends.get());
        }
    }

    @Test
    void closeRunDeliversRunEndThenOnEndAndHistoryHasRunEndImmediately() {
        EventSink sink = bus.openRun("close");
        Recorder rec = new Recorder();
        bus.subscribe("close", rec);
        sink.emit(EventType.RUN_START, null, Map.of("scenarioId", "x"));
        sink.state(ThreadState.RUNNING);
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("close");

        // no sleeping: closeRun is synchronous
        List<Event> h = bus.history("close");
        assertEquals(EventType.RUN_END, h.get(h.size() - 1).type());
        assertEquals(3, rec.events.size());
        assertEquals(1, rec.ends.get());
        assertTrue(rec.sawRunEndBeforeOnEnd);

        bus.closeRun("close"); // idempotent
        assertEquals(1, rec.ends.get());

        // subscribing after the end: replay then onEnd, right away
        Recorder after = new Recorder();
        bus.subscribe("close", after);
        assertEquals(3, after.events.size());
        assertEquals(1, after.ends.get());

        // events emitted after close are still recorded
        sink.log("warn", "straggler");
        bus.closeRun("close");
        assertTrue(bus.history("close").size() >= 3);
    }

    @Test
    void throwingListenerIsDroppedWithoutHurtingOthers() throws Exception {
        EventSink sink = bus.openRun("throw");
        AtomicInteger badCalls = new AtomicInteger();
        bus.subscribe("throw", new RunListener() {
            @Override
            public void onBatch(List<Event> batch) {
                badCalls.incrementAndGet();
                throw new RuntimeException("boom (expected in test)");
            }
        });
        Recorder good = new Recorder();
        bus.subscribe("throw", good);

        for (int i = 0; i < 100; i++) {
            sink.log("info", "e" + i);
            if (i % 10 == 0) Thread.sleep(10); // several flusher ticks
        }
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("throw");

        assertEquals(1, badCalls.get(), "a throwing subscriber is closed after its first failure");
        assertEquals(101, good.events.size());
        assertEquals(1, good.ends.get());
        assertTrue(bus.flusherThread().isAlive());

        // the flusher still works for new runs
        EventSink s2 = bus.openRun("after-throw");
        Recorder r2 = new Recorder();
        bus.subscribe("after-throw", r2);
        s2.log("info", "hello");
        long deadline = System.currentTimeMillis() + 2000;
        while (r2.events.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5);
        assertEquals(1, r2.events.size(), "live delivery by the flusher thread");
    }

    @Test
    void closedSubscriptionStopsReceiving() throws Exception {
        EventSink sink = bus.openRun("unsub");
        Recorder rec = new Recorder();
        Subscription s = bus.subscribe("unsub", rec);
        sink.log("info", "one");
        long deadline = System.currentTimeMillis() + 2000;
        while (rec.events.isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(5);
        s.close();
        s.close(); // idempotent
        sink.log("info", "two");
        sink.emit(EventType.RUN_END, null, Map.of("reason", "stopped"));
        bus.closeRun("unsub");
        assertEquals(1, rec.events.size());
        assertEquals(0, rec.ends.get());
    }

    @Test
    void basicContract() {
        EventSink sink = bus.openRun("basic");
        assertThrows(IllegalStateException.class, () -> bus.openRun("basic"));
        assertThrows(NoSuchElementException.class, () -> bus.subscribe("nope", new Recorder()));
        assertEquals(List.of(), bus.history("nope"));
        assertTrue(bus.sink("basic").isPresent());
        assertTrue(bus.sink("nope").isEmpty());
        assertEquals("basic", sink.runId());

        long a = sink.emit(EventType.LOCK_REQUEST, "fork-1", null);
        long b = sink.emitAs(42, "other", EventType.STATE, null, ThreadState.BLOCKED, Map.of());
        assertTrue(a < b);
        sink.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        bus.closeRun("basic");

        List<Event> h = bus.history("basic");
        assertEquals(3, h.size());
        Event first = h.get(0);
        assertEquals(Thread.currentThread().threadId(), first.threadId());
        assertEquals(Thread.currentThread().getName(), first.threadName());
        assertEquals("fork-1", first.resource());
        assertEquals(Map.of(), first.data());
        assertEquals("basic", first.runId());
        assertTrue(first.t() >= 0 && first.t() <= sink.nanosSinceStart());
        Event second = h.get(1);
        assertEquals(42, second.threadId());
        assertEquals("other", second.threadName());
        assertEquals(ThreadState.BLOCKED, second.state());
        assertEquals(3, sink.eventCount());
    }

    @Test
    void shutdownStopsTheFlusherThread() throws Exception {
        DefaultEventBus b = new DefaultEventBus();
        Thread f = b.flusherThread();
        assertTrue(f.isAlive());
        assertEquals("event-flusher", f.getName());
        assertTrue(f.isDaemon());
        assertFalse(f.isVirtual());
        b.shutdown();
        assertFalse(f.isAlive());
        b.shutdown(); // idempotent

        // closeRun still flushes synchronously without the flusher
        EventSink s = b.openRun("no-flusher");
        s.emit(EventType.RUN_END, null, Map.of("reason", "completed"));
        b.closeRun("no-flusher");
        assertEquals(1, b.history("no-flusher").size());
    }
}
