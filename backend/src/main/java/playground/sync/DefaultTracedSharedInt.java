package playground.sync;

import playground.core.EventSink;
import playground.core.EventType;
import playground.core.TracedSharedInt;

import java.util.Map;

/**
 * A shared variable WITHOUT any protection (Bab 6: race condition).
 *
 * <p>The value is a plain {@code int} field: not volatile, not atomic, no lock. A read-modify-write such as
 * {@code x.write(x.read() + 1)} is therefore three separate steps (load, add, store). If two threads interleave
 * between the load and the store, one increment overwrites the other: a <b>lost update</b>. Protecting the
 * critical section with a mutex (or using an atomic) is what the race-counter scenario contrasts this with.
 *
 * <p>{@link #read()} / {@link #write(int)} emit SHARED_READ / SHARED_WRITE {value}; the *Silently variants touch the
 * same field without emitting (for event sampling in hot loops).
 */
final class DefaultTracedSharedInt implements TracedSharedInt {

    private final String name;
    private final EventSink sink;
    /** Deliberately plain: concurrent read-modify-write must be able to lose updates. */
    private int value;

    DefaultTracedSharedInt(String name, int initialValue, EventSink sink) {
        this.name = name;
        this.sink = sink;
        this.value = initialValue;
    }

    @Override
    public String name() {
        return name;
    }

    @Override
    public int read() {
        int v = value; // unsynchronized load
        sink.emit(EventType.SHARED_READ, name, Map.of("value", v));
        return v;
    }

    @Override
    public void write(int newValue) {
        value = newValue; // unsynchronized store: may overwrite another thread's update
        sink.emit(EventType.SHARED_WRITE, name, Map.of("value", newValue));
    }

    @Override
    public int readSilently() {
        return value;
    }

    @Override
    public void writeSilently(int newValue) {
        value = newValue;
    }

    @Override
    public String toString() {
        return "TracedSharedInt[" + name + "=" + value + "]";
    }
}
