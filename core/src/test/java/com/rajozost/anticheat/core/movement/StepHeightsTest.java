package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** The heights a 1.21+ client's step tries at a block it touches with a corner, as Mojang's own shapes have them. */
class StepHeightsTest {

    private static final double[] ANVIL = {2 / 16D, 0, 2 / 16D, 14 / 16D, 4 / 16D, 14 / 16D,
        3 / 16D, 4 / 16D, 4 / 16D, 13 / 16D, 5 / 16D, 12 / 16D, 4 / 16D, 5 / 16D, 6 / 16D, 12 / 16D, 10 / 16D, 10 / 16D,
        0, 10 / 16D, 3 / 16D, 1, 1, 13 / 16D};
    private static final double[] SLAB = {0, 0, 0, 1, 0.5, 1};
    private static final double[] PATH = {0, 0, 0, 1, 15 / 16D, 1};
    private static final double[] FENCE = {6 / 16D, 0, 6 / 16D, 10 / 16D, 1.5, 10 / 16D};

    private static BlockStates world(double[] boxes) {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(boxes, boxes, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        BlockTable table = b.build();
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return x == 0 && y == 64 && z == 0 ? BlockTable.FIRST : 0;
            }

            @Override
            public BlockTable table() {
                return table;
            }

            @Override
            public int protocol() {
                return Protocols.V1_21_4;
            }
        };
    }

    /** What a step tries whose query reaches a hair into the south side of the block, from {@code low} up. */
    private static double[] tries(double[] boxes, double feet, double low, double side, float stopped) {
        PlayerPhysics p = new PlayerPhysics();
        p.protocol = Protocols.V1_21_4;
        StepHeights heights = new StepHeights();
        heights.begin(p, feet, stopped);
        new BoxClip(p, new PlayerBox(p)).meet(world(boxes), 0.0D, low, side, 0.6D, low + 0.1D, 1.2D, heights);
        double[] tries = new double[heights.count()];
        for (int i = 0; i < tries.length; i++) {
            tries[i] = heights.get(i);
        }
        return tries;
    }

    @Test
    void everyBoundOfAShapeCountsMetOrNot() {
        assertArrayEquals(new double[] {0.0D, 0.0625D, 0.25D, 0.375D, 0.5D}, tries(ANVIL, 64.25D, 64.8D, 0.8D, Float.NaN));
        assertArrayEquals(new double[] {0.0625D, 0.25D, 0.375D, 0.5D}, tries(ANVIL, 64.25D, 64.8D, 0.8D, 0.0F));
        assertArrayEquals(new double[] {}, tries(ANVIL, 64.25D, 64.8D, 0.82D, Float.NaN), "past it");
    }

    @Test
    void aBoxOnAGridHasEveryLineOfIt() {
        assertArrayEquals(new double[] {0.5D}, tries(SLAB, 64.5D, 64.4D, 0.9D, 0.0F));
        assertArrayEquals(new double[] {(double) 0.4375F}, tries(PATH, 64.5D, 64.4D, 0.9D, 0.0F));
        assertArrayEquals(new double[] {0.5D}, tries(FENCE, 65.0D, 65.2D, 0.6D, 0.0F));
    }
}
