package playground.deadlock;

import playground.core.RecoveryMode;
import playground.core.RecoveryPolicy;
import playground.core.ScenarioContext;

import java.util.Locale;

/** Maps the run's "recovery" param to a {@link RecoveryPolicy}. */
public final class RecoveryPolicies {

    private RecoveryPolicies() {
    }

    public static RecoveryPolicy of(RecoveryMode mode) {
        return switch (mode) {
            case NONE -> new NoRecoveryPolicy();
            case KILL_VICTIM -> new KillVictimPolicy();
            case PREEMPT -> new PreemptPolicy();
        };
    }

    /** Reads {@code ctx.params().get("recovery")}; absent or unknown means NONE. */
    public static RecoveryMode modeOf(ScenarioContext ctx) {
        Object v = ctx.params().get("recovery");
        if (v == null) return RecoveryMode.NONE;
        try {
            return RecoveryMode.valueOf(String.valueOf(v).trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return RecoveryMode.NONE;
        }
    }
}
