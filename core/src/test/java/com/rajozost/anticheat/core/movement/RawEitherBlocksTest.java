package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A run of its own (a setback's target) reads a modern server's blocks as they are, two states where one is on its way:
 * a tick it is not unsure of is the same with either of them.
 */
class RawEitherBlocksTest {

    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
        Protocols.V1_21_11, Protocols.V26_1, Protocols.V26_4};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] NONE = {};
    private static final int SIZE = 6;

    private static final BlockTable TABLE;
    private static final int CUBE_STATE;
    private static final int STATES;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        int solid = BlockTable.MOTION | BlockTable.STURDY * 15;
        CUBE_STATE = b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, solid);
        b.add(CUBE, CUBE, 0.98F, 1.0F, 1.0F, 0, solid);
        b.add(CUBE, CUBE, 0.6F, 0.4F, 1.0F, 0, solid);
        b.add(CUBE, CUBE, 0.8F, 1.0F, 1.0F, 0, solid | BlockTable.Builder.kind(BlockTable.SLIME));
        b.add(new double[] {0.0625, 0, 0.0625, 0.9375, 0.9375, 0.9375}, CUBE, 0.6F, 0.4F, 0.5F, 0,
                solid | BlockTable.Builder.kind(BlockTable.HONEY));
        double[] slab = {0, 0, 0, 1, 0.5, 1};
        b.add(slab, slab, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(slab, slab, 0.6F, 1.0F, 1.0F, 8, BlockTable.MOTION);
        double[] fence = {0.375, 0, 0.375, 0.625, 1.5, 0.625};
        b.add(fence, fence, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.TALL);
        for (int fluid : new int[] {8, 5, 1, 8 | BlockTable.FALLING, 8 | BlockTable.LAVA, 4 | BlockTable.LAVA}) {
            b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, fluid, 0);
        }
        b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, BlockTable.Builder.kind(BlockTable.BUBBLES_UP));
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.Builder.kind(BlockTable.COBWEB));
        b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.Builder.kind(BlockTable.BERRY_BUSH));
        double[] ladder = {0, 0, 0.8125, 1, 1, 1};
        b.add(ladder, ladder, 0.6F, 1.0F, 1.0F, 0, BlockTable.CLIMBABLE | BlockTable.Builder.kind(BlockTable.LADDER));
        b.add(NONE, ladder, 0.6F, 1.0F, 1.0F, 0, BlockTable.CLIMBABLE);
        TABLE = b.build();
        STATES = TABLE.size();
    }

    /** Stone below; {@link #SIZE} blocks each way, some with a second state. */
    private static final class World implements BlockStates {
        final int[] first = new int[SIZE * SIZE * 4];
        final int[] second = new int[SIZE * SIZE * 4];
        int protocol;
        /** 0: the first state, 1: the second, 2: both. */
        int as;

        @Override
        public int state(int x, int y, int z) {
            if (y < 0 || x < 0 || z < 0 || x >= SIZE || z >= SIZE) {
                return CUBE_STATE;
            }
            if (y >= 4) {
                return 0;
            }
            int i = (y * SIZE + z) * SIZE + x;
            return as == 0 ? first[i] : as == 1 ? second[i] : BlockStates.either(first[i], second[i]);
        }

        @Override
        public BlockTable table() {
            return TABLE;
        }

        @Override
        public int protocol() {
            return protocol;
        }
    }

    @Test
    void whatItIsSureOfIsTheSameWithEither() {
        Random random = new Random(7L);
        World w = new World();
        long sure = 0;
        for (int run = 0; run < 60_000; run++) {
            w.protocol = RELEASES[run % RELEASES.length];
            for (int i = 0; i < w.first.length; i++) {
                w.first[i] = random.nextInt(3) > 0 ? 0 : BlockTable.FIRST + random.nextInt(STATES);
                w.second[i] = random.nextInt(12) > 0 ? w.first[i]
                        : random.nextInt(3) == 0 ? 0 : BlockTable.FIRST + random.nextInt(STATES);
            }
            double x = 0.4D + random.nextDouble() * (SIZE - 0.8D);
            double y = random.nextInt(3) + (random.nextInt(3) == 0 ? random.nextDouble() : 0.0D);
            double z = 0.4D + random.nextDouble() * (SIZE - 0.8D);
            double[] motion = {(random.nextDouble() - 0.5D) * 0.6D, (random.nextDouble() - 0.6D) * 0.8D,
                (random.nextDouble() - 0.5D) * 0.6D};
            boolean ground = random.nextBoolean();
            int keys = random.nextInt(18);
            PlayerPhysics[] ends = new PlayerPhysics[3];
            for (int as = 0; as < 3; as++) {
                w.as = as;
                PlayerPhysics p = ends[as] = new PlayerPhysics();
                p.protocol = w.protocol;
                p.place(x, y, z);
                p.motionX = motion[0];
                p.motionY = motion[1];
                p.motionZ = motion[2];
                p.onGround = ground;
                p.yaw = run % 360;
                p.sprinting = keys % 3 == 1;
                p.tick(w, keys % 3 - 1, keys / 3 % 3 - 1, keys >= 9, false);
            }
            if (ends[2].uncertain) {
                continue;
            }
            sure++;
            for (int as = 0; as < 2; as++) {
                String what = "run " + run + " with the " + (as == 0 ? "first" : "second") + " state, " + w.protocol;
                assertEquals(ends[as].x, ends[2].x, 0.0D, what);
                assertEquals(ends[as].y, ends[2].y, 0.0D, what);
                assertEquals(ends[as].z, ends[2].z, 0.0D, what);
                assertEquals(ends[as].motionY, ends[2].motionY, 0.0D, what);
            }
        }
        assertTrue(sure > 20_000, "sure of " + sure);
    }
}
