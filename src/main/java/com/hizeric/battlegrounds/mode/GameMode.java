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

    /**
     * Killer-aware elimination. Modes that need kill attribution override this; the default
     * delegates to {@link #onElimination(Round, Player)} so existing modes keep working.
     */
    default EliminationDecision onElimination(Round round, EliminationContext context) {
        return onElimination(round, context.victim());
    }

    /** Called after a participant respawns, before gameplay resumes for them. */
    default void onRespawn(Round round, Player player) {
    }

    /** Last chance to restore player state and release round state on plugin shutdown. */
    default void onDisable() {
    }

    /** Extra early-end condition; the time limit always ends a round regardless. */
    default boolean isRoundComplete(Round round) {
        return false;
    }

    default void onRoundEnd(RoundResult result) {
    }
}
