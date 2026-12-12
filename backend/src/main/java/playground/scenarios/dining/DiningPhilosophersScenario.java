package playground.scenarios.dining;

import playground.core.*;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Dining Philosophers (Bab 6 synchronization, Bab 7 deadlock).
 *
 * <p>N philosophers sit around a table with N forks (one between each pair). Philosopher i uses the
 * left fork {@code fork-i} and the right fork {@code fork-((i+1) mod n)}. To eat, a philosopher needs
 * BOTH forks. Each fork is a {@link TracedLock} (mutual exclusion).
 *
 * <p>The four Coffman conditions for deadlock (mutual exclusion, hold and wait, no preemption,
 * circular wait) and which mode breaks which:
 * <ul>
 *   <li>NAIVE: breaks none, so it deadlocks (everyone holds the left fork, waits for the right one).</li>
 *   <li>ORDERED: breaks CIRCULAR WAIT (forks are always taken in increasing index order).</li>
 *   <li>WAITER: at most N-1 philosophers compete, so a circle of N waiting philosophers cannot form
 *       (also prevents circular wait).</li>
 *   <li>TRY_LOCK: breaks HOLD AND WAIT (never wait for the second fork: give up and put the first back).</li>
 *   <li>Recovery (KILL_VICTIM / PREEMPT, done by the deadlock detector) breaks NO PREEMPTION: a fork is
 *       taken away from a philosopher by force.</li>
 * </ul>
 */
public class DiningPhilosophersScenario implements Scenario {

    public static final String ID = "dining-philosophers";

    /**
     * Lowest think/eat time. With 0 ms the philosophers never sleep and the run burns a whole CPU core
     * (and floods the event log); 10 ms keeps a 10-philosopher run at the fastest speed (x0.1) near 10%
     * of one core.
     */
    static final int MIN_DELAY_MS = 10;

    private static final ScenarioInfo INFO = new ScenarioInfo(
            ID,
            "Dining Philosophers",
            "N philosophers share N forks. Compare a naive strategy that deadlocks with resource ordering, "
                    + "a waiter semaphore and tryLock back-off, and watch deadlock recovery.",
            List.of("Bab 6", "Bab 7"),
            List.of(
                    ParamSchema.enumParam("mode", "Mode", List.of("NAIVE", "ORDERED", "WAITER", "TRY_LOCK"), "NAIVE"),
                    ParamSchema.recoveryParam(),
                    ParamSchema.intParam("philosophers", "Philosophers", 2, 10, 5),
                    ParamSchema.intParam("thinkMs", "Think time (ms)", MIN_DELAY_MS, 2000, 100),
                    ParamSchema.intParam("eatMs", "Eat time (ms)", MIN_DELAY_MS, 2000, 100),
                    ParamSchema.intParam("forkDelayMs", "Delay between forks (ms)", 0, 2000, 50),
                    ParamSchema.durationParam(60)));

    private static final String THINKING = "THINKING";
    private static final String HUNGRY = "HUNGRY";
    private static final String EATING = "EATING";

    @Override
    public ScenarioInfo info() {
        return INFO;
    }

    @Override
    public void run(ScenarioContext ctx) throws InterruptedException {
        Table table = new Table(ctx);
        table.startAll();
        table.publishNow();
        try {
            // Wait for the duration in 50 ms steps, flushing a throttled-away snapshot each step so
            // the UI always ends up with the latest state (e.g. the moment everybody got stuck).
            long deadline = System.currentTimeMillis() + ctx.intParam("durationSec") * 1000L;
            long left;
            while ((left = deadline - System.currentTimeMillis()) > 0 && !ctx.awaitStop(Math.min(50, left))) {
                table.flushIfDirty();
            }
        } finally {
            ctx.requestStop();
            ctx.joinWorkers();
            table.publishNow();
        }
    }

    /** Shared state of one run: forks, philosophers and the snapshot published as METRIC "dining". */
    private static final class Table {
        final ScenarioContext ctx;
        final String mode;
        final int n;
        final int thinkMs, eatMs, forkDelayMs;
        final TracedLock[] forks;
        final TracedSemaphore waiter; // only in WAITER mode
        final Thread[] threads;
        // per-philosopher state: 0 THINKING, 1 HUNGRY, 2 EATING (thread-safe arrays, no lock needed)
        final AtomicIntegerArray state;
        final AtomicIntegerArray eatCount;
        // fork -> index of the philosopher holding it, or -1
        final AtomicIntegerArray holder;
        final Object snapshotLock = new Object(); // only held while building+emitting the snapshot

