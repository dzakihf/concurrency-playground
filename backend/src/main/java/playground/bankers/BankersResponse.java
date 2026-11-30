package playground.bankers;

import java.util.List;

/** Result of the safety algorithm. {@code sequence} is partial when {@code safe} is false. */
public record BankersResponse(boolean safe, int[] sequence, int[][] need, List<BankersStep> steps) {
}
