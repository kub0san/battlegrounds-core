package com.hizeric.battlegrounds.round;

import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoundTest {

    @Test
    void abortStartOnlyWorksForAnEmptyRunningRound() {
        Round round = new Round(new RoundClock());

        assertFalse(round.abortStart());
        assertTrue(round.start(60));
        assertTrue(round.abortStart());
        assertEquals(RoundState.IDLE, round.state());

        assertTrue(round.join(UUID.randomUUID(), 60));
        assertFalse(round.abortStart());
    }

    @Test
    void joinFromIdleStartsRoundAndIncrementsNumber() {
        Round round = new Round(new RoundClock());
        UUID player = UUID.randomUUID();

        assertTrue(round.join(player, 120));

        assertEquals(RoundState.RUNNING, round.state());
        assertEquals(1, round.number());
        assertTrue(round.isParticipant(player));
        assertTrue(round.leave(player));
        assertFalse(round.isParticipant(player));
    }

    @Test
    void joinRefusedWhileRestoringOrLocked() {
        Round round = new Round(new RoundClock());
        assertTrue(round.recover());
        assertFalse(round.canJoin());
        assertFalse(round.join(UUID.randomUUID(), 120));
        assertTrue(round.restoreFailed());
        assertFalse(round.canJoin());
    }

    @Test
    void endReturnsOneImmutableResultAndClearsTheRoster() {
        Round round = new Round(new RoundClock());
        UUID player = UUID.randomUUID();
        round.join(player, 120);

        RoundResult result = round.end(EndReason.ADMIN);

        assertNotNull(result);
        assertEquals(Set.of(player), result.participants());
        assertEquals(1, result.roundNumber());
        assertEquals(EndReason.ADMIN, result.reason());
        assertTrue(round.participants().isEmpty());
        assertNull(round.end(EndReason.TIME));
    }

    @Test
    void restoreCompletionOpensExactlyOnce() {
        Round round = new Round(new RoundClock());
        round.recover();

        assertTrue(round.restoreSucceeded());
        assertFalse(round.restoreSucceeded());
        assertEquals(RoundState.IDLE, round.state());
    }

    @Test
    void restoreFailureLocksAndRetryReturnsToRestoring() {
        Round round = new Round(new RoundClock());
        round.recover();

        assertTrue(round.restoreFailed());
        assertEquals(RoundState.LOCKED, round.state());
        assertTrue(round.retryRestore());
        assertEquals(RoundState.RESTORING, round.state());
    }

    @Test
    void tickOnlyAdvancesWhileRunning() {
        Round round = new Round(new RoundClock());
        round.join(UUID.randomUUID(), 120);
        round.end(EndReason.ADMIN);

        round.tick(true, 5);

        assertEquals(120, round.clock().secondsRemaining());
    }
}
