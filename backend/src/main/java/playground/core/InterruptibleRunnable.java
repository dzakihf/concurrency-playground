package playground.core;

/** Body of a scenario thread. May throw InterruptedException (stop or deadlock recovery). */
@FunctionalInterface
public interface InterruptibleRunnable {
    void run() throws InterruptedException;
}
