package com.hizeric.battlegrounds.mode;

/** The one mode implemented now: players respawn and the round ends on time or by admin. */
public final class RespawnMode implements GameMode {

    @Override
    public String id() {
        return "respawn";
    }
}
