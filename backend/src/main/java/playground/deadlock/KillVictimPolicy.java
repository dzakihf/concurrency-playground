package playground.deadlock;

import playground.core.DeadlockCycle;
import playground.core.RecoveryMode;
import playground.core.RecoveryPolicy;
import playground.core.RecoveryResult;
import playground.core.ScenarioContext;
import playground.core.WaitEdge;

import java.util.Optional;

/**
 * KILL_VICTIM (Bab 7: recovery by process termination). Instead of aborting every thread on the cycle,
 * we abort one victim, which is enough to break a single cycle.
 *
 * <p><b>Victim selection.</b> The textbook says: choose the victim whose abort costs the least. Our cost
 * is the work the thread has completed ({@link ScenarioContext#completedActions}). Ties go to the highest
 * thread id, i.e. the youngest thread (it has had the least time to do useful work).
 *
 * <p>"Abort" here is cooperative: the victim is interrupted via {@link ScenarioContext#signalRecovery};
 * per the recovery protocol it gets an {@code InterruptedException} in {@code lock()}, releases every
 * traced lock it holds (rollback), backs off and starts its current attempt over.
 *
 * <p><b>Starvation.</b> A pure "least work" rule can pick the same thread again and again: having been
 * rolled back, it still has the least work, so it is also the victim of the next deadlock. Real systems
 * fix this by adding the number of rollbacks to the cost, so one thread can only be the victim a bounded
 * number of times. We do exactly that: the cost is (times already chosen as victim, completed actions),
 * so victims rotate instead of one thread being rolled back forever.
 */
public final class KillVictimPolicy implements RecoveryPolicy {

    /** How often each thread was already chosen (one policy instance per run). */
    private final java.util.Map<Long, Integer> rollbacks = new java.util.HashMap<>();

    @Override
    public RecoveryMode mode() {
        return RecoveryMode.KILL_VICTIM;
    }

    @Override
    public Optional<RecoveryResult> recover(DeadlockCycle cycle, ScenarioContext ctx) {
        if (cycle.threadIds().isEmpty()) return Optional.empty();
        int best = -1;
        int bestRollbacks = Integer.MAX_VALUE;
        long bestActions = Long.MAX_VALUE;
        for (int i = 0; i < cycle.threadIds().size(); i++) {
            long id = cycle.threadIds().get(i);
            int rb = rollbacks.getOrDefault(id, 0);
            long actions = ctx.completedActions(id);
            if (best < 0 || rb < bestRollbacks
                    || (rb == bestRollbacks && (actions < bestActions
                        || (actions == bestActions && id > cycle.threadIds().get(best))))) {
                best = i;
                bestRollbacks = rb;
                bestActions = actions;
            }
        }
        long victim = cycle.threadIds().get(best);
        rollbacks.merge(victim, 1, Integer::sum);
        // edges[i] starts at threadIds[i], so its fromName is the victim's name.
        WaitEdge out = cycle.edges().get(best);
        RecoveryResult result = new RecoveryResult(victim, out.fromName(), RecoveryMode.KILL_VICTIM, null);
        ctx.signalRecovery(victim, result);
        return Optional.of(result);
    }
}
