package com.hizeric.battlegrounds.mode;

/** What happens to a player who died in an active round. */
public enum EliminationDecision {
    /** Stay in the round and return to the arena spawn. */
    RESPAWN,
    /** Leave the round; the player is sent back to the hub. */
    ELIMINATE
}
