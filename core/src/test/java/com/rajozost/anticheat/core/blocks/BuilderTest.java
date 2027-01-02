package com.rajozost.anticheat.core.blocks;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PredictionA over the blocks of a client that changes them itself ({@link Builder}). */
class BuilderTest {

    /** Ping in ms, and every how many ticks a packet is lost. */
    private static final int[][] CONNECTIONS = {{0, 0}, {150, 0}, {450, 0}, {80, 60}, {300, 40}};
    private static final int TICKS = 1000;

    @Test
    void whoBuildsIsNeverFlagged() {
        for (int[] connection : CONNECTIONS) {
            long judged = 0;
            for (int seed = 1; seed <= 4; seed++) {
                Builder builder = new Builder(seed, connection[0], connection[1]);
                builder.run(TICKS);
                assertEquals(new ArrayList<>(), builder.wrong, "ping " + connection[0] + ", seed " + seed);
                assertEquals(0, builder.prediction.failures());
                assertTrue(builder.clicks > TICKS / 5, "clicks: " + builder.clicks);
                judged += builder.prediction.judged();
            }
            assertTrue(judged > TICKS * 4 * 55 / 100, "ping " + connection[0] + ", ticks judged: " + judged);
        }
    }

    /** What the item cannot change stays known: the ground under the player and the cells it stands in itself. */
    @Test
    void whoClicksAllTheTimeIsJudgedAsWell() {
        for (int item : new int[] {1, 44, 53, 85, 107, 145, 323, 4000}) {
            Builder builder = new Builder(item, 80, 0);
            builder.steady = item;
            builder.run(TICKS);
            assertEquals(new ArrayList<>(), builder.wrong, "item " + item);
            assertTrue(builder.prediction.judged() > TICKS / 4, "item " + item + ", ticks judged: "
                    + builder.prediction.judged());

            Builder glider = new Builder(item, 80, 0);
            glider.steady = item;
            glider.glide = -0.1D;
            glider.run(TICKS);
            assertTrue(glider.prediction.violations() > 0, "item " + item);
        }
    }
}
