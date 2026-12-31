package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * A sneaking client on low steps that something pulls, by how much only the client knows (a fishing rod): an edge stops it
 * and takes nothing of its motion, so the pull shows ticks later, on lower ground.
 */
class PulledAtEdgeTest {

    private static final int TICKS = 3000;
    /** Each has such a tick on some release. */
    private static final long[] SEEDS = {4, 6, 12, 64, 182, 291};
    private static final int[] RELEASES = {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5,
            Protocols.V1_21_11, Protocols.V26_4};
    /** Those that leave out a position within 0.03 of the last, and go on in a corner as if it were not there. */
    private static final int[] OLD_RELEASES = {Protocols.V1_16_2, Protocols.V1_17_1, Protocols.V1_18};
    private static final long[] OLD_SEEDS = {28, 150, 156, 178, 221};
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] SLAB = {0, 0, 0, 1, 0.5D, 1};
    private static final BlockTable TABLE;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.STURDY * 15);
        b.add(SLAB, SLAB, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        TABLE = b.build();
    }

    /** Ground of three heights, half a block apart, for the old releases with a wall here and there. */
    private static BlockStates world(int protocol, long seed) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                long at = (x * 73_856_093L ^ z * 83_492_791L ^ seed) * 0x9E3779B97F4A7C15L >>> 48;
                int half = (int) (at % 3);
                if (y < 0 || walled(protocol) && y < 3 && at % 16 == 0) {
                    return BlockTable.FIRST;
                }
                return y == 0 && half > 0 ? BlockTable.FIRST + (half & 1) : 0;
            }

            @Override
            public BlockTable table() {
                return TABLE;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    private static boolean walled(int protocol) {
        return protocol < Protocols.V1_18_2;
    }

    /** Ticks judged and failed. It is pulled in one of twenty, and in one of ten a cheat moves {@code more} farther. */
    private static int[] run(int protocol, long seed, double more) {
        BlockStates w = world(protocol, seed);
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 8.5D;
        client.y = 2.0D;
        client.z = 8.5D;
        client.own = new OwnTraits();
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.own = client.own;
        t.protocol = protocol;
        double omitted = Protocols.movementThreshold(protocol);
        int left = 0;
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < TICKS; i++) {
            if (i > 20 && r.nextInt(20) == 0) {
                client.motionX += r.nextGaussian() * 0.8D;
                client.motionZ += r.nextGaussian() * 0.8D;
                predictor.forget();
            }
            client.sneaking = r.nextInt(30) == 0 != client.sneaking;
            client.yaw += (float) (r.nextGaussian() * 20.0D);
            boolean keys = walled(protocol);
            client.tick(w, 1, keys ? r.nextInt(3) - 1 : 0, keys && r.nextInt(10) == 0, false);
            client.endPose(w);
            client.crouched = client.sneaking;
            client.x += r.nextInt(10) == 0 ? more : 0.0D;
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            t.exact = i == 0 || !keys || ++left >= 20 || dx * dx + dy * dy + dz * dz > omitted * omitted;
            if (t.exact) {
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                left = 0;
            }
            t.yaw = client.yaw;
            t.sneaking = client.sneaking;
            t.onGround = client.onGround;
            predictor.tick(w, t);
            if (i > 20 && predictor.judged()) {
                judged++;
                failed += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
        }
        return new int[] {judged, failed};
    }

    private static void passes(int[] protocols, long[] seeds, double share) {
        for (int protocol : protocols) {
            for (long seed : seeds) {
                int[] o = run(protocol, seed, 0.0D);
                String name = protocol + " seed " + seed;
                assertEquals(0, o[1], name + ": failed of " + o[0]);
                assertTrue(o[0] > TICKS * share, name + ": judged " + o[0]);
            }
        }
    }

    @Test
    void thePullShowsBelowTheEdge() {
        passes(RELEASES, SEEDS, 0.75D);
    }

    /** In a corner, or in a tick whose position it left out. */
    @Test
    void thePullShowsLater() {
        passes(OLD_RELEASES, OLD_SEEDS, 0.65D);
    }

    @Test
    void whoMovesFartherFails() {
        for (int[] releases : new int[][] {RELEASES, OLD_RELEASES}) {
            for (int protocol : releases) {
                int[] o = run(protocol, 1L, 0.2D);
                assertTrue(o[1] > TICKS / 20, protocol + ": failed " + o[1] + " of " + o[0]);
            }
        }
    }
}
