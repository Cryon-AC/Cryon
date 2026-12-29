package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/** How many rockets a client that has answered so much may have, and surely has. */
class RocketsTest {

    private final Rockets rockets = new Rockets();

    private void assertRockets(int least, int most, long acked) {
        assertEquals(least, rockets.least(acked), "least at " + acked);
        assertEquals(most, rockets.most(acked), "most at " + acked);
    }

    @Test
    void aRocketMayComeWithTheAnswerBeforeItAndIsThereWithTheNext() {
        rockets.came(7, 5L);
        assertRockets(0, 0, 4L);
        assertRockets(0, 1, 5L);
        assertRockets(1, 1, 6L);
    }

    @Test
    void oneTakenAwayMayStayUntilTheNextAnswer() {
        rockets.came(7, 5L);
        rockets.came(8, 6L);
        rockets.went(7, 9L);
        assertRockets(2, 2, 8L);
        assertRockets(1, 2, 9L);
        assertRockets(1, 1, 10L);
    }

    @Test
    void theSameRocketCountsOnce() {
        rockets.came(7, 5L);
        rockets.came(7, 6L);
        rockets.went(9, 6L);
        assertRockets(1, 1, 8L);
    }

    @Test
    void anotherWorldHasNone() {
        rockets.came(7, 5L);
        rockets.came(8, 5L);
        rockets.allWent(8L);
        assertRockets(0, 0, 9L);
    }

    /** A server that sends no end of them: the newest are kept. */
    @Test
    void itHoldsABoundedNumber() {
        for (int i = 0; i < 1000; i++) {
            rockets.came(i, 5L);
        }
        assertRockets(32, 32, 6L);
    }
}
