package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 1.7.10 movement (ViaRewind clients): the step, the cake and carpet boxes and the blocks ViaRewind replaces. */
class LegacyPhysicsTest {

    /** {@link PlayerPhysicsTest.World} as a 1.7 client sees it ({@link LegacyBlocks#map}). */
    static final class LegacyWorld implements BlockStates {
        final PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();

        LegacyWorld put(int x, int y, int z, int id, int data) {
            w.put(x, y, z, id, data);
            return this;
        }

        @Override
        public int state(int x, int y, int z) {
            return LegacyBlocks.map(w.state(x, y, z));
        }

        @Override
        public boolean legacy() {
            return true;
        }
    }

    private static double topReached(BlockStates w, PlayerPhysics p) {
        double top = p.y;
        for (int i = 0; i < 20; i++) {
            p.tick(w, 1, 0, false, false);
            top = Math.max(top, p.y);
        }
        return top;
    }

    @Test
    void stepHeightIsHalfABlock() {
        // A bed is 0.5625 high: 1.8.9 (step 0.6) walks onto it, 1.7.10 (step 0.5) is stopped.
        assertEquals(64.5625, topReached(new PlayerPhysicsTest.World().put(0, 64, 2, 26, 0),
                PlayerPhysicsTest.standing(0.5, 64, 0.5)), 1e-9);
        PlayerPhysics legacy = PlayerPhysicsTest.standing(0.5, 64, 0.5);
        assertEquals(64.0, topReached(new LegacyWorld().put(0, 64, 2, 26, 0), legacy), 0.0);
        assertTrue(legacy.collidedHorizontally);
        // A slab is 0.5: both step.
        assertEquals(64.5, topReached(new LegacyWorld().put(0, 64, 2, 44, 0),
                PlayerPhysicsTest.standing(0.5, 64, 0.5)), 1e-9);
    }

    @Test
    void noStepWhileSneakingInTheAir() {
        // Landing on the floor against a slab while sneaking: 1.8.9 steps onto it in the landing tick; 1.7.10's ySize
        // (0.2 * 0.4 = 0.08 >= 0.05) blocks the step unless the player was on the ground.
        double[] tops = new double[2];
        for (int legacy = 0; legacy < 2; legacy++) {
            BlockStates w = legacy == 1 ? new LegacyWorld().put(0, 64, 2, 44, 0)
                    : new PlayerPhysicsTest.World().put(0, 64, 2, 44, 0);
            PlayerPhysics p = new PlayerPhysics();
            p.x = 0.5;
            p.y = 64.05;
            p.z = 2.0 - PlayerPhysics.HALF_WIDTH - 0.01;
            p.motionY = -0.1;
            p.motionZ = 0.1;
            p.sneaking = true;
            p.tick(w, 0, 0, false, false);
            tops[legacy] = p.y;
        }
        assertEquals(64.5, tops[0], 1e-9);
        assertEquals(64.0, tops[1], 0.0);
    }

    @Test
    void sneakingOnTheGroundStillSteps() {
        PlayerPhysics p = PlayerPhysicsTest.standing(0.5, 64, 0.5);
        p.sneaking = true;
        assertEquals(64.5, topReached(new LegacyWorld().put(0, 64, 2, 44, 0), p), 1e-9);
    }

    @Test
    void slimeIsGlassToALegacyClient() {
        // ViaRewind shows slime as lime stained glass: no bounce.
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5;
        p.y = 66;
        p.z = 0.5;
        BlockStates slime = new PlayerPhysicsTest.World().put(0, 64, 0, 165, 0);
        for (int i = 0; i < 12 && !p.onGround; i++) {
            p.tick(slime, 0, 0, false, false);
        }
        assertTrue(p.motionY > 0.0D, "1.8.9 bounces on slime");
        PlayerPhysics q = new PlayerPhysics();
        q.x = 0.5;
        q.y = 66;
        q.z = 0.5;
        BlockStates glass = new LegacyWorld().put(0, 64, 0, 165, 0);
        for (int i = 0; i < 12 && !q.onGround; i++) {
            q.tick(glass, 0, 0, false, false);
        }
        assertTrue(q.onGround);
        assertEquals(65.0, q.y, 0.0);
    }

    @Test
    void mapsTheBlocksViaRewindReplaces() {
        assertEquals(95 << 4 | 5, LegacyBlocks.map(165 << 4));
        assertEquals(20 << 4, LegacyBlocks.map(166 << 4));
        assertEquals(96 << 4 | 3, LegacyBlocks.map(167 << 4 | 3));
        assertEquals(85 << 4, LegacyBlocks.map(190 << 4));
        assertEquals(107 << 4 | 6, LegacyBlocks.map(185 << 4 | 6));
        assertEquals(64 << 4 | 9, LegacyBlocks.map(195 << 4 | 9));
        assertEquals(44 << 4 | 9, LegacyBlocks.map(182 << 4 | 8));
        assertEquals(BlockStates.OR_AIR | 20 << 4, LegacyBlocks.map(BlockStates.OR_AIR | 166 << 4));
        assertEquals(BlockStates.UNKNOWN, LegacyBlocks.map(BlockStates.UNKNOWN));
        assertEquals(1 << 4 | 3, LegacyBlocks.map(1 << 4 | 3));
    }

    @Test
    void poweredGatesFacingSouthOrNorthHaveThe17Box() {
        // 1.7.10 BlockFenceGate.getCollisionBoundingBoxFromPool: l != 2 && l != 0 on the whole metadata (BlockOracle17Test).
        for (int data : new int[]{0, 2, 8, 10, 1, 9}) {
            BoxList legacy = new BoxList();
            BlockShapes.collect(new LegacyWorld().put(0, 64, 0, 107, data), 0, 64, 0, -1, 63, -1, 2, 66, 2, legacy);
            BoxList modern = new BoxList();
            BlockShapes.collect(new PlayerPhysicsTest.World().put(0, 64, 0, 107, data), 0, 64, 0, -1, 63, -1, 2, 66, 2,
                    modern);
            boolean acrossX17 = data != 0 && data != 2;
            boolean acrossX18 = (data & 1) == 1;
            assertEquals(acrossX17 ? 0.375 : 0.0, legacy.minX(0), 0.0, "1.7 data " + data);
            assertEquals(acrossX18 ? 0.375 : 0.0, modern.minX(0), 0.0, "1.8 data " + data);
        }
    }

    @Test
    void cakeAndCarpetHaveTheir17Boxes() {
        BoxList boxes = new BoxList();
        BlockShapes.collect(new LegacyWorld().put(0, 64, 0, 171, 0), 0, 64, 0, -1, 63, -1, 2, 66, 2, boxes);
        assertEquals(1, boxes.size());
        assertEquals(64.0, boxes.maxY(0), 0.0);
        BoxList cake = new BoxList();
        BlockShapes.collect(new LegacyWorld().put(0, 64, 0, 92, 0), 0, 64, 0, -1, 63, -1, 2, 66, 2, cake);
        assertEquals(64.4375, cake.maxY(0), 0.0);
        BoxList cake18 = new BoxList();
        BlockShapes.collect(new PlayerPhysicsTest.World().put(0, 64, 0, 92, 0), 0, 64, 0, -1, 63, -1, 2, 66, 2, cake18);
        assertEquals(64.5, cake18.maxY(0), 0.0);
    }
}
