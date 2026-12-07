package com.hizeric.battlegrounds.round;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RoundClockTest {

    @Test
    void countsDownOnlyWhenNotPaused() {
        RoundClock clock = new RoundClock();
        clock.reset(10);

        clock.tick(0, true, 3);
        assertEquals(10, clock.secondsRemaining());
        assertFalse(clock.isCounting());

        clock.tick(1, true, 3);
        assertEquals(9, clock.secondsRemaining());
        assertTrue(clock.isCounting());
    }

    @Test
    void entersWarningAndEnds() {
        RoundClock clock = new RoundClock();
        clock.reset(5);
        for (int i = 0; i < 3; i++) clock.tick(1, true, 2);
        assertEquals(RoundClock.Phase.WARNING, clock.phase());
        clock.tick(1, true, 2);
        clock.tick(1, true, 2);
        assertEquals(RoundClock.Phase.ENDED, clock.phase());
    }

    @Test
    void warningIsClampedBelowTheDuration() {
        RoundClock clock = new RoundClock();
        clock.reset(60);
        clock.tick(1, true, 300);
        // Effective warning is min(300, 59): the first tick lands on 59 and enters WARNING,
        // never starting the round already in WARNING at second 60.
        assertEquals(RoundClock.Phase.WARNING, clock.phase());
    }

    @Test
    void setRemainingClampsToCapturedDuration() {
        RoundClock clock = new RoundClock();
        clock.reset(30);

        clock.setRemaining(999, 5);
        assertEquals(30, clock.secondsRemaining());

        clock.setRemaining(-4, 5);
        assertEquals(0, clock.secondsRemaining());
        assertEquals(RoundClock.Phase.ENDED, clock.phase());
    }
}
