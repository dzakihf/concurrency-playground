package playground.scenarios.readwrite;

import playground.core.ParamSchema;
import playground.core.Scenario;
import playground.core.ScenarioContext;
import playground.core.ScenarioInfo;

import java.util.List;

/**
 * Readers-writers problem (Bab 6). R readers and W writers share one database "db".
 * <ul>
 *   <li>Many readers may be inside at the same time (reading changes nothing).</li>
 *   <li>A writer must be alone: no reader and no other writer may be inside.</li>
 * </ul>
 * The interesting question is WHO goes first when both kinds are waiting:
 * <ul>
 *   <li>READER_PREFERENCE: readers never wait for a waiting writer. Writers can starve.</li>
 *   <li>WRITER_PREFERENCE: a waiting writer blocks new readers. Readers can starve.</li>
 *   <li>FAIR: first come, first served (fair ReentrantReadWriteLock). Nobody starves.</li>
 * </ul>
 * Every thread measures how long it waited between asking for access and getting in, so starvation
 * shows up as one kind of thread with a much larger (and still growing) wait time.
 */
public class ReadersWritersScenario implements Scenario {

    @Override
    public ScenarioInfo info() {
        return new ScenarioInfo(
                "readers-writers",
                "Readers-Writers",
                "Readers share a database, writers need it exclusively. Compare reader preference (writers starve), "
                        + "writer preference (readers starve) and a fair lock.",
                List.of("Bab 6"),
                List.of(
                        ParamSchema.enumParam("mode", "Mode",
                                List.of("READER_PREFERENCE", "WRITER_PREFERENCE", "FAIR"), "READER_PREFERENCE"),
                        ParamSchema.intParam("readers", "Readers", 1, 10, 5),
                        ParamSchema.intParam("writers", "Writers", 1, 5, 2),
                        ParamSchema.intParam("readMs", "Read time (ms)", 0, 2000, 300),
                        ParamSchema.intParam("writeMs", "Write time (ms)", 0, 2000, 200),
                        ParamSchema.intParam("readerThinkMs", "Reader think time (ms)", 0, 2000, 50),
                        ParamSchema.intParam("writerThinkMs", "Writer think time (ms)", 0, 2000, 200),
                        ParamSchema.durationParam(30)));
    }

    @Override
    public void run(ScenarioContext ctx) throws InterruptedException {
        String mode = ctx.enumParam("mode");
        int readers = ctx.intParam("readers");
        int writers = ctx.intParam("writers");
        int readMs = ctx.intParam("readMs");
        int writeMs = ctx.intParam("writeMs");
        int readerThinkMs = ctx.intParam("readerThinkMs");
        int writerThinkMs = ctx.intParam("writerThinkMs");
        long durationMs = ctx.intParam("durationSec") * 1000L;

        AccessPolicy policy = switch (mode) {
            case "WRITER_PREFERENCE" -> new WriterPreferencePolicy(ctx.sync());
            case "FAIR" -> new FairPolicy(ctx.events());
            default -> new ReaderPreferencePolicy(ctx.sync());
        };
        RwStats stats = new RwStats(ctx.events(), mode, readers, writers);

        Thread[] threads = new Thread[readers + writers];
        for (int i = 0; i < readers; i++) {
            final int idx = i;
            // Readers start spread out over one read+think cycle, so that their reads OVERLAP continuously.
            // With reader preference there is then (almost) never a moment without a reader inside.
            final long offset = (long) i * (readMs + readerThinkMs) / readers;
            threads[idx] = ctx.newThread("reader-" + i, () -> {
                if (offset > 0) ctx.sleep(offset);
                workerLoop(ctx, stats, idx, true, readMs, readerThinkMs, policy);
            });
        }
        for (int i = 0; i < writers; i++) {
            final int idx = readers + i;
            threads[idx] = ctx.newThread("writer-" + i, () -> {
                // Writers think first: the readers are already in when the first writer shows up.
                ctx.sleep(writerThinkMs);
                workerLoop(ctx, stats, idx, false, writeMs, writerThinkMs, policy);
            });
        }
        for (int i = 0; i < threads.length; i++) stats.setThread(i, threads[i]);
        for (Thread t : threads) t.start();

        // Wait for the duration; meanwhile publish the metric regularly so the UI sees waits growing.
        long deadline = System.nanoTime() + durationMs * 1_000_000L;
        boolean stopped = false;
        while (!stopped && System.nanoTime() < deadline) {
            long left = (deadline - System.nanoTime()) / 1_000_000L;
            stopped = ctx.awaitStop(Math.max(1, Math.min(250, left)));
            stats.emit(false);
        }
        ctx.requestStop();
        ctx.joinWorkers();
        stats.emit(true);
    }

    /** The life of one reader or writer: ask for access, work inside, give access back, think, repeat. */
    private void workerLoop(ScenarioContext ctx, RwStats stats, int idx, boolean reader,
                            int workMs, int thinkMs, AccessPolicy policy) throws InterruptedException {
        while (!ctx.isStopping()) {
            try {
                stats.beginWait(idx); // the clock for "wait time" starts when we ask for access
                try {
                    if (reader) policy.startRead();
                    else policy.startWrite();
                } catch (InterruptedException e) {
                    stats.abortWait(idx);
                    throw e;
                }
                stats.enter(idx); // we are inside: the wait is over
                try {
                    ctx.sleep(workMs); // reading / writing the database
                } finally {
                    stats.leave(idx);
                    if (reader) policy.endRead();
                    else policy.endWrite();
                }
                ctx.recordAction();
                ctx.sleep(thinkMs);
            } catch (InterruptedException e) {
                if (ctx.isStopping()) return; // normal end of the run; everything is released already
                // otherwise: interrupted by someone else (not expected here), just carry on
            }
        }
    }
}
