package com.hizeric.battlegrounds.arena.restore;

/**
 * Outcome and cost of one arena restore. {@link #mainThreadNanos()} is the time the server's main
 * thread actually spent inside the engine, which is the number that matters for TPS; compare it to
 * {@link #wallNanos()} to see how much of the work ran off-thread.
 */
public record RestoreResult(Outcome outcome, String reason, int chunks, int rounds,
                            long blocksWritten, int blockEntitiesRestored, int blockEntityIssues,
                            long cellsCompared, long cellsSkipped, int loadRetries, int scanRetries,
                            long mainThreadNanos, long wallNanos, int nmsSections) {

    public enum Outcome { SUCCESS, FAILED, CANCELLED, REJECTED }

    public boolean success() {
        return outcome == Outcome.SUCCESS;
    }

    public double mainThreadMillis() {
        return mainThreadNanos / 1_000_000.0;
    }

    public double wallMillis() {
        return wallNanos / 1_000_000.0;
    }

    @Override
    public String toString() {
        return outcome + (reason == null ? "" : " (" + reason + ")") + ": " + chunks + " chunks, "
                + rounds + " round(s), " + blocksWritten + " blocks written, " + blockEntitiesRestored
                + " block entities restored, " + nmsSections + " section(s) via NMS, " + cellsCompared + " cells read + " + cellsSkipped
                + " skipped, main thread " + String.format("%.1f", mainThreadMillis()) + " ms of "
                + String.format("%.1f", wallMillis()) + " ms wall";
    }
}
