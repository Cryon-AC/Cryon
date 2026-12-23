package com.rajozost.anticheat.spigot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** {@link SafePlace} as {@code WallService.guard} drives it: one client tick per server tick, judged three late. */
class SafePlaceTest {

    private static final Object WORLD = new Object();
    private static final int LATE = 3;
    /** Server ticks a failure holds the place (1 s). */
    private static final int HOLD = 20;

    private final SafePlace place = new SafePlace();
    private long tick;
    private long failedAt = Long.MIN_VALUE / 2;

    /** One server tick: the client's newest tick is at {@code y}; {@code fails}: the judged tick failed. */
    private void tick(double y, boolean ground, boolean fails) {
        tick++;
        if (fails) {
            failedAt = tick;
        }
        if (tick - failedAt <= HOLD) {
            place.drop();
            return;
        }
        place.judged(Math.max(0, tick - LATE));
        if (ground && !place.waiting()) {
            place.stand(WORLD, 0, y, 0, tick);
        }
    }

    private void stand(int ticks) {
        for (int i = 0; i < ticks; i++) {
            tick(64, true, false);
        }
        assertTrue(place.in(WORLD));
        assertEquals(64, place.y());
    }

    @Test
    void groundClaimedAtTheTopOfAJumpNeverBecomesSafe() {
        stand(10);
        double[] rise = {64.42, 64.75, 65.0, 65.17};
        for (double y : rise) {
            tick(y, false, false);
            assertEquals(64, place.y());
        }
        // Claims the ground at the top and stays: the first claim fails three ticks later, then every tick.
        for (int i = 0; i < 100; i++) {
            tick(65.25, true, i >= LATE);
            assertEquals(64, place.y(), "tick " + i);
        }
    }

    @Test
    void aFailureWithinTheThreeTicksDropsTheCandidate() {
        stand(10);
        // One claim in the air, wherever the candidate before it was in its wait.
        for (int phase = 0; phase < 8; phase++) {
            stand(HOLD + 10 + phase);
            tick(70, true, false);
            for (int i = 1; i <= LATE + HOLD + 5; i++) {
                tick(i < 5 ? 70 - i : 64, i >= 5, i == LATE);
                assertEquals(64, place.y(), "phase " + phase + ", " + i + " ticks after the claim");
            }
        }
    }

    @Test
    void aNormalLandingBecomesSafe() {
        stand(10);
        for (int i = 0; i < 8; i++) {
            tick(60, false, false);
        }
        assertEquals(64, place.y());
        for (int i = 0; i < 2 * LATE + 2; i++) {
            tick(50, true, false);
        }
        assertEquals(50, place.y());
    }

    @Test
    void aPlaceTheServerChoseIsSafeAtOnceAndDropsTheCandidate() {
        Object nether = new Object();
        assertFalse(place.in(WORLD));
        place.stand(WORLD, 1, 64, 1, 5);
        place.put(nether, 8, 70, 8);
        place.judged(100);
        assertTrue(place.in(nether));
        assertFalse(place.in(WORLD));
        assertEquals(70, place.y());
    }
}
