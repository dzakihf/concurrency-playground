package playground.core;

/**
 * Outcome of a recovery action; becomes the data of DEADLOCK_RECOVERED.
 *
 * @param victimId   thread that was interrupted
 * @param victimName its name
 * @param policy     KILL_VICTIM or PREEMPT
 * @param resource   for PREEMPT the preempted lock; for KILL_VICTIM null
 */
public record RecoveryResult(long victimId, String victimName, RecoveryMode policy, String resource) {
}
