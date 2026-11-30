package playground.scenarios.prodcons;

import playground.core.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Producer-Consumer (bounded buffer) demo, Bab 6.
 *
 * <p>P producers put items into a buffer of B slots, C consumers take them out. Two rules:
 * a producer must wait while the buffer is FULL, a consumer must wait while it is EMPTY, and the buffer
 * itself is a critical section. Modes:
 * <ul>
 *   <li>UNSAFE: no synchronization. Check-then-act races overwrite items (lost) and let two consumers
 *       take the same item (duplicate).</li>
 *   <li>BUSY_WAIT: correct but wasteful; waiting threads spin on the condition and burn CPU.</li>
 *   <li>SEMAPHORE: counting semaphores empty-slots(B), full-slots(0) and a mutex (classic textbook).</li>
 *   <li>MONITOR: one lock with condition variables not-full / not-empty (Java's wait/signal).</li>
 * </ul>
 *
 * <p>Termination: the safe modes know exactly how many items will exist, so each consumer first CLAIMS
 * one of the remaining items and then waits for it; nobody waits forever. UNSAFE cannot do that (items
 * may be lost), so consumers there give up when all producers are finished and the buffer looks empty.
 * Every run also ends at {@code durationSec}.
 */
public class ProducerConsumerScenario implements Scenario {

    private static final String BUFFER = "buffer";
    /** UNSAFE: how long a thread dawdles between "look" and "act", making the race window real. */
    private static final long UNSAFE_WINDOW_MS = 5;
    private static final long METRIC_MIN_GAP_NANOS = 20_000_000L;   // at most one buffer METRIC per 20 ms
    private static final long POLL_MS = 50;

    @Override
    public ScenarioInfo info() {
        return new ScenarioInfo(
                "producer-consumer",
                "Producer-Consumer",
                "Producers and consumers share a bounded buffer. Without synchronization items are lost or "
                        + "consumed twice; semaphores or a monitor make it correct.",
                List.of("Bab 6"),
                List.of(
                        ParamSchema.enumParam("mode", "Mode",
                                List.of("UNSAFE", "BUSY_WAIT", "SEMAPHORE", "MONITOR"), "SEMAPHORE"),
                        ParamSchema.intParam("producers", "Producers", 1, 8, 2),
                        ParamSchema.intParam("consumers", "Consumers", 1, 8, 2),
                        ParamSchema.intParam("bufferSize", "Buffer size", 1, 16, 5),
                        ParamSchema.intParam("itemsPerProducer", "Items per producer", 1, 1000, 30),
                        ParamSchema.intParam("produceMs", "Produce time (ms)", 0, 2000, 100),
                        ParamSchema.intParam("consumeMs", "Consume time (ms)", 0, 2000, 150),
                        ParamSchema.durationParam(60)));
    }

    @Override
    public void run(ScenarioContext ctx) throws InterruptedException {
        Run run = new Run(ctx);
        for (int i = 0; i < run.producers; i++) {
            int index = i;
            ctx.newThread("producer-" + i, () -> run.producerLoop(index)).start();
        }
        for (int i = 0; i < run.consumers; i++) {
            int index = i;
            ctx.newThread("consumer-" + i, () -> run.consumerLoop(index)).start();
        }

        boolean completed;
        try {
            completed = run.waitForWorkersOrDuration();
        } catch (InterruptedException e) {
            ctx.requestStop();
            ctx.joinWorkers();
            run.emitFinal(false);
            throw e;
        }
        ctx.joinWorkers();
        run.emitFinal(completed);
    }

    /** All state of one run. */
    private static final class Run {
        final ScenarioContext ctx;
        final String mode;
        final int producers;
        final int consumers;
        final int itemsPerProducer;
        final int produceMs;
        final int consumeMs;
        final long durationMs;
        final RingBuffer buffer;
        final ItemLedger ledger = new ItemLedger();

        final AtomicInteger producersDone = new AtomicInteger();
        /** Safe modes: items not yet claimed by a consumer. */
        final AtomicInteger unclaimed;
        final AtomicLong totalSpins = new AtomicLong();
        final AtomicLong lastMetricNanos = new AtomicLong();

        // SEMAPHORE mode
        TracedSemaphore emptySlots;     // counts free slots, starts at B
        TracedSemaphore fullSlots;      // counts filled slots, starts at 0
        TracedLock mutex;               // also used by BUSY_WAIT
        // MONITOR mode
        TracedLock monitor;
        TracedCondition notFull;
        TracedCondition notEmpty;

        Run(ScenarioContext ctx) {
            this.ctx = ctx;
            mode = ctx.enumParam("mode");
            producers = ctx.intParam("producers");
            consumers = ctx.intParam("consumers");
            itemsPerProducer = ctx.intParam("itemsPerProducer");
            produceMs = ctx.intParam("produceMs");
            consumeMs = ctx.intParam("consumeMs");
            durationMs = ctx.intParam("durationSec") * 1000L;
            buffer = new RingBuffer(ctx.intParam("bufferSize"));
            unclaimed = new AtomicInteger(producers * itemsPerProducer);

            SyncFactory sync = ctx.sync();
            switch (mode) {
                case "SEMAPHORE" -> {
                    emptySlots = sync.semaphore("empty-slots", buffer.capacity, false);
                    fullSlots = sync.semaphore("full-slots", 0, false);
                    mutex = sync.lock("mutex");
                }
                case "BUSY_WAIT" -> mutex = sync.lock("mutex");
                case "MONITOR" -> {
                    monitor = sync.lock("monitor");
                    notFull = monitor.newCondition("not-full");
                    notEmpty = monitor.newCondition("not-empty");
                }
                default -> { /* UNSAFE: no synchronization objects at all */ }
            }
        }

        // -------------------------------------------------------------- controller

        /** @return true if all workers finished by themselves, false if stopped / time ran out */
        boolean waitForWorkersOrDuration() throws InterruptedException {
            long deadline = System.nanoTime() + durationMs * 1_000_000L;
            List<Thread> workers = new ArrayList<>(ctx.workers());
            while (workers.stream().anyMatch(Thread::isAlive)) {
                if (System.nanoTime() - deadline >= 0) {
                    ctx.requestStop();
                    return false;
                }
                if (ctx.awaitStop(POLL_MS)) return false;
            }
            return true;
        }

        void emitFinal(boolean completedNaturally) {
            emitMetric(true, completedNaturally);
            ctx.events().log("info", "produced=" + ledger.producedCount() + " consumed=" + ledger.consumedCount()
                    + " duplicates=" + ledger.duplicates().size()
                    + (mode.equals("BUSY_WAIT") ? " spins=" + totalSpins.get() : ""));
        }

        // -------------------------------------------------------------- metrics

        /** After every buffer change; skipped when the previous METRIC was less than 20 ms ago. */
        void publishBufferChange() {
            long now = System.nanoTime();
            long last = lastMetricNanos.get();
            if (now - last < METRIC_MIN_GAP_NANOS || !lastMetricNanos.compareAndSet(last, now)) return;
            emitMetric(false, false);
        }

        /**
         * @param strandedCountsAsLost final metric of a run that ended by itself: items still in the buffer
         *                             will never be consumed, so they count as lost
         */
        void emitMetric(boolean isFinal, boolean strandedCountsAsLost) {
            // Snapshot order matters: produced ids first, then slots, then the "consumed?" test.
            List<Integer> producedIds = ledger.producedSnapshot();
            List<Integer> slots = buffer.snapshot();
            List<Integer> lost = ledger.lost(producedIds, strandedCountsAsLost ? List.of() : slots);
            ctx.events().metric(Map.of(
                    "kind", "buffer",
                    "mode", mode,
                    "capacity", buffer.capacity,
                    "slots", slots,
                    "produced", producedIds.size(),
                    "consumed", ledger.consumedCount(),
                    "duplicates", ledger.duplicates(),
                    "lost", lost,
                    "final", isFinal));
        }

        // -------------------------------------------------------------- producers

        void producerLoop(int index) throws InterruptedException {
            try {
                for (int n = 0; n < itemsPerProducer && !ctx.isStopping(); n++) {
                    int item = ledger.newItemId();
                    ctx.sleep(produceMs);                 // "making" the item: outside any critical section
                    switch (mode) {
                        case "UNSAFE" -> putUnsafe(item);
                        case "BUSY_WAIT" -> putBusyWait(item);
                        case "SEMAPHORE" -> putWithSemaphores(item);
                        default -> putWithMonitor(item);
                    }
                    ctx.recordAction();
                }
            } finally {
                producersDone.incrementAndGet();
            }
        }

        /**
         * UNSAFE put: classic check-then-act. We read the shared index and count, get "descheduled" for a
         * few ms (ctx.delay), then act on what we saw earlier. Two producers can read the same {@code in}
         * and write into the same slot: the first item is overwritten = LOST.
         */
        void putUnsafe(int item) throws InterruptedException {
            while (buffer.count >= buffer.capacity) ctx.delay(1);   // "wait" until there looks to be room
            int slot = buffer.in;                    // look ...
            int countSeen = buffer.count;
            ctx.delay(UNSAFE_WINDOW_MS);             // ... the race window ...
            buffer.slots[slot] = item;               // ... act on stale information
            buffer.in = (slot + 1) % buffer.capacity;
            buffer.count = countSeen + 1;            // lost update on the count as well
            ledger.markProduced(item);
            publishBufferChange();
        }

        /**
         * BUSY_WAIT put: spin until the buffer looks non-full. Correct, but the thread stays RUNNING and
         * burns a whole CPU doing nothing useful. The mutex is only taken when the condition looks true
         * (and re-checked inside), which also keeps the event volume low.
         */
        void putBusyWait(int item) throws InterruptedException {
            long spins = 0;
            try {
                while (true) {
                    if (ctx.isStopping()) throw new InterruptedException("stopping");
                    if (buffer.count < buffer.capacity) {          // unlocked peek
                        mutex.lock();
                        try {
                            if (buffer.count < buffer.capacity) {  // check again: someone may have been faster
                                buffer.put(item);
                                ledger.markProduced(item);
                                publishBufferChange();
                                return;
                            }
                        } finally {
                            mutex.unlock();
                        }
                    }
                    spins++;
                    Thread.onSpinWait();
                    if ((spins & 255) == 0) Thread.yield();        // be fair on machines with few cores
                }
            } finally {
                totalSpins.addAndGet(spins);
            }
        }

        /**
         * SEMAPHORE put (textbook): P(empty-slots) waits for a free slot, the mutex protects the buffer,
         * V(full-slots) announces one more item. The semaphores do the counting, so no check is needed.
         */
        void putWithSemaphores(int item) throws InterruptedException {
            emptySlots.acquire();                    // P(empty): blocks while the buffer is full
            mutex.lock();                            // enter critical section
            try {
                buffer.put(item);
                ledger.markProduced(item);
                publishBufferChange();
            } finally {
                mutex.unlock();                      // leave critical section
            }
            fullSlots.release();                     // V(full): wake one waiting consumer
        }

        /** MONITOR put: wait on "not-full" inside a while loop (re-check after every wake-up). */
        void putWithMonitor(int item) throws InterruptedException {
            monitor.lock();
            try {
                while (buffer.count == buffer.capacity) {
                    notFull.await();                 // releases the monitor while waiting
                }
                buffer.put(item);
                ledger.markProduced(item);
                publishBufferChange();
                notEmpty.signal();                   // a consumer may proceed now
            } finally {
                monitor.unlock();
            }
        }

        // -------------------------------------------------------------- consumers

        void consumerLoop(int index) throws InterruptedException {
            if (mode.equals("UNSAFE")) {
                consumeUntilProducersDoneUnsafe();
                return;
            }
            // Claim an item first: exactly as many take() calls happen as items will ever be produced.
            while (!ctx.isStopping() && unclaimed.getAndDecrement() > 0) {
                switch (mode) {
                    case "BUSY_WAIT" -> takeBusyWait();
                    case "SEMAPHORE" -> takeWithSemaphores();
                    default -> takeWithMonitor();
                }
                ctx.sleep(consumeMs);                 // "using" the item: outside any critical section
                ctx.recordAction();
            }
        }

        void consumeUntilProducersDoneUnsafe() throws InterruptedException {
            while (!ctx.isStopping()) {
                if (buffer.count <= 0) {
                    if (producersDone.get() == producers) return;   // nothing (more) to wait for
                    ctx.delay(1);
                    continue;
                }
                takeUnsafe();
                ctx.sleep(consumeMs);
                ctx.recordAction();
            }
        }

        /**
         * UNSAFE take: look at the slot, dawdle, then empty it. A second consumer looking in the window
         * sees the SAME item: it is consumed twice = DUPLICATE. Stale count updates can also make
         * consumers read empty slots, or leave items stranded.
         */
        void takeUnsafe() throws InterruptedException {
            int slot = buffer.out;                   // look ...
            int countSeen = buffer.count;
            Integer item = buffer.slots[slot];
            ctx.delay(UNSAFE_WINDOW_MS);             // ... the race window ...
            if (item != null) ledger.markConsumed(item);
            buffer.slots[slot] = null;               // ... act on stale information
            buffer.out = (slot + 1) % buffer.capacity;
            buffer.count = countSeen - 1;
            publishBufferChange();
        }

        /** BUSY_WAIT take: mirror image of putBusyWait (spin while the buffer looks empty). */
        void takeBusyWait() throws InterruptedException {
            long spins = 0;
            try {
                while (true) {
                    if (ctx.isStopping()) throw new InterruptedException("stopping");
                    if (buffer.count > 0) {                        // unlocked peek
                        mutex.lock();
                        try {
                            if (buffer.count > 0) {
                                ledger.markConsumed(buffer.take());
                                publishBufferChange();
                                return;
                            }
                        } finally {
                            mutex.unlock();
                        }
                    }
                    spins++;
                    Thread.onSpinWait();
                    if ((spins & 255) == 0) Thread.yield();
                }
            } finally {
                totalSpins.addAndGet(spins);
            }
        }

        /** SEMAPHORE take: P(full-slots) waits for an item, V(empty-slots) frees the slot afterwards. */
        void takeWithSemaphores() throws InterruptedException {
            fullSlots.acquire();                     // P(full): blocks while the buffer is empty
            mutex.lock();
            try {
                ledger.markConsumed(buffer.take());
                publishBufferChange();
            } finally {
                mutex.unlock();
            }
            emptySlots.release();                    // V(empty): wake one waiting producer
        }

        /** MONITOR take: wait on "not-empty" in a while loop, then signal "not-full". */
        void takeWithMonitor() throws InterruptedException {
            monitor.lock();
            try {
                while (buffer.count == 0) {
                    notEmpty.await();
                }
                ledger.markConsumed(buffer.take());
                publishBufferChange();
                notFull.signal();
            } finally {
                monitor.unlock();
            }
        }
    }
}
