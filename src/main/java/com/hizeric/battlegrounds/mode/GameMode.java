package com.hizeric.battlegrounds.mode;

import com.hizeric.battlegrounds.round.Round;
import com.hizeric.battlegrounds.round.RoundResult;
import org.bukkit.entity.Player;

/**
 * The thin seam between the round lifecycle and game-specific rules. The round owns phases, the
 * clock, the roster and the restore boundary; a mode decides only what differs between modes.
 */
public interface GameMode {

    String id();

    default void onRoundStart(Round round) {
    }

    default void onJoin(Round round, Player player) {
    }

    default void onQuit(Round round, Player player) {
    }

    default EliminationDecision onElimination(Round round, Player player) {
        return EliminationDecision.RESPAWN;
    }

    /** Extra early-end condition; the time limit always ends a round regardless. */
    default boolean isRoundComplete(Round round) {
        return false;
    }

    default void onRoundEnd(RoundResult result) {
    }
}
