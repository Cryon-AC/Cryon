package com.rajozost.anticheat.core.check.automine;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoMineE's own arithmetic: a yaw is never wrapped, so a player who turned around often has a large one. */
class MiddleWalkTest {

    private static final int[] WHOLE_TURNS = {0, 1, -1, 27, -27, 28, -28, 100, -1_000, 2_000};

    private static int[] windows(int wholeTurns, double off) {
        Random random = new Random(wholeTurns);
        MiddleWalk walk = new MiddleWalk();
        int[] ended = new int[3];
        double x = 100.3D;
        double z = -40.6D;
        for (int i = 0; i < 20_000; i++) {
            int dx = random.nextInt(3) - 1;
            int dz = dx == 0 ? random.nextBoolean() ? 1 : -1 : random.nextInt(3) - 1;
            double middleX = Math.floor(x) + 0.5D + dx - x;
            double middleZ = Math.floor(z) + 0.5D + dz - z;
            double yaw = Math.toDegrees(Math.atan2(-middleX, middleZ)) + (random.nextBoolean() ? off : -off);
            x += 0.05D + 0.1D * random.nextDouble();
            z += 0.1D * random.nextDouble();
            ended[walk.tick(x, z, (float) (yaw + 360.0D * wholeTurns))]++;
        }
        return ended;
    }

    /** The most a float of so many degrees is rounded by. */
    private static double rounded(int wholeTurns) {
        return Math.ulp(360.0F * (Math.abs(wholeTurns) + 1)) / 2.0D;
    }

    @Test
    void aTenthOfADegreeCountsAtAnyYaw() {
        for (int turns : WHOLE_TURNS) {
            int[] ended = windows(turns, 0.099D - rounded(turns));
            assertTrue(ended[MiddleWalk.LED] > 1_500, turns + " turns: " + ended[MiddleWalk.LED]);
            assertEquals(0, ended[MiddleWalk.FREE], turns + " turns");
        }
    }

    @Test
    void moreDoesNot() {
        for (int turns : WHOLE_TURNS) {
            int[] ended = windows(turns, 0.101D + rounded(turns));
            assertEquals(0, ended[MiddleWalk.LED], turns + " turns");
            assertTrue(ended[MiddleWalk.FREE] > 1_500, turns + " turns: " + ended[MiddleWalk.FREE]);
        }
    }
}