        Table(ScenarioContext ctx) {
            this.ctx = ctx;
            this.mode = ctx.enumParam("mode");
            this.n = ctx.intParam("philosophers");
            this.thinkMs = ctx.intParam("thinkMs");
            this.eatMs = ctx.intParam("eatMs");
            this.forkDelayMs = ctx.intParam("forkDelayMs");
            this.forks = new TracedLock[n];
            this.state = new AtomicIntegerArray(n);
            this.eatCount = new AtomicIntegerArray(n);
            this.holder = new AtomicIntegerArray(n);
            for (int i = 0; i < n; i++) {
                forks[i] = ctx.sync().lock("fork-" + i);
                holder.set(i, -1);
            }
            this.waiter = mode.equals("WAITER") ? ctx.sync().semaphore("waiter", n - 1, true) : null;
            this.threads = new Thread[n];
            for (int i = 0; i < n; i++) {
                final int id = i;
                threads[i] = ctx.newThread("philosopher-" + i, () -> philosopher(id));
            }
        }

        void startAll() {
            for (Thread t : threads) t.start();
        }

        // ------------------------------------------------------------------ philosopher thread

        void philosopher(int id) throws InterruptedException {
            try {
                while (!ctx.isStopping()) {
                    try {
                        setState(id, THINKING);
                        ctx.sleep(thinkMs);
                        setState(id, HUNGRY);
                        dineOnce(id);
                    } catch (InterruptedException e) {
                        if (ctx.isStopping()) throw e;
                        recoverFromDeadlock(id);
                    }
                }
            } finally {
                // Never leave a fork held when the thread exits.
                releaseEverything(id);
                state.set(id, 0);
                publish();
            }
        }

        /** Deadlock recovery (Bab 7): this thread was chosen as victim; give up everything and try again. */
        void recoverFromDeadlock(int id) throws InterruptedException {
            Optional<RecoveryResult> signal = ctx.takeRecoverySignal();
            String policy = signal.map(s -> s.policy().name()).orElse("recovery");
            List<String> held = ctx.locks().heldBy(Thread.currentThread().threadId());
            ctx.events().log("warn", "philosopher-" + id + " was chosen as deadlock victim (" + policy
                    + "): releasing " + (held.isEmpty() ? "nothing" : String.join(", ", held)) + " and restarting");
            releaseEverything(id);
            setState(id, THINKING);
            // short random back-off so the neighbours get the freed fork first
            ctx.sleep(50 + ThreadLocalRandom.current().nextInt(150));
        }

        /** One attempt to eat one meal (a failed TRY_LOCK attempt also returns). */
        void dineOnce(int id) throws InterruptedException {
            int left = id;
            int right = (id + 1) % n;
            switch (mode) {
                case "ORDERED" -> {
                    // CIRCULAR WAIT is broken: every philosopher takes the LOWER numbered fork first, so the
                    // chain of "waits for" can never close into a circle (global resource ordering).
                    int first = Math.min(left, right);
                    int second = Math.max(left, right);
                    pickUp(id, first);
                    ctx.sleep(forkDelayMs);
                    pickUp(id, second);
                    eat(id, first, second);
                }
                case "WAITER" -> {
                    // The waiter admits at most N-1 philosophers to the table. With N-1 seated, at least one of
                    // them can always get both forks, so a circle of N waiting philosophers cannot form.
                    waiter.acquire();
                    try {
                        pickUp(id, left);
                        ctx.sleep(forkDelayMs);
                        pickUp(id, right);
                        eat(id, left, right);
                    } finally {
                        releaseEverything(id);
                        waiter.release();
                    }
                }
                case "TRY_LOCK" -> {
                    // HOLD AND WAIT is broken: we never wait for the second fork while holding the first.
                    // If tryLock fails we put the first fork back and retry after a random back-off
                    // (randomness avoids livelock where everybody retries in lock step).
                    pickUp(id, left);
                    ctx.sleep(forkDelayMs);
                    if (tryPickUp(id, right, 20)) {
                        eat(id, left, right);
                    } else {
                        putDown(id, left);
                        ctx.sleep(20 + ThreadLocalRandom.current().nextInt(100));
                    }
                }
                default -> {
                    // NAIVE: mutual exclusion (a fork has one holder), HOLD AND WAIT (holding the left fork
                    // while waiting for the right), NO PREEMPTION (nobody can take a fork away) and, since
                    // all philosophers pick the left fork first, CIRCULAR WAIT. All four hold -> deadlock.
                    pickUp(id, left);
                    ctx.sleep(forkDelayMs); // widens the window so the deadlock appears quickly
                    pickUp(id, right);
                    eat(id, left, right);
                }
            }
        }

