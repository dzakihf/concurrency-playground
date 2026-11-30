package playground.bankers;

/**
 * One check of the safety algorithm: "can process {@code process} finish with the current Work?"
 * {@code finish} is the Finish[] vector after this step.
 */
public record BankersStep(int index, int process, int[] need, int[] workBefore, boolean granted,
                          int[] workAfter, boolean[] finish) {
}
