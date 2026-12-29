package com.rajozost.anticheat.core.latency;

import com.rajozost.anticheat.core.util.Stamps;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TickDueTest {

    private static final long MS = 1_000_000L;
    private static final long PING = 40 * MS;

    private final TickDue due = new TickDue();
    private long now;

    /** Tick {@code n} of a client whose clock began at 0: it arrives {@code lateMs} after its turn. */
    private void tick(int n, double lateMs) {
        double at = n * 50 + lateMs;
        due.onAnswer((long) ((at - 1) * MS), PING);
        now = (long) (at * MS);
        due.onTick(now, true, false);
    }

    private double errorMs(int n) {
        return (due.dueNanos() - n * 50 * MS) / 1e6;
    }

    @Test
    void aLateTickWasDueWhenItsTurnCame() {
        Random random = new Random(1);
        for (int n = 1; n <= 200; n++) {
            tick(n, 20 + random.nextInt(8));
        }
        // Everything is 20 ms away, and the work (1 ms) came before the flying packet.
        assertEquals(19, errorMs(200), 1.5);
        tick(201, 20 + 180);
        assertEquals(19, errorMs(201), 1.5, "a lost packet or a frozen frame does not move the clock");
        assertTrue(due.marginNanos() < 25 * MS, "margin " + due.marginNanos());
    }

    @Test
    void nothingIsKnownAtFirstAndFarBehind() {
        for (int n = 1; n < 40; n++) {
            tick(n, 20);
            assertEquals(Stamps.NEVER, due.dueNanos());
        }
        for (int n = 40; n < 100; n++) {
            tick(n, 20);
        }
        tick(100, 20 + 300);
        assertEquals(Stamps.NEVER, due.dueNanos(), "the client may have lost ticks");
        due.onTick(5_050 * MS, false, false);
        assertEquals(Stamps.NEVER, due.dueNanos(), "ticks that were not sent");
    }

    /** An upload that starts while a 1.9+ client stands still keeps every tick after it waiting, and the answers too. */
    @Test
    void aClockLostWhileTheLineFillsWaitsForAFastAnswer() {
        for (int n = 1; n <= 100; n++) {
            tick(n, 20);
        }
        long at = 6_000 * MS;
        due.onTick(at, false, false);
        for (int n = 1; n <= 100; n++) {
            due.onAnswer(at + (n * 50 - 1) * MS, PING + 130 * MS);
            due.onTick(at + n * 50 * MS, true, false);
            assertEquals(Stamps.NEVER, due.dueNanos(), "nothing shows how long the ticks wait");
        }
        for (int n = 101; n <= 105; n++) {
            due.onAnswer(at + (n * 50 - 1) * MS, PING);
            due.onTick(at + n * 50 * MS, true, false);
        }
        assertTrue(due.dueNanos() != Stamps.NEVER);
    }

    /** Two ticks in every frame of 100 ms: the second is in time by the server's clock and late by the client's. */
    @Test
    void aFrameWithTwoTicksDoesNotShowTheClock() {
        int n = 1;
        for (; n <= 100; n++) {
            tick(n, 20);
        }
        for (; n <= 120; n += 2) {
            double frame = (n + 1) * 50 + 20 + 15; // both run in a frame that began 15 ms late
            due.onAnswer((long) ((frame - 1) * MS), PING);
            due.onTick((long) (frame * MS), true, false);
            due.onTick((long) ((frame + 1) * MS), true, false);
            assertEquals(19, errorMs(n + 1), 1.5);
        }
    }

    @Test
    void theMarginFollowsHowLateTheTicksAre() {
        for (int n = 1; n <= 600; n++) {
            tick(n, 20 + (n % 4 == 0 ? 0 : 60));
        }
        assertEquals(35 * MS, due.marginNanos());
        for (int n = 601; n <= 800; n++) {
            tick(n, 20 + (n % 8 == 0 ? 0 : 120));
        }
        assertEquals(Stamps.NEVER, due.dueNanos(), "a line that rarely lets a tick through in time");
    }

    /** An upload lets two ticks through at once now and then, a hold several. */
    @Test
    void aFullUploadIsSteadyAlsoWithTwoTicksAtOnce() {
        for (int n = 1; n <= 100; n++) {
            tick(n, 20);
        }
        for (int n = 101; n <= 120; n++) {
            tick(n, 20 + 180 + (n % 2 == 0 ? 0 : 45));
            assertEquals(n % 2 == 0 ? 180 : 225, due.steadyLateNanos(now) / (double) MS, 1.5);
        }
        for (int n = 121; n <= 123; n++) {
            tick(n, 20 + 180 + (123 - n) * 50);
            assertEquals(180.0D, due.steadyLateNanos(now) / (double) MS, n < 123 ? 105.0D : 1.5D, "a hitch on a full line");
        }
        for (int n = 124; n <= 130; n++) {
            tick(n, 20 + (130 - n) * 50);
        }
        assertEquals(0L, due.steadyLateNanos(now), "held and let go");
        for (int n = 131; n <= 134; n++) {
            tick(n, 20 + 180);
        }
        assertEquals(0L, due.steadyLateNanos(now), "right after it");
        for (int n = 135; n <= 150; n++) {
            tick(n, 20 + 180);
        }
        assertEquals(180.0D, due.steadyLateNanos(now + 40 * MS) / (double) MS, 1.5D);
        assertEquals(230.0D, due.steadyLateNanos(now + 100 * MS) / (double) MS, 1.5D, "the next tick has not come");
    }
}
