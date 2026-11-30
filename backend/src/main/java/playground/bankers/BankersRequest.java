package playground.bankers;

/** Body of POST /api/bankers. Rows of max/allocation are processes, columns are resource types. */
public record BankersRequest(int[] available, int[][] max, int[][] allocation) {
}
