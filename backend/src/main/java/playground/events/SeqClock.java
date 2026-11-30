package playground.events;

import java.lang.ref.WeakReference;
import java.util.Iterator;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The process-wide sequence counter plus the bookkeeping needed for a <b>watermark</b>.
 *
 * <h2>Why a watermark?</h2>
 * Taking a seq number and putting the event into a queue are two separate steps. A thread can take
 * seq 41, get descheduled by the OS, and only enqueue it after another thread already enqueued seq 42.
 * If the flusher delivered 42 right away, 41 would arrive later, out of order.
 *
 * <p>So every emitting thread owns a small {@link Slot}. Before it takes a seq it publishes a lower
 * bound of the seq it is about to take ({@code low}); after its event is enqueued it clears the slot.
 * The flusher computes
 * <pre>  watermark = min( SEQ now , min over busy slots (low - 1) )</pre>
 * and only delivers events with {@code seq <= watermark}: every such event is guaranteed to be in a
 * queue already. No locks are involved; the volatile writes/reads give the needed happens-before:
 * <pre>
 *   emitter:  slot.low = SEQ+1  →  seq = SEQ.incrementAndGet()  →  queue.offer(e)  →  slot.low = IDLE
 *   flusher:  w = SEQ.get()     →  read every slot.low           →  drain queues
 * </pre>
 * If the flusher's {@code SEQ.get()} saw seq s, the emitter's {@code low} write happened before it,
 * so the flusher either sees that {@code low} (and stays below s) or sees IDLE, which is written only
 * after the event was enqueued.
 */
final class SeqClock {

    /** One AtomicLong for the whole process (contract: seq is global and monotonic). */
    static final AtomicLong SEQ = new AtomicLong();

    /** Marker meaning "this thread is not emitting right now". */
    static final long IDLE = Long.MAX_VALUE;

    /** Per-thread publication slot. Written only by its own thread, read by flushers. */
    static final class Slot {
        final WeakReference<Thread> owner;
        volatile long low = IDLE;

        Slot(Thread owner) {
            this.owner = new WeakReference<>(owner);
        }

        boolean ownerDead() {
            Thread t = owner.get();
            return t == null || !t.isAlive();
        }
    }

    /** All slots ever created (dead threads' slots are pruned by {@link #watermark()}). */
    private static final ConcurrentLinkedQueue<Slot> SLOTS = new ConcurrentLinkedQueue<>();

    /**
     * Each thread gets its own slot on its first emit. ThreadLocal = no sharing, no contention:
     * the hot path touches only the thread's own memory plus the one AtomicLong.
     */
    private static final ThreadLocal<Slot> MY_SLOT = ThreadLocal.withInitial(() -> {
        Slot s = new Slot(Thread.currentThread());
        SLOTS.add(s); // published before this thread ever takes a seq
        return s;
    });

    private SeqClock() {
    }

    static Slot mySlot() {
        return MY_SLOT.get();
    }

    /**
     * Highest seq such that every event with a smaller or equal seq has already been enqueued.
     * Lock-free; called by flushers only (it iterates all slots, which is not hot-path cheap).
     */
    static long watermark() {
        long w = SEQ.get(); // read FIRST: anything taken after this is > w anyway
        for (Iterator<Slot> it = SLOTS.iterator(); it.hasNext(); ) {
            Slot s = it.next();
            long low = s.low;
            if (low == IDLE) {
                if (s.ownerDead()) it.remove(); // housekeeping: threads of finished runs
            } else if (!s.ownerDead()) {
                // That thread is between "publish low" and "enqueued": it may hold seq >= low.
                w = Math.min(w, low - 1);
            }
        }
        return w;
    }
}
