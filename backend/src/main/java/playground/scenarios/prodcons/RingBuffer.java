package playground.scenarios.prodcons;

import java.util.ArrayList;
import java.util.List;

/**
 * The bounded buffer shared by producers and consumers: a circular array of B slots.
 *
 * <p>The index/count fields are {@code volatile} only so that a thread spinning on {@link #count} (busy
 * waiting) always sees fresh values. Volatile gives VISIBILITY, not ATOMICITY: {@code count = count + 1}
 * is still read-then-write and can lose updates. Protecting the compound operations is the job of the
 * synchronization mode (or, in UNSAFE mode, nobody does it, which is the point of the demo).
 */
final class RingBuffer {
    final int capacity;
    final Integer[] slots;
    volatile int in;      // next slot to write
    volatile int out;     // next slot to read
    volatile int count;   // how many items the producers/consumers THINK are inside

    RingBuffer(int capacity) {
        this.capacity = capacity;
        this.slots = new Integer[capacity];
    }

    /** Correct put; the caller must hold the mutex / monitor. */
    void put(int item) {
        slots[in] = item;
        in = (in + 1) % capacity;
        count = count + 1;
    }

    /** Correct take; the caller must hold the mutex / monitor. */
    int take() {
        int item = slots[out];
        slots[out] = null;
        out = (out + 1) % capacity;
        count = count - 1;
        return item;
    }

    /** Copy of the slots for METRIC (null = empty slot). */
    List<Integer> snapshot() {
        List<Integer> copy = new ArrayList<>(capacity);
        for (int i = 0; i < capacity; i++) copy.add(slots[i]);
        return copy;
    }
}
