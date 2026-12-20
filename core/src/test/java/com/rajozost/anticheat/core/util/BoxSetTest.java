package com.rajozost.anticheat.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

class BoxSetTest {

    /** A ring of 17+ boats far from the query no longer makes every box crowded (the old 16-box cap did). */
    @Test
    void manyFarBoxesDoNotCrowdANearQuery() {
        BoxSet set = new BoxSet();
        for (int k = 0; k < 64; k++) {
            double a = k * Math.PI * 2 / 64;
            double x = Math.cos(a) * 7;
            double z = Math.sin(a) * 7;
            set.add(x - 0.75, 0, z - 0.75, x + 0.75, 0.6, z + 0.75);
        }
        assertEquals(64, set.size());
        assertFalse(set.merged());
        assertFalse(set.overlaps(-0.3, 0, -0.3, 0.3, 1.8, 0.3));
        assertTrue(set.overlaps(6.5, 0, -0.3, 7.1, 1.8, 0.3));
    }

    @Test
    void matchesBruteForceAndNeverMissesBeyondTheExactBoxes() {
        Random rnd = new Random(11);
        BoxSet set = new BoxSet();
        int n = BoxSet.EXACT + 300;
        double[] all = new double[n * 6];
        for (int round = 0; round < 3; round++) {
            set.clear();
            int added = round == 0 ? 40 : n;
            for (int k = 0; k < added; k++) {
                double x = rnd.nextDouble() * 40 - 20;
                double y = rnd.nextDouble() * 10;
                double z = rnd.nextDouble() * 40 - 20;
                int i = k * 6;
                all[i] = x;
                all[i + 1] = y;
                all[i + 2] = z;
                all[i + 3] = x + 1.5;
                all[i + 4] = y + 0.6;
                all[i + 5] = z + 1.5;
                set.add(all[i], all[i + 1], all[i + 2], all[i + 3], all[i + 4], all[i + 5]);
            }
            assertEquals(Math.min(added, BoxSet.EXACT), set.size());
            assertEquals(added > BoxSet.EXACT, set.merged());
            for (int q = 0; q < 2000; q++) {
                double x = rnd.nextDouble() * 44 - 22;
                double y = rnd.nextDouble() * 12 - 1;
                double z = rnd.nextDouble() * 44 - 22;
                boolean hit = false;
                for (int k = 0; k < added && !hit; k++) {
                    int i = k * 6;
                    hit = x + 0.6 > all[i] && x < all[i + 3] && y + 1.8 > all[i + 1] && y < all[i + 4]
                            && z + 0.6 > all[i + 2] && z < all[i + 5];
                }
                boolean got = set.overlaps(x, y, z, x + 0.6, y + 1.8, z + 0.6);
                if (added <= BoxSet.EXACT) {
                    assertEquals(hit, got);
                } else if (hit) {
                    assertTrue(got);
                }
            }
        }
    }
}
