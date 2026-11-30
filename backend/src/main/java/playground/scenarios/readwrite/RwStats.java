package playground.scenarios.readwrite;

import playground.core.EventSink;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bookkeeping for the readers-writers run: who waits, who is inside, how long everybody waited.
 * Index 0..readers-1 are readers, the rest are writers. All methods are thread-safe (one plain monitor;
 * this is the demo's own bookkeeping, not part of the synchronization being demonstrated).
 */
final class RwStats {
    private static final long THROTTLE_NANOS = 50_000_000L; // METRIC at most every 50 ms (except forced ones)

    private final EventSink events;
    private final String mode;
    private final int readers;
    private final int total;
    private final long[] threadIds;
    private final String[] names;
    private final long[] totalWaitNanos;
    private final long[] maxWaitNanos;
    private final long[] accesses;
    private final long[] waitStart; // 0 = not waiting
    private final boolean[] inside;
    private long lastEmit;

    RwStats(EventSink events, String mode, int readers, int writers) {
        this.events = events;
        this.mode = mode;
        this.readers = readers;
        this.total = readers + writers;
        threadIds = new long[total];
        names = new String[total];
        totalWaitNanos = new long[total];
        maxWaitNanos = new long[total];
        accesses = new long[total];
        waitStart = new long[total];
        inside = new boolean[total];
        for (int i = 0; i < total; i++) names[i] = (i < readers ? "reader-" + i : "writer-" + (i - readers));
    }

    void setThread(int i, Thread t) {
        synchronized (this) {
            threadIds[i] = t.threadId();
        }
    }

    /** The thread asks for access: from now on its wait time runs. */
    void beginWait(int i) {
        synchronized (this) {
            waitStart[i] = System.nanoTime();
        }
    }

    /** The wait ended without getting in (interrupted). The time waited still counts. */
    void abortWait(int i) {
        synchronized (this) {
            finishWait(i);
        }
    }

    /** The thread is now inside the critical section. */
    void enter(int i) {
        synchronized (this) {
            finishWait(i);
            inside[i] = true;
            accesses[i]++;
        }
        emit(false);
    }

    /** The thread is about to leave the critical section. */
    void leave(int i) {
        synchronized (this) {
            inside[i] = false;
        }
        emit(false);
    }

    private void finishWait(int i) {
        if (waitStart[i] == 0) return;
        long w = System.nanoTime() - waitStart[i];
        totalWaitNanos[i] += w;
        maxWaitNanos[i] = Math.max(maxWaitNanos[i], w);
        waitStart[i] = 0;
    }

    /** Emits a METRIC "rw" snapshot; unless forced it is dropped when the last one is less than 50 ms old. */
    void emit(boolean force) {
        Map<String, Object> data;
        synchronized (this) {
            long now = System.nanoTime();
            if (!force && lastEmit != 0 && now - lastEmit < THROTTLE_NANOS) return;
            lastEmit = now;
            data = snapshot(now);
        }
        events.metric(data);
    }

    private Map<String, Object> snapshot(long now) {
        List<Map<String, Object>> in = new ArrayList<>();
        List<Map<String, Object>> threads = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            String role = i < readers ? "reader" : "writer";
            boolean waiting = waitStart[i] != 0;
            // A wait that is still going on counts too, so a starving writer shows a growing number.
            long ongoing = waiting ? now - waitStart[i] : 0;
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("threadId", threadIds[i]);
            t.put("name", names[i]);
            t.put("role", role);
            t.put("totalWaitMs", (totalWaitNanos[i] + ongoing) / 1_000_000L);
            t.put("maxWaitMs", Math.max(maxWaitNanos[i], ongoing) / 1_000_000L);
            t.put("accesses", accesses[i]);
            t.put("waiting", waiting);
            threads.add(t);
            if (inside[i]) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("threadId", threadIds[i]);
                m.put("name", names[i]);
                m.put("role", role);
                in.add(m);
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("kind", "rw");
        data.put("mode", mode);
        data.put("inside", in);
        data.put("threads", threads);
        return data;
    }
}
