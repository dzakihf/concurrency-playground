package playground.bankers;

import java.util.ArrayList;
import java.util.List;

/**
 * Banker's algorithm (Silberschatz, deadlock AVOIDANCE) as a pure function.
 *
 * Avoidance vs detection: avoidance needs each process to declare its maximum claim in advance and
 * only lets the system enter states that are provably "safe" (some order exists in which every
 * process can finish). Detection lets the system run freely and only later looks for a deadlock
 * (e.g. a cycle in the wait-for graph) and then recovers. This class answers the avoidance question:
 * "is this state safe?"
 */
public final class BankersAlgorithm {
    private BankersAlgorithm() {
    }

    /** @throws IllegalArgumentException if the input is empty, ragged, negative or allocation exceeds max */
    public static BankersResponse analyze(int[] available, int[][] max, int[][] allocation) {
        validate(available, max, allocation);
        int n = max.length;          // number of processes
        int m = available.length;    // number of resource types

        // Need[i][j] = Max[i][j] - Allocation[i][j]: what process i may still request.
        int[][] need = new int[n][m];
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < m; j++) {
                need[i][j] = max[i][j] - allocation[i][j];
            }
        }

        // Step 1: Work = Available, Finish[i] = false for all i.
        int[] work = available.clone();
        boolean[] finish = new boolean[n];
        List<Integer> sequence = new ArrayList<>();
        List<BankersStep> steps = new ArrayList<>();

        // Step 2-3: scan processes 0..n-1 repeatedly. A process i can "finish" when Finish[i] is false
        // and Need[i] <= Work. It then returns everything it holds: Work += Allocation[i].
        boolean progress = true;
        while (progress && sequence.size() < n) {
            progress = false;
            for (int i = 0; i < n; i++) {
                if (finish[i]) {
                    continue;
                }
                int[] workBefore = work.clone();
                boolean granted = lessOrEqual(need[i], work);
                if (granted) {
                    for (int j = 0; j < m; j++) {
                        work[j] += allocation[i][j];
                    }
                    finish[i] = true;
                    sequence.add(i);
                    progress = true;
                }
                steps.add(new BankersStep(steps.size(), i, need[i].clone(), workBefore, granted,
                        work.clone(), finish.clone()));
            }
        }
        // Step 4: the state is safe iff every process could finish; the order they finished in is a
        // safe sequence. If a full pass grants nothing, the remaining processes may deadlock: unsafe.
        boolean safe = sequence.size() == n;
        return new BankersResponse(safe, sequence.stream().mapToInt(Integer::intValue).toArray(), need, steps);
    }

    private static boolean lessOrEqual(int[] a, int[] b) {
        for (int j = 0; j < a.length; j++) {
            if (a[j] > b[j]) {
                return false;
            }
        }
        return true;
    }

    private static void validate(int[] available, int[][] max, int[][] allocation) {
        if (available == null || max == null || allocation == null) {
            throw new IllegalArgumentException("available, max and allocation are required");
        }
        if (available.length == 0 || max.length == 0 || allocation.length == 0) {
            throw new IllegalArgumentException("available, max and allocation must not be empty");
        }
        if (max.length != allocation.length) {
            throw new IllegalArgumentException("max and allocation must have the same number of processes");
        }
        int m = available.length;
        for (int v : available) {
            if (v < 0) {
                throw new IllegalArgumentException("available must not contain negative numbers");
            }
        }
        for (int i = 0; i < max.length; i++) {
            if (max[i] == null || allocation[i] == null || max[i].length != m || allocation[i].length != m) {
                throw new IllegalArgumentException("every row of max and allocation must have " + m + " columns");
            }
            for (int j = 0; j < m; j++) {
                if (max[i][j] < 0 || allocation[i][j] < 0) {
                    throw new IllegalArgumentException("max and allocation must not contain negative numbers");
                }
                if (allocation[i][j] > max[i][j]) {
                    throw new IllegalArgumentException("allocation exceeds max for process " + i + ", resource " + j);
                }
            }
        }
    }
}
