package com.hizeric.battlegrounds.round;

import java.util.Set;
import java.util.UUID;

/**
 * Immutable summary of one finished round, handed to the game mode before the active roster is
 * discarded.
 */
public record RoundResult(int roundNumber, EndReason reason, Set<UUID> participants,
                          long endedAtEpochMillis) {

    public RoundResult {
        participants = participants == null ? Set.of() : Set.copyOf(participants);
    }
}
