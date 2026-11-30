package playground.core;

/** Value of the "recovery" scenario param (Bab 7: deadlock recovery). */
public enum RecoveryMode {
    /** Do nothing: the run stays deadlocked so it can be shown. */
    NONE,
    /** Abort (interrupt) the cycle member with the fewest completed actions; it releases its locks and restarts. */
    KILL_VICTIM,
    /** Preempt one resource of the cycle: its owner is interrupted, gives it up (rolls back) and re-requests it. */
    PREEMPT
}
