package com.hizeric.battlegrounds.round;

/** Why a round ended. */
public enum EndReason {
    /** The round clock reached zero. */
    TIME,
    /** An admin ended it. */
    ADMIN,
    /** The active game mode reported its victory/completion condition. */
    MODE
}
