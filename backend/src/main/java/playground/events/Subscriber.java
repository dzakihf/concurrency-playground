package playground.events;

import playground.core.Event;
import playground.core.RunListener;
import playground.core.Subscription;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * One subscription to one run.
 *
 * <p>The subscriber does not get its own copy of the events: it only remembers a <b>cursor</b>, the
 * index in the run's log up to which it has been served. Whoever delivers (the subscribing thread for
 * the replay, the flusher for live batches, closeRun for the final batch) sends {@code log[cursor..]}
 * and advances the cursor. Because replay and live delivery read the SAME log through the SAME cursor,
 * there can be no gap and no duplicate between them, no matter how subscribe races with the flusher.
 *
 * <p>{@code deliveryLock} makes sure that callbacks of one subscription never run concurrently
 * (mutual exclusion), and it guards {@code cursor} and {@code ended}.
 */
final class Subscriber implements Subscription {

    private static final System.Logger LOG = System.getLogger(Subscriber.class.getName());

    /** Max events per onBatch call, so a 2M-event replay arrives in digestible pieces. */
    static final int MAX_BATCH = 10_000;

    private final RunRecorder run;
    private final RunListener listener;
    private final ReentrantLock deliveryLock = new ReentrantLock();
    private int cursor;              // guarded by deliveryLock
    private boolean ended;           // guarded by deliveryLock
    private volatile boolean closed; // set by close(), possibly from any thread (even from a callback)

    Subscriber(RunRecorder run, RunListener listener) {
        this.run = run;
        this.listener = listener;
    }

    /**
     * Delivers everything not yet seen; calls onEnd() once caught up with a closed run.
     *
     * @param wait true: block until no other thread is delivering to this subscriber;
     *             false: give up immediately if another thread is (the flusher uses this, so a long
     *             replay running on a subscribing thread never stalls it; the next tick re-checks).
     */
    void pump(boolean wait) {
        if (closed) return;
        if (wait) {
            deliveryLock.lock();
        } else if (!deliveryLock.tryLock()) {
            return;
        }
        try {
            boolean[] runClosed = new boolean[1];
            while (!closed && !ended) {
                List<Event> batch = run.readFrom(cursor, MAX_BATCH, runClosed);
                if (batch.isEmpty()) {
                    if (runClosed[0]) {
                        ended = true;
                        detach();
                        listener.onEnd();
                    }
                    return;
                }
                cursor += batch.size();
                listener.onBatch(batch);
            }
        } catch (Throwable t) {
            // A broken listener must not take the flusher (or other subscribers) down with it: drop it.
            LOG.log(System.Logger.Level.WARNING, "dropping subscriber of run " + run.runId() + ": " + t, t);
            close();
        } finally {
            deliveryLock.unlock();
        }
    }

    @Override
    public void close() {
        closed = true;
        detach();
    }

    private void detach() {
        run.subscribers.remove(this);
    }
}
