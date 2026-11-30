package playground.deadlock;

import org.junit.jupiter.api.Test;
import playground.core.DeadlockCycle;
import playground.core.RecoveryMode;
import playground.core.RecoveryResult;
import playground.core.ScenarioContext;
import playground.core.WaitEdge;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

/** Victim / resource selection of the recovery policies, with a fake context. */
class RecoveryPolicyTest {

    /** Minimal ScenarioContext: completed actions per thread, records signalRecovery calls. */
    private static ScenarioContext fakeCtx(Map<Long, Long> actions, Map<String, Object> params, List<RecoveryResult> signals) {
        return (ScenarioContext) Proxy.newProxyInstance(ScenarioContext.class.getClassLoader(),
                new Class<?>[]{ScenarioContext.class}, (proxy, m, args) -> switch (m.getName()) {
                    case "completedActions" -> actions.getOrDefault((Long) args[0], 0L);
                    case "signalRecovery" -> {
                        signals.add((RecoveryResult) args[1]);
                        yield null;
                    }
                    case "params" -> params;
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    /** Cycle 1 -(a)-> 2 -(b)-> 3 -(c)-> 1: thread 1 owns c, 2 owns a, 3 owns b. */
    private static DeadlockCycle cycle123() {
        return new DeadlockCycle(List.of(1L, 2L, 3L), List.of(
                new WaitEdge(1, "t1", 2, "t2", "a"),
                new WaitEdge(2, "t2", 3, "t3", "b"),
                new WaitEdge(3, "t3", 1, "t1", "c")));
    }

    @Test
    void noneDoesNothing() {
        List<RecoveryResult> signals = new ArrayList<>();
        Optional<RecoveryResult> r = new NoRecoveryPolicy().recover(cycle123(), fakeCtx(Map.of(), Map.of(), signals));
        assertTrue(r.isEmpty());
        assertTrue(signals.isEmpty());
    }

    @Test
    void killVictimPicksFewestActions() {
        List<RecoveryResult> signals = new ArrayList<>();
        Optional<RecoveryResult> r = new KillVictimPolicy().recover(cycle123(),
                fakeCtx(Map.of(1L, 5L, 2L, 1L, 3L, 9L), Map.of(), signals));
        assertEquals(new RecoveryResult(2, "t2", RecoveryMode.KILL_VICTIM, null), r.orElseThrow());
        assertEquals(List.of(r.get()), signals);
    }

    @Test
    void killVictimTieGoesToYoungestThread() {
        List<RecoveryResult> signals = new ArrayList<>();
        Optional<RecoveryResult> r = new KillVictimPolicy().recover(cycle123(),
                fakeCtx(Map.of(1L, 2L, 2L, 2L, 3L, 2L), Map.of(), signals));
        assertEquals(3L, r.orElseThrow().victimId());
        assertEquals("t3", r.get().victimName());
    }

    @Test
    void preemptTakesTheResourceOfTheCheapestOwner() {
        List<RecoveryResult> signals = new ArrayList<>();
        // Thread 3 has done the least work; it owns "b" (edge 2 -(b)-> 3).
        Optional<RecoveryResult> r = new PreemptPolicy().recover(cycle123(),
                fakeCtx(Map.of(1L, 4L, 2L, 6L, 3L, 0L), Map.of(), signals));
        assertEquals(new RecoveryResult(3, "t3", RecoveryMode.PREEMPT, "b"), r.orElseThrow());
        assertEquals(List.of(r.get()), signals);
    }

    @Test
    void selfWaitCycle() {
        DeadlockCycle self = new DeadlockCycle(List.of(4L), List.of(new WaitEdge(4, "t4", 4, "t4", "m")));
        List<RecoveryResult> signals = new ArrayList<>();
        assertEquals(4L, new KillVictimPolicy().recover(self, fakeCtx(Map.of(), Map.of(), signals)).orElseThrow().victimId());
        assertEquals("m", new PreemptPolicy().recover(self, fakeCtx(Map.of(), Map.of(), signals)).orElseThrow().resource());
    }

    @Test
    void modeFromParams() {
        List<RecoveryResult> s = new ArrayList<>();
        assertEquals(RecoveryMode.NONE, RecoveryPolicies.modeOf(fakeCtx(Map.of(), Map.of(), s)));
        assertEquals(RecoveryMode.KILL_VICTIM, RecoveryPolicies.modeOf(fakeCtx(Map.of(), Map.of("recovery", "KILL_VICTIM"), s)));
        assertEquals(RecoveryMode.PREEMPT, RecoveryPolicies.modeOf(fakeCtx(Map.of(), Map.of("recovery", "PREEMPT"), s)));
        assertEquals(RecoveryMode.NONE, RecoveryPolicies.modeOf(fakeCtx(Map.of(), Map.of("recovery", "bogus"), s)));
        for (RecoveryMode m : RecoveryMode.values()) assertEquals(m, RecoveryPolicies.of(m).mode());
    }
}
