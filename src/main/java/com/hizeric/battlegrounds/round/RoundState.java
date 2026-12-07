package com.hizeric.battlegrounds.round;

/** Lifecycle of a battleground round. */
public enum RoundState {
    /** No live round; the arena is ready (or absent). */
    IDLE,
    /** Fighting; the round timer is counting. */
    RUNNING,
    /** The arena is reconciling after a round end or at startup. */
    RESTORING,
    /** A restore failed; deployment stays disabled until an admin retries. */
    LOCKED
}
