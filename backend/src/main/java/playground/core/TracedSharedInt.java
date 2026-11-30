package playground.core;

/**
 * A shared integer stored in a PLAIN (non-volatile, non-atomic) field so that concurrent
 * read-modify-write loses updates (Bab 6: race condition / critical section problem).
 *
 * <p>{@link #read()} emits SHARED_READ {value}; {@link #write(int)} emits SHARED_WRITE {value}.
 * The *Silently variants touch the same field without emitting, for event sampling in hot loops.
 */
public interface TracedSharedInt {

    String name();

    int read();

    void write(int value);

    int readSilently();

    void writeSilently(int value);
}
