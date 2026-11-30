package playground.scenarios.readwrite;

import playground.core.TracedLock;

/** Small helper shared by the policies. */
final class Locks {
    private Locks() {
    }

    /**
     * Locks even when interrupted (used on the way OUT of the critical section, which must always
     * complete so that the database is never left locked). The interrupt flag is restored afterwards.
     */
    static void lockUninterruptibly(TracedLock lock) {
        boolean interrupted = false;
        while (true) {
            try {
                lock.lock();
                break;
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) Thread.currentThread().interrupt();
    }
}
