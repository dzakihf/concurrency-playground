package playground.core;

/**
 * How many events the server may keep in memory, derived from the JVM heap limit ({@code -Xmx}).
 *
 * <p>Every recorded event stays on the heap for replay. Without a bound tied to the heap, a run with
 * zero delays fills the heap and the JVM spends all its CPU in garbage collection (the server hangs).
 * With this budget: one run records at most {@link #perRun()} events (later lock/state events are
 * dropped), and finished runs are evicted until they hold at most {@link #retained()} events in total.
 * Worst case on the heap: about half of {@code -Xmx}.
 */
public final class EventBudget {
    private EventBudget() {
    }

    /** Measured heap cost of one recorded event (Event record, its data map, log slot), rounded up. */
    static final long BYTES_PER_EVENT = 250;

    private static final long LIMIT = Math.max(50_000,
            Math.min(1_500_000, Runtime.getRuntime().maxMemory() / 4 / BYTES_PER_EVENT));

    /** Events one run may record before high-volume events are dropped (about a quarter of the heap). */
    public static long perRun() {
        return LIMIT;
    }

    /** Events all finished runs together may keep for replay (another quarter of the heap). */
    public static long retained() {
        return LIMIT;
    }
}
