package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * Players among geysers that start and stop while the server's word on it is on its way: whatever the client still has,
 * and whichever of two geysers pushes first, its tick is one of those the engine expects; no other push is.
 */
class GeysersTest {

    private static final int TICKS = 500;
    private static final int SIZE = 8;
    private static final int HEIGHT = 40;
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] NONE = {};
    private static final double[] SLAB = {0, 0, 0, 1, 0.5, 1};
    private static final BlockTable TABLE;
    private static final int STONE;
    private static final int ASLEEP;
    private static final int ERUPTS;
    private static final int WATER;
    private static final int FLOWS;
    private static final int SLABS;
    private static final int WET_SLAB;
    private static final int COBWEB;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        int solid = BlockTable.MOTION | BlockTable.STURDY * 15;
        STONE = b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, solid);
        ASLEEP = STONE;
        ERUPTS = b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, solid | BlockTable.Builder.kind(BlockTable.GEYSER));
        WATER = b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 8, 0);
        FLOWS = b.add(NONE, NONE, 0.6F, 1.0F, 1.0F, 5, 0);
        SLABS = b.add(SLAB, SLAB, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        WET_SLAB = b.add(SLAB, SLAB, 0.6F, 1.0F, 1.0F, 8, BlockTable.MOTION);
        COBWEB = b.add(NONE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION | BlockTable.Builder.kind(BlockTable.COBWEB));
        TABLE = b.build();
    }

    /** What the client has; what the server knows it may have: {@link #either}. */
    private static final class World implements BlockStates {
        final int[] blocks = new int[SIZE * SIZE * HEIGHT];
        final List<int[]> geysers = new ArrayList<>();
        int protocol;
        /** Of each geyser: the tick from which on the server knows which state the client has. */
        int[] told;
        int now;
        World of;

        @Override
        public int state(int x, int y, int z) {
            if (y < 0 || x < 0 || z < 0 || x >= SIZE || z >= SIZE) {
                return STONE;
            }
            if (y >= HEIGHT) {
                return 0;
            }
            World w = of == null ? this : of;
            int s = w.blocks[(y * SIZE + z) * SIZE + x];
            if (of != null) {
                for (int i = 0; i < w.geysers.size(); i++) {
                    int[] at = w.geysers.get(i);
                    if (at[0] == x && at[1] == y && at[2] == z && w.now < w.told[i]) {
                        return BlockStates.either(ERUPTS, ASLEEP);
                    }
                }
            }
            return s;
        }

        void put(int x, int y, int z, int state) {
            blocks[(y * SIZE + z) * SIZE + x] = state;
        }

        @Override
        public BlockTable table() {
            return TABLE;
        }

        @Override
        public int protocol() {
            return of == null ? protocol : of.protocol;
        }
    }

    private static World vents(Random r, int protocol, int oneIn) {
        World w = new World();
        w.protocol = protocol;
        for (int x = 0; x < SIZE; x++) {
            for (int z = 0; z < SIZE; z++) {
                int y = r.nextInt(3);
                for (int k = 0; k <= y; k++) {
                    w.put(x, k, z, STONE);
                }
                if (r.nextInt(oneIn) != 0) {
                    continue;
                }
                w.geysers.add(new int[] {x, y, z});
                w.put(x, y, z, ERUPTS);
                int water = 1 + r.nextInt(5);
                for (int k = 1; k <= water; k++) {
                    w.put(x, y + k, z, r.nextInt(8) > 0 ? WATER : WET_SLAB);
                }
                int[] lids = {0, 0, FLOWS, SLABS, COBWEB};
                w.put(x, y + water + 1, z, lids[r.nextInt(lids.length)]);
                w.put(x, y + water + 3 + r.nextInt(12), z, lids[r.nextInt(lids.length)]);
            }
        }
        w.told = new int[w.geysers.size()];
        return w;
    }

    /** {@code PotentSulfurBlockEntity}'s ticker, one after the other. */
    private static void erupt(World w, PlayerPhysics p, List<int[]> order) {
        for (int[] at : order) {
            if (w.state(at[0], at[1], at[2]) != ERUPTS) {
                continue;
            }
            int source = at[1] + 1;
            while (source <= at[1] + 5 && w.state(at[0], source, at[2]) == WATER) {
                source++;
            }
            int s = w.state(at[0], source, at[2]);
            if (source > at[1] + 5 || s == WET_SLAB || s == SLABS || s == STONE) {
                continue;
            }
            int water = source - at[1] - 1;
            int high = 0;
            while (high < 6 * water && (w.state(at[0], at[1] + 1 + high, at[2]) == 0
                    || TABLE.boxes(w.state(at[0], at[1] + 1 + high, at[2])).length == 0)) {
                high++;
            }
            double low = at[1] + 1.0D + Math.min(0, high - 1);
            double top = at[1] + 2.0D + Math.max(0, high - 1);
            double half = PlayerPhysics.HALF_WIDTH;
            if (p.x - half < at[0] + 1.0D && p.x + half > at[0] && p.z - half < at[2] + 1.0D && p.z + half > at[2]
                    && p.y < top && p.y + p.box.height() > low && p.motionY < 0.3F + (double) water * 0.1D) {
                p.motionY += 0.2F;
            }
        }
    }

    /** How often a client was judged, and how often missed. {@code taking}: 1 as it should, 0 no push, 2 twice. */
    private static int[] run(int protocol, long seed, int oneIn, boolean toggles, int taking) {
        Random r = new Random(seed);
        World w = vents(r, protocol, oneIn);
        World seen = new World();
        seen.of = w;
        PlayerPhysics client = new PlayerPhysics();
        client.place(SIZE / 2.0D, 8.0D, SIZE / 2.0D);
        client.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        t.itemUse = 2;
        int[] o = new int[2];
        int forward = 1;
        for (int i = 0; i < TICKS; i++) {
            w.now = i;
            for (int g = 0; g < w.told.length && toggles; g++) {
                if (i >= w.told[g] && r.nextInt(25) == 0) {
                    w.told[g] = i + 1 + r.nextInt(4);
                }
                if (i == w.told[g] - 1) {
                    // Somewhere on the way the client got it.
                    int[] at = w.geysers.get(g);
                    w.put(at[0], at[1], at[2], w.state(at[0], at[1], at[2]) == ERUPTS ? ASLEEP : ERUPTS);
                }
            }
            client.yaw += (float) (r.nextGaussian() * 15.0D);
            forward = r.nextInt(6) == 0 ? r.nextInt(3) - 1 : forward;
            client.airSprinting = false;
            client.tick(w, forward, 0, r.nextInt(4) == 0, false);
            client.poses.endPose(w);
            client.footing.hold(w);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = client.yaw;
            t.pitch = client.pitch;
            t.onGround = client.onGround;
            predictor.tick(seen, t);
            if (i > 20 && predictor.judged()) {
                o[0]++;
                o[1] += predictor.offset() > predictor.tolerance() ? 1 : 0;
            }
            List<int[]> order = new ArrayList<>(w.geysers);
            Collections.shuffle(order, r);
            for (int n = 0; n < taking && protocol >= Protocols.V26_2; n++) {
                erupt(w, client, order);
            }
        }
        return o;
    }

    private static int[] runs(int protocol, int oneIn, boolean toggles, int taking) {
        int[] all = new int[2];
        for (long seed = 0; seed < 12; seed++) {
            int[] o = run(protocol, seed, oneIn, toggles, taking);
            all[0] += o[0];
            all[1] += o[1];
        }
        return all;
    }

    @Test
    void everyPushIsExpected() {
        for (int protocol : new int[] {Protocols.V26_1, Protocols.V26_2, Protocols.V26_3, Protocols.V26_4}) {
            int[] o = runs(protocol, 8, false, 1);
            assertEquals(0, o[1], protocol + ": missed " + o[1] + " of " + o[0]);
            assertTrue(o[0] > 12 * TICKS * 0.9D, protocol + ": judged " + o[0]);
        }
    }

    @Test
    void alsoWhileAnEruptionsStartOrEndIsOnItsWay() {
        int[] o = runs(Protocols.V26_4, 8, true, 1);
        assertEquals(0, o[1], "missed " + o[1] + " of " + o[0]);
        assertTrue(o[0] > 12 * TICKS * 0.9D, "judged " + o[0]);
    }

    @Test
    void alsoWhereGeysersStandSideBySide() {
        int[] o = runs(Protocols.V26_4, 2, true, 1);
        assertEquals(0, o[1], "missed " + o[1] + " of " + o[0]);
        assertTrue(o[0] > 12 * TICKS * 0.8D, "judged " + o[0]);
    }

    @Test
    void oneThatTakesNoPushOrTwoIsMissed() {
        for (int taking : new int[] {0, 2}) {
            int[] o = runs(Protocols.V26_4, 8, false, taking);
            assertTrue(o[1] > o[0] / 50, "taking " + taking + ": missed " + o[1] + " of " + o[0]);
        }
    }

    @Test
    void aVehicleIsToldTheSpeedFromWhichOnNothingPushesIt() {
        World w = new World();
        w.protocol = Protocols.V26_4;
        w.put(3, 0, 3, ERUPTS);
        w.put(3, 1, 3, WATER);
        w.put(3, 2, 3, WATER);
        Geysers geysers = new Geysers();
        double limit = 0.3F + 2 * 0.1D;
        assertEquals(limit, geysers.speed(w, 3.5D, 12.9D, 3.5D, 0.7D, 0.6D));
        assertEquals(0.0D, geysers.speed(w, 3.5D, 13.0D, 3.5D, 0.7D, 0.6D), "over it");
        assertEquals(limit, geysers.speed(w, 2.5D, 5.0D, 3.5D, 0.7D, 0.6D));
        assertEquals(0.0D, geysers.speed(w, 2.25D, 5.0D, 3.5D, 0.7D, 0.6D), "beside it");
        w.put(3, 7, 3, SLABS);
        assertEquals(0.0D, geysers.speed(w, 3.5D, 7.5D, 3.5D, 0.7D, 0.6D), "behind a slab");
        assertEquals(limit, geysers.speed(w, 3.5D, 6.9D, 3.5D, 0.7D, 0.6D));
        w.put(4, 0, 3, ERUPTS);
        w.put(4, 1, 3, WATER);
        assertTrue(Double.isNaN(geysers.speed(w, 4.0D, 3.0D, 3.5D, 0.7D, 0.6D)), "two of them");
        w.protocol = Protocols.V26_1;
        assertEquals(0.0D, geysers.speed(w, 3.5D, 5.0D, 3.5D, 0.7D, 0.6D), "no client before 26.2 knows them");
    }
}
