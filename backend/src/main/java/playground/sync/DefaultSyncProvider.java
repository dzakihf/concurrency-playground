package playground.sync;

import playground.core.EventSink;
import playground.core.SyncFactory;
import playground.core.SyncProvider;

/**
 * Entry point loaded by {@code playground.Wiring}. Every run gets its own {@link SyncFactory} and with it its
 * own {@link DefaultLockRegistry}, so lock names and wait-for information never leak between runs.
 */
public class DefaultSyncProvider implements SyncProvider {

    public DefaultSyncProvider() {
    }

    @Override
    public SyncFactory create(EventSink sink) {
        return new DefaultSyncFactory(sink);
    }
}
