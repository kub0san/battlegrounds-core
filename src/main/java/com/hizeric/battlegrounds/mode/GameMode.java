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

    /**
     * A player finished Paper's respawn lifecycle outside a round. Used to complete a session
     * recovery that could not restore health while the player was dead.
     */
    default void onPostRespawn(Player player) {
    }

    /** Last chance to restore player state and release round state on plugin shutdown. */
    default void onDisable() {
    }

    /**
     * Pre-join gate, consulted before teleport/roster admission. Return false to deny the join
     * (the mode is responsible for telling the player why).
     */
    default boolean canJoin(Player player) {
        return true;
    }

    /**
     * A join that passed {@link #canJoin} failed afterwards (teleport, deployment, admission)
     * before the roster join. Modes that captured state in {@code canJoin} must discard that
     * just-made capture here, without applying it, so it cannot overwrite newer state later.
     * Rollback paths after a roster join do not use this: they restore the capture instead.
     */
    default void discardJoinCapture(Player player) {
    }

    /** A player connected to the server (distinct from round {@link #onJoin}). */
    default void onServerJoin(Player player) {
    }

    /** The plugin enabled; recover any state left by a previous lifecycle. */
    default void onEnable() {
    }

    /** Extra early-end condition; the time limit always ends a round regardless. */
    default boolean isRoundComplete(Round round) {
        return false;
    }

    default void onRoundEnd(RoundResult result) {
    }
}
