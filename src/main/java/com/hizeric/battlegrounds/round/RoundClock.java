package com.hizeric.battlegrounds.round;

/**
 * The round clock. Duration is captured at reset; the warning threshold and the pause rule are
 * supplied by the caller on each tick.
 *
 * <p>Pure decision seam: no Bukkit, no scheduler.</p>
 */
public final class RoundClock {

    public enum Phase { RUNNING, WARNING, ENDED }

    private static final int DEFAULT_DURATION_SECONDS = 1200;
    private static final int DEFAULT_WARNING_SECONDS = 15;

    private int roundSeconds;
    private int secondsRemaining;
    private Phase phase = Phase.RUNNING;
    private boolean counting;

    public RoundClock() {
        reset(DEFAULT_DURATION_SECONDS);
    }

    public int secondsRemaining() {
        return secondsRemaining;
    }

    public Phase phase() {
        return phase;
    }

    /** @return true when the last {@link #tick} advanced the clock. */
    public boolean isCounting() {
        return counting;
    }

    public int roundSeconds() {
        return roundSeconds;
    }

    /**
     * Advances one scheduled second.
     *
     * @param deployed       players currently in the arena
     * @param pauseWhenEmpty whether an empty arena pauses the clock
     * @param warningSeconds requested warning threshold
     * @return the phase after this tick
     */
    public Phase tick(int deployed, boolean pauseWhenEmpty, int warningSeconds) {
        if (phase == Phase.ENDED) {
            counting = false;
            return phase;
        }
        if (pauseWhenEmpty && deployed <= 0) {
            counting = false;
            return phase;
        }
        counting = true;
        secondsRemaining = Math.max(0, secondsRemaining - 1);
        int warning = effectiveWarning(warningSeconds);
        if (secondsRemaining <= 0) {
            phase = Phase.ENDED;
        } else if (secondsRemaining <= warning) {
            phase = Phase.WARNING;
        } else {
            phase = Phase.RUNNING;
        }
        return phase;
    }

    /** Round start / next-round reset. Captures the duration. */
    public void reset(int durationSeconds) {
        roundSeconds = Math.max(1, durationSeconds);
        secondsRemaining = roundSeconds;
        phase = Phase.RUNNING;
        counting = false;
    }

    /** Admin "set remaining time". Clamps to [0, round duration captured at reset]. */
    public void setRemaining(int seconds, int warningSeconds) {
        secondsRemaining = Math.max(0, Math.min(roundSeconds, seconds));
        int warning = effectiveWarning(warningSeconds);
        if (secondsRemaining <= 0) {
            phase = Phase.ENDED;
        } else if (secondsRemaining <= warning) {
            phase = Phase.WARNING;
        } else {
            phase = Phase.RUNNING;
        }
    }

    /** The warning can never exceed the round: at most one second of RUNNING is guaranteed. */
    private int effectiveWarning(int warningSeconds) {
        return Math.min(warningSeconds, Math.max(1, roundSeconds - 1));
    }
}
