package playground.core;

/** Creates the per-run {@link SyncFactory}. Implemented by A2 as playground.sync.DefaultSyncProvider. */
public interface SyncProvider {
    SyncFactory create(EventSink sink);
}