        void eat(int id, int first, int second) throws InterruptedException {
            setState(id, EATING);
            try {
                ctx.sleep(eatMs);
            } finally {
                putDown(id, second);
                putDown(id, first);
            }
            eatCount.incrementAndGet(id);
            ctx.recordAction();
            setState(id, THINKING);
        }

        // ------------------------------------------------------------------ fork helpers

        void pickUp(int id, int fork) throws InterruptedException {
            forks[fork].lock(); // blocks here while the neighbour holds the fork (mutual exclusion)
            holder.set(fork, id);
            publish();
        }

        boolean tryPickUp(int id, int fork, long timeoutMs) throws InterruptedException {
            if (!forks[fork].tryLock(timeoutMs)) return false;
            holder.set(fork, id);
            publish();
            return true;
        }

        void putDown(int id, int fork) {
            if (forks[fork].isHeldByCurrentThread()) {
                holder.compareAndSet(fork, id, -1);
                forks[fork].unlock();
                publish();
            }
        }

        /** Releases every fork this philosopher holds (stop path, recovery path, finally blocks). */
        void releaseEverything(int id) {
            ctx.locks().releaseAllHeldByCurrentThread();
            boolean changed = false;
            for (int f = 0; f < n; f++) {
                changed |= holder.compareAndSet(f, id, -1);
            }
            if (changed) publish();
        }

        void setState(int id, String s) {
            state.set(id, switch (s) {
                case HUNGRY -> 1;
                case EATING -> 2;
                default -> 0;
            });
            publish();
        }

        // ------------------------------------------------------------------ metric

        /** Minimum gap between two "dining" metrics, so fast runs do not flood the event stream. */
        private static final long MIN_GAP_NANOS = 20_000_000L;
        private long lastEmitNanos;   // guarded by snapshotLock
        private boolean dirty;        // guarded by snapshotLock: a change was not published yet

        /** Publishes the table state, at most once per 20 ms; skipped changes are flushed by the controller. */
        void publish() {
            synchronized (snapshotLock) {
                if (System.nanoTime() - lastEmitNanos < MIN_GAP_NANOS) {
                    dirty = true;
                    return;
                }
                publishNow();
            }
        }

        void flushIfDirty() {
            synchronized (snapshotLock) {
                if (dirty) publishNow();
            }
        }

        /** Emits METRIC "dining". The lock only covers snapshot building + emit, never a fork acquisition. */
        void publishNow() {
            synchronized (snapshotLock) {
                dirty = false;
                lastEmitNanos = System.nanoTime();
                List<Map<String, Object>> ph = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    Map<String, Object> p = new LinkedHashMap<>();
                    p.put("index", i);
                    p.put("threadId", threads[i].threadId());
                    p.put("name", threads[i].getName());
                    p.put("state", switch (state.get(i)) {
                        case 1 -> HUNGRY;
                        case 2 -> EATING;
                        default -> THINKING;
                    });
                    p.put("eatCount", eatCount.get(i));
                    ph.add(p);
                }
                List<Map<String, Object>> fk = new ArrayList<>(n);
                for (int i = 0; i < n; i++) {
                    Map<String, Object> f = new LinkedHashMap<>();
                    f.put("index", i);
                    f.put("resource", "fork-" + i);
                    int h = holder.get(i);
                    f.put("holder", h < 0 ? null : h);
                    fk.add(f);
                }
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("kind", "dining");
                m.put("mode", mode);
                m.put("n", n);
                m.put("philosophers", ph);
                m.put("forks", fk);
                ctx.events().metric(m);
            }
        }
    }
}
