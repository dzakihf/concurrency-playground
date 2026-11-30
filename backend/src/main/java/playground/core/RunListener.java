package playground.core;

import java.util.List;

/** Receives batches of events of one run. Callbacks come from the bus' flusher thread (or the subscribing thread for the replay). */
public interface RunListener {

    /**
     * A batch of events, sorted by seq ascending. Never empty. The list must not be modified.
     * The first call(s) after subscribing contain the replay of all past events.
     * Across the whole subscription every event is delivered exactly once.
     */
    void onBatch(List<Event> batch);

    /** Called once after the batch containing RUN_END has been delivered (or immediately after the replay if the run already ended). */
    default void onEnd() {
    }
}
