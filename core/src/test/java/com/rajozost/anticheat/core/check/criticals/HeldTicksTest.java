package com.rajozost.anticheat.core.check.criticals;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HeldTicksTest {

    /**
     * A player who hits from the ground and rarely in the fall, on a line that shows a hold in 2 % of the ticks with an
     * attack and in 10 % of those without: the falls are held four times as often, and nobody held them.
     */
    @Test
    void attacksOnTheGroundDoNotMakeTheFallsSuspicious() {
        int over = 0;
        for (int seed = 0; seed < 200; seed++) {
            Random random = new Random(seed);
            HeldTicks ticks = new HeldTicks();
            for (int i = 0; i < 2400; i++) {
                boolean fell = i % 12 >= 7;
                boolean attacked = random.nextDouble() < (fell ? 0.05D : 0.9D);
                ticks.add(fell, attacked, random.nextDouble() < (attacked ? 0.02D : 0.1D));
                over += suspicious(ticks) ? 1 : 0;
            }
        }
        assertEquals(0, over);
    }

    @Test
    void heldFallsAreSuspicious() {
        for (int seed = 0; seed < 50; seed++) {
            Random random = new Random(seed);
            HeldTicks ticks = new HeldTicks();
            for (int i = 0; i < 600; i++) {
                int at = i % 12;
                ticks.add(at >= 7, random.nextInt(3) == 0, at == 8 || random.nextDouble() < 0.03D);
            }
            assertTrue(suspicious(ticks), "seed " + seed + ": " + ticks.sigmas());
        }
    }

    /** Falls on a bad line are forgotten once it has been good for a while, also by a player who only walks since. */
    @Test
    void onlyTicksOfTheSameTimeAreCompared() {
        Random random = new Random(1);
        HeldTicks ticks = new HeldTicks();
        for (int i = 0; i < 1200; i++) {
            ticks.add(i % 12 >= 7, false, random.nextInt(4) == 0);
        }
        assertTrue(ticks.heldFalling() > 40);
        for (int i = 0; i < HeldTicks.KEPT; i++) {
            ticks.add(false, false, false);
        }
        assertEquals(0, ticks.heldFalling());
        assertEquals(0.0D, ticks.sigmas());
    }

    private static boolean suspicious(HeldTicks ticks) {
        return ticks.heldFalling() >= CriticalsChecks.MIN_HELD && ticks.sigmas() >= CriticalsChecks.HELD_SIGMAS;
    }
}
