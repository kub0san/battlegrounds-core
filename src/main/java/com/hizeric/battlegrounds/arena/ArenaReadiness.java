package com.hizeric.battlegrounds.arena;

/** Whether the active map can accept players. Separate from the round lifecycle state. */
public enum ArenaReadiness {
    /** No map or region configured. */
    UNCONFIGURED,
    /** A region exists but no snapshot has been captured for it. */
    NEEDS_SNAPSHOT,
    /** The snapshot validates against the current region and world. */
    READY,
    /** A snapshot exists but does not match the region/world, or cannot be read. */
    INVALID
}
