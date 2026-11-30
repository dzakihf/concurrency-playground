package playground.deadlock;

import playground.core.DeadlockCycle;
import playground.core.RecoveryMode;
import playground.core.RecoveryPolicy;
import playground.core.RecoveryResult;
import playground.core.ScenarioContext;
import playground.core.WaitEdge;

import java.util.Optional;

/**
 * PREEMPT (Bab 7: recovery by resource preemption). Take one resource away from the thread that owns it
 * and give it to the thread that waits for it; the owner is rolled back to a safe state and re-requests
 * the resource later.
 *
 * <p><b>Which resource?</b> Every edge {@code A -(r)-> B} on the cycle says "B owns r and A wants it".
 * We preempt the resource whose owner has done the least work ({@link ScenarioContext#completedActions};
 * ties: highest thread id = youngest owner), so the least work is rolled back.
 *
 * <p><b>How?</b> A {@code ReentrantLock} can only be released by its owner, so we cannot rip it away from
 * outside. Instead the owner is interrupted via {@link ScenarioContext#signalRecovery} with the resource
 * name; per the recovery protocol it releases the locks it holds (its rollback) and requests them again
 * after a short back-off. The waiting thread A then acquires {@code r} and the cycle is broken.
 *
 * <p>Starvation applies here too: if the same owner is always the cheapest it is always preempted, so,
 * like {@link KillVictimPolicy}, the number of earlier preemptions comes first in the cost.
 */
public final class PreemptPolicy implements RecoveryPolicy {

    /** How often each owner was already preempted (one policy instance per run); part of the cost. */
    private final java.util.Map<Long, Integer> rollbacks = new java.util.HashMap<>();

    @Override
    public RecoveryMode mode() {
        return RecoveryMode.PREEMPT;
    }

    @Override
    public Optional<RecoveryResult> recover(DeadlockCycle cycle, ScenarioContext ctx) {
        WaitEdge chosen = null;
        int chosenRollbacks = Integer.MAX_VALUE;
        long chosenActions = Long.MAX_VALUE;
        for (WaitEdge e : cycle.edges()) {
            int rb = rollbacks.getOrDefault(e.to(), 0);
            long actions = ctx.completedActions(e.to());
            if (chosen == null || rb < chosenRollbacks
                    || (rb == chosenRollbacks && (actions < chosenActions
                        || (actions == chosenActions && e.to() > chosen.to())))) {
                chosen = e;
                chosenRollbacks = rb;
                chosenActions = actions;
            }
        }
        if (chosen == null) return Optional.empty();
        rollbacks.merge(chosen.to(), 1, Integer::sum);
        RecoveryResult result = new RecoveryResult(chosen.to(), chosen.toName(), RecoveryMode.PREEMPT, chosen.resource());
        ctx.signalRecovery(chosen.to(), result);
        return Optional.of(result);
    }
}
