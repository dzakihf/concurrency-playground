package playground.deadlock;

import playground.core.DeadlockCycle;
import playground.core.DeadlockDetector;
import playground.core.EventType;
import playground.core.RecoveryMode;
import playground.core.RecoveryPolicy;
import playground.core.RecoveryResult;
import playground.core.ScenarioContext;
import playground.core.WaitEdge;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * The per-run deadlock detector (Bab 7: deadlock detection and recovery).
 *
 * <p><b>Detection vs. prevention/avoidance.</b> Prevention (e.g. ordered locking) and avoidance (e.g. the
 * Banker's algorithm) make deadlock impossible up front. Detection lets threads request locks freely and
 * instead checks periodically whether a deadlock has happened; recovery then breaks it. This class is the
 * "check periodically" part: a background thread that, every {@code intervalMs}:
 * <ol>
 *   <li>takes a snapshot of every traced lock (owner and waiters),</li>
 *   <li>builds the wait-for graph ({@link WaitForGraph}) and emits it as METRIC {@code kind:"wfg"} so the
 *       UI graph is live,</li>
 *   <li>looks for cycles ({@link CycleFinder}); a cycle seen on two consecutive polls is a confirmed
 *       deadlock and is reported once as DEADLOCK_DETECTED,</li>
 *   <li>applies the run's {@link RecoveryPolicy} (NONE, KILL_VICTIM or PREEMPT) and reports
 *       DEADLOCK_RECOVERED,</li>
 *   <li>cross-checks with the JVM's own deadlock detection and logs persistent disagreements.</li>
 * </ol>
 *
 * <p><b>Why two polls?</b> The registry snapshot is not atomic: lock 1 is read a moment before lock 2. In
 * between, a thread may release lock 1 and block on lock 2, so a snapshot can show a cycle that never
 * existed at any single instant (a false positive). A real deadlock, on the other hand, never goes away by
 * itself, so requiring the same cycle (same threads and same resources) on two consecutive polls filters
 * out the phantom without missing real deadlocks.
 *
 * <p>The detector is an observer: it is a daemon platform thread, not a scenario worker (no THREAD_START,
 * no timeline lane), it never takes any lock that the scenario uses, and an exception in one poll is logged
 * and the loop carries on.
 */
final class DeadlockDetectorThread implements DeadlockDetector, Runnable {

    /** Polls to wait after any recovery before starting another one (the victim needs time to unwind). */
    static final int COOLDOWN_POLLS = 2;
    static final int CROSS_CHECK_EVERY = 5;
    /** Time after which a cycle that is still there after recovery gets a warning and a second attempt. */
    static final long RETRY_AFTER_MS = 2000;

    /** Identity of a cycle: the threads and the resources on it, in canonical (rotated) order. */
    record CycleKey(List<Long> threads, List<String> resources) {
        static CycleKey of(DeadlockCycle c) {
            List<String> res = new ArrayList<>();
            for (WaitEdge e : c.edges()) res.add(e.resource());
            return new CycleKey(List.copyOf(c.threadIds()), List.copyOf(res));
        }
    }

    private final ScenarioContext ctx;
    private final long intervalMs;
    private final RecoveryPolicy policy;
    private final int retryPolls;
    private final JmxCrossCheck jmx = new JmxCrossCheck();
    private final Thread thread;
    private volatile boolean running = true;

    // ---- state below is touched only by the detector thread ----
    private long poll;
    /** Cycles seen in the previous poll (unconfirmed candidates). */
    private Set<CycleKey> previous = Set.of();
    /** Confirmed cycles already reported with DEADLOCK_DETECTED, while they persist. */
    private final Set<CycleKey> reported = new HashSet<>();
    /** Poll number of the last recovery action per confirmed cycle. */
    private final Map<CycleKey, Long> recoveredAt = new HashMap<>();
    /** victim chosen for each recovered cycle */
    private final Map<CycleKey, Long> recoveredVictim = new HashMap<>();
    private long lastRecoveryPoll = Long.MIN_VALUE / 2;
    /** Cross-check: mismatch seen in the previous poll, and mismatches already logged. */
    private String previousMismatch = "";
    private final Set<String> loggedMismatches = new HashSet<>();
    private String lastError;

    DeadlockDetectorThread(ScenarioContext ctx, long intervalMs) {
        this.ctx = ctx;
        this.intervalMs = Math.max(1, intervalMs);
        this.policy = RecoveryPolicies.of(RecoveryPolicies.modeOf(ctx));
        this.retryPolls = (int) Math.max(5, (RETRY_AFTER_MS + this.intervalMs - 1) / this.intervalMs);
        this.thread = Thread.ofPlatform()
                .name("deadlock-detector-" + ctx.runId())
                .daemon(true)
                .unstarted(this);
    }

    void start() {
        thread.start();
    }

    Thread thread() {
        return thread;
    }

    RecoveryMode mode() {
        return policy.mode();
    }

    @Override
    public void run() {
        while (running) {
            try {
                pollOnce();
            } catch (Throwable t) {
                // Never die silently: report and keep watching.
                reportError(t);
            }
            try {
                Thread.sleep(intervalMs);
            } catch (InterruptedException e) {
                if (!running) break;
            }
        }
    }

    @Override
    public void close() {
        running = false;
        thread.interrupt();
        if (Thread.currentThread() != thread) {
            try {
                thread.join(1000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** One detection round. Package-private so tests could drive it directly. */
    void pollOnce() {
        poll++;

        // 1. Snapshot -> wait-for graph -> cycles.
        WaitForGraph graph = WaitForGraph.fromLocks(ctx.locks().snapshot());
        List<DeadlockCycle> cycles = CycleFinder.findCycles(graph);

        // 2. A cycle is confirmed when it was already there in the previous poll.
        Map<CycleKey, DeadlockCycle> current = new LinkedHashMap<>();
        for (DeadlockCycle c : cycles) current.putIfAbsent(CycleKey.of(c), c);
        Map<CycleKey, DeadlockCycle> confirmed = new LinkedHashMap<>();
        for (Map.Entry<CycleKey, DeadlockCycle> e : current.entrySet()) {
            if (previous.contains(e.getKey())) confirmed.put(e.getKey(), e.getValue());
        }
        previous = Set.copyOf(current.keySet());
        // A cycle that disappeared is forgotten, so if it forms again later it is a new deadlock.
        reported.retainAll(confirmed.keySet());
        recoveredAt.keySet().retainAll(confirmed.keySet());
        recoveredVictim.keySet().retainAll(confirmed.keySet());
        // A victim that consumed its recovery signal has unwound (released its locks). If the same ring
        // is there again, it re-formed between two polls: that is a NEW deadlock, not the old one.
        recoveredVictim.entrySet().removeIf(e -> {
            boolean unwound = poll > recoveredAt.getOrDefault(e.getKey(), poll) && !ctx.recoveryPending(e.getValue());
            if (unwound) {
                reported.remove(e.getKey());
                recoveredAt.remove(e.getKey());
            }
            return unwound;
        });

        // 3. Live graph for the UI (every poll, also without a deadlock).
        Set<Long> cycleIds = new LinkedHashSet<>();
        for (DeadlockCycle c : confirmed.values()) cycleIds.addAll(c.threadIds());
        Map<String, Object> metric = new LinkedHashMap<>();
        metric.put("kind", "wfg");
        metric.put("nodes", graph.nodesAsMaps());
        metric.put("edges", graph.edgesAsMaps());
        metric.put("cycle", List.copyOf(cycleIds));
        ctx.events().metric(metric);

        // 4. Report new deadlocks and recover.
        for (Map.Entry<CycleKey, DeadlockCycle> e : confirmed.entrySet()) {
            if (reported.add(e.getKey())) reportDetected(e.getValue(), graph);
            maybeRecover(e.getKey(), e.getValue());
        }

        // 5. Second opinion from the JVM, once per ~5 polls: findDeadlockedThreads briefly pauses the
        // whole JVM (a probe effect of its own), so we do not want it on every poll.
        if (poll % CROSS_CHECK_EVERY == 0) crossCheck(graph, cycles);
    }

    private void reportDetected(DeadlockCycle cycle, WaitForGraph graph) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cycle", List.copyOf(cycle.threadIds()));
        data.put("edges", graph.edgesAsMaps());
        data.put("nodes", graph.nodesAsMaps());
        data.put("policy", policy.mode().name());
        ctx.events().emit(EventType.DEADLOCK_DETECTED, null, data);
    }

    private void maybeRecover(CycleKey key, DeadlockCycle cycle) {
        if (policy.mode() == RecoveryMode.NONE) return; // leave it deadlocked for the demo
        Long last = recoveredAt.get(key);
        if (last == null) {
            // Some other victim may still be unwinding (releasing its locks); give it a moment.
            if (poll - lastRecoveryPoll < COOLDOWN_POLLS) return;
        } else {
            // We already acted on this very cycle. Wait: the victim needs a poll or two to unwind,
            // and acting again too early would "kill" it twice.
            if (poll - last < retryPolls) return;
            ctx.events().log("warn", "deadlock " + describe(cycle) + " still present "
                    + (poll - last) * intervalMs + " ms after " + policy.mode() + "; retrying recovery");
        }
        Optional<RecoveryResult> r = policy.recover(cycle, ctx);
        recoveredAt.put(key, poll);
        r.ifPresent(res -> recoveredVictim.put(key, res.victimId()));
        lastRecoveryPoll = poll;
        r.ifPresent(this::reportRecovered);
    }

    private void reportRecovered(RecoveryResult r) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("victim", r.victimId());
        data.put("victimName", r.victimName());
        data.put("policy", r.policy().name());
        data.put("resource", r.resource());
        ctx.events().emit(EventType.DEADLOCK_RECOVERED, r.resource(), data);
    }

    /**
     * Compares our cycles with ThreadMXBean.findDeadlockedThreads, restricted to this run's workers.
     * The JVM reports cycle members and (possibly) threads blocked behind them, so:
     * <ul>
     *   <li>a thread the JVM calls deadlocked must be on or behind one of our cycles, and</li>
     *   <li>every member of one of our cycles must be called deadlocked by the JVM.</li>
     * </ul>
     * A TracedLock registers a waiter slightly before it actually parks, so a disagreement is only logged
     * when the same one is seen on two consecutive polls, and only once.
     */
    private void crossCheck(WaitForGraph graph, List<DeadlockCycle> cycles) {
        if (!jmx.available()) return;
        Set<Long> workers = new HashSet<>();
        for (Thread t : ctx.workers()) workers.add(t.threadId());
        if (workers.isEmpty()) return;

        Set<Long> members = new TreeSet<>();
        for (DeadlockCycle c : cycles) members.addAll(c.threadIds());
        members.retainAll(workers);
        Set<Long> stuck = CycleFinder.blockedForever(graph, members);
        Set<Long> jvm = jmx.deadlocked(workers);

        Set<Long> onlyJvm = new TreeSet<>(jvm);
        onlyJvm.removeAll(stuck);
        Set<Long> onlyOurs = new TreeSet<>(members);
        onlyOurs.removeAll(jvm);

        String mismatch = onlyJvm.isEmpty() && onlyOurs.isEmpty() ? "" : onlyJvm + "|" + onlyOurs;
        if (mismatch.isEmpty()) {
            loggedMismatches.clear();
        } else if (mismatch.equals(previousMismatch) && loggedMismatches.add(mismatch)) {
            StringBuilder msg = new StringBuilder("deadlock cross-check mismatch with ThreadMXBean:");
            if (!onlyJvm.isEmpty()) msg.append(" JVM-only deadlocked threads ").append(names(onlyJvm)).append(';');
            if (!onlyOurs.isEmpty()) msg.append(" wait-for-graph-only cycle members ").append(names(onlyOurs)).append(';');
            ctx.events().log("warn", msg.toString());
        }
        previousMismatch = mismatch;
    }

    private List<String> names(Set<Long> ids) {
        List<String> out = new ArrayList<>();
        for (long id : ids) {
            String name = ctx.worker(id).map(Thread::getName).orElse("thread");
            out.add(name + "#" + id);
        }
        return out;
    }

    private static String describe(DeadlockCycle c) {
        StringBuilder sb = new StringBuilder();
        for (WaitEdge e : c.edges()) {
            if (sb.isEmpty()) sb.append(e.fromName());
            sb.append(" -(").append(e.resource()).append(")-> ").append(e.toName());
        }
        return sb.toString();
    }

    private void reportError(Throwable t) {
        String msg = "deadlock detector error: " + t;
        if (msg.equals(lastError)) return; // do not flood the log with the same failure every poll
        lastError = msg;
        try {
            ctx.events().log("error", msg);
        } catch (Throwable ignored) {
            // the event sink itself is broken; nothing more we can do
        }
    }
}
