package playground.deadlock;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * Second opinion from the JVM itself: {@link ThreadMXBean#findDeadlockedThreads()} walks the real owners
 * of object monitors and of {@code java.util.concurrent} locks ("ownable synchronizers", e.g. the
 * ReentrantLock inside a TracedLock) and reports threads that are deadlocked.
 *
 * <p>Our own detector only sees what the traced primitives register, so comparing both is a nice sanity
 * check: a thread deadlocked on a plain {@code synchronized} block would show up only here, and a bug in
 * the waiter bookkeeping would show up as a cycle that the JVM does not confirm.
 */
final class JmxCrossCheck {

    private final ThreadMXBean mx;
    private final boolean synchronizers;

    JmxCrossCheck() {
        ThreadMXBean bean;
        try {
            bean = ManagementFactory.getThreadMXBean();
        } catch (Throwable t) {
            bean = null;
        }
        this.mx = bean;
        this.synchronizers = bean != null && bean.isSynchronizerUsageSupported();
    }

    boolean available() {
        return mx != null;
    }

    /** Thread ids the JVM reports as deadlocked, restricted to {@code relevant} (this run's workers). */
    Set<Long> deadlocked(Collection<Long> relevant) {
        Set<Long> out = new TreeSet<>();
        if (mx == null) return out;
        // findDeadlockedThreads also covers j.u.c locks; the monitor-only variant is the fallback.
        long[] ids = synchronizers ? mx.findDeadlockedThreads() : mx.findMonitorDeadlockedThreads();
        if (ids == null) return out;
        for (long id : ids) {
            if (relevant.contains(id)) out.add(id);
        }
        return out;
    }
}
