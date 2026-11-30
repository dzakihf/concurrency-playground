package playground.scenarios.readwrite;

/**
 * How readers and writers share the database "db". One implementation per mode.
 *
 * <p>Contract for callers: after {@code startRead()/startWrite()} returns, the caller is inside the
 * critical section and MUST call the matching {@code end...()} (use try/finally). The end methods never
 * throw InterruptedException, so an interrupted thread can always give its access back.
 */
interface AccessPolicy {

    void startRead() throws InterruptedException;

    void endRead();

    void startWrite() throws InterruptedException;

    void endWrite();
}
