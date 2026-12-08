package com.hizeric.battlegrounds.round;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure round state: phase, round number, participant roster and clock. Bukkit side effects,
 * game-mode calls and arena restore orchestration live in {@code RoundService}.
 */
public final class Round {

    private final RoundClock clock;
    private final Set<UUID> participants = new LinkedHashSet<>();
    private RoundState state = RoundState.IDLE;
    private int number;

    public Round(RoundClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public RoundState state() {
        return state;
    }

    public int number() {
        return number;
    }

    public Set<UUID> participants() {
        return Collections.unmodifiableSet(participants);
    }

    public RoundClock clock() {
        return clock;
    }

    public boolean isParticipant(UUID player) {
        return participants.contains(player);
    }

    public boolean canJoin() {
        return state == RoundState.IDLE || state == RoundState.RUNNING;
    }

    /** IDLE -> RUNNING. Starts a new numbered round and resets the clock. */
    public boolean start(int durationSeconds) {
        if (state != RoundState.IDLE) return false;
        state = RoundState.RUNNING;
        number++;
        clock.reset(durationSeconds);
        return true;
    }

    /** Adds a participant, starting the round first when it is idle. */
    public boolean join(UUID player, int durationSeconds) {
        if (player == null || !canJoin()) return false;
        if (state == RoundState.IDLE && !start(durationSeconds)) return false;
        participants.add(player);
        return true;
    }

    public boolean leave(UUID player) {
        return participants.remove(player);
    }

    /**
     * RUNNING -> RESTORING. Returns one immutable result (or null when not running, which is the
     * duplicate-end guard) and clears the active roster.
     */
    public RoundResult end(EndReason reason) {
        if (state != RoundState.RUNNING) return null;
        RoundResult result = new RoundResult(number, reason, participants, System.currentTimeMillis());
        state = RoundState.RESTORING;
        participants.clear();
        return result;
    }

    /**
     * RUNNING -> IDLE for rolling back a start whose {@code onRoundStart} callback failed
     * before anyone joined. Refused once anyone is deployed.
     */
    public boolean abortStart() {
        if (state != RoundState.RUNNING || !participants.isEmpty()) return false;
        state = RoundState.IDLE;
        return true;
    }

    /** IDLE -> RESTORING, for the startup reconcile. */
    public boolean recover() {
        if (state != RoundState.IDLE) return false;
        state = RoundState.RESTORING;
        return true;
    }

    /** LOCKED -> RESTORING, for an admin retry. */
    public boolean retryRestore() {
        if (state != RoundState.LOCKED) return false;
        state = RoundState.RESTORING;
        return true;
    }

    /** RESTORING -> IDLE. Returns false for a late/duplicate completion. */
    public boolean restoreSucceeded() {
        if (state != RoundState.RESTORING) return false;
        state = RoundState.IDLE;
        participants.clear();
        return true;
    }

    /** RESTORING -> LOCKED. */
    public boolean restoreFailed() {
        if (state != RoundState.RESTORING) return false;
        state = RoundState.LOCKED;
        return true;
    }

    /** Ticks the clock only while a round is running. */
    public RoundClock.Phase tick(boolean pauseWhenEmpty, int warningSeconds) {
        if (state != RoundState.RUNNING) return clock.phase();
        return clock.tick(participants.size(), pauseWhenEmpty, warningSeconds);
    }
}
