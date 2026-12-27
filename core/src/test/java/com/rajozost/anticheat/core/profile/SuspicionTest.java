package com.rajozost.anticheat.core.profile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SuspicionTest {

    private static final long HOUR = 3_600_000L;
    private static final long DAY = 24L * HOUR;

    /** An hour of play that showed {@code fights}. */
    private static Suspicion.Session hour(double fights, long began) {
        return new Suspicion.Session(fights, false, began, began + HOUR);
    }

    @Test
    void honestSessionsAreNoCredit() {
        Suspicion player = Suspicion.NONE;
        for (int day = 1; day <= 100; day++) {
            player = player.with(hour(-3.0D, day * DAY));
        }
        assertEquals(0.0D, player.at(101L * DAY).earlier);
        assertEquals(0.0D, player.at(101L * DAY).last);
    }

    @Test
    void sessionsAddUpToTheMost() {
        Suspicion player = Suspicion.NONE;
        double before = 0.0D;
        for (int day = 1; day <= 5; day++) {
            player = player.with(hour(1.5D, day * DAY));
            double now = player.at(day * DAY + 2L * HOUR).earlier;
            assertTrue(now > before + 0.7D, day + ": " + now);
            before = now;
        }
        player = player.with(hour(400.0D, 6L * DAY));
        assertEquals(6.0D, player.at(6L * DAY + 2L * HOUR).earlier, 0.02D);
    }

    @Test
    void itFadesAndIsForgotten() {
        Suspicion player = Suspicion.NONE.with(hour(50.0D, DAY));
        long left = DAY + HOUR;
        assertEquals(3.0D, player.at(left + 14L * DAY).earlier, 1.0E-9D);
        assertEquals(1.5D, player.at(left + 28L * DAY).earlier, 1.0E-9D);
        assertEquals(0.0D, player.at(left + 36L * DAY).earlier);
    }

    /** Whoever leaves and comes right back plays the same session, so its fights go on. */
    @Test
    void aRelogGoesOnWithTheSession() {
        Suspicion player = Suspicion.NONE.with(hour(1.0D, DAY));
        Suspicion back = player.at(DAY + HOUR + 60_000L);
        assertEquals(1.0D, back.last);
        assertEquals(0.0D, back.earlier);
        player = player.with(hour(1.5D, DAY + HOUR + 60_000L));
        assertEquals(2.5D, player.at(DAY + 2L * HOUR + 120_000L).last);
    }

    @Test
    void aReportUsesUpWhatWasBefore() {
        Suspicion player = Suspicion.NONE.with(hour(50.0D, DAY));
        player = player.with(new Suspicion.Session(0.2D, true, 2L * DAY, 2L * DAY + HOUR));
        assertEquals(0.0D, player.earlier);
        assertEquals(0.2D, player.last);
    }

    /** The server's clock was set back. */
    @Test
    void aClockThatGoesBackAddsNothing() {
        Suspicion player = Suspicion.NONE.with(hour(2.0D, 10L * DAY));
        assertEquals(2.0D, player.at(5L * DAY).last);
        assertEquals(0.0D, player.at(5L * DAY).earlier);
    }
}
