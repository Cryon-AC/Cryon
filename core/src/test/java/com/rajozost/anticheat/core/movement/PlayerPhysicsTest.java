package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.Map;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** Known 1.8.9 values: sprint/walk speed, the jump arc, step, sneak at an edge, water, web. */
class PlayerPhysicsTest {

    /** Stone below y 64 everywhere, plus placed blocks. */
    static final class World implements BlockStates {
        final Map<Long, Integer> set = new HashMap<>();

        World put(int x, int y, int z, int id, int data) {
            set.put(key(x, y, z), id << 4 | data);
            return this;
        }

        static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFF) << 38 | ((long) z & 0x3FFFFFF) << 12 | (long) y & 0xFFF;
        }

        @Override
        public int state(int x, int y, int z) {
            Integer s = set.get(key(x, y, z));
            if (s != null) {
                return s;
            }
            return y < 64 ? 1 << 4 : 0;
        }
    }

    static PlayerPhysics standing(double x, double y, double z) {
        PlayerPhysics p = new PlayerPhysics();
        p.x = x;
        p.y = y;
        p.z = z;
        p.onGround = true;
        p.motionY = -0.0784000015258789D;
        return p;
    }

    @Test
    void sprintAndWalkReachVanillaSpeed() {
        World w = new World();
        PlayerPhysics p = standing(0.5, 64, 0.5);
        p.sprinting = true;
        p.moveSpeed = (float) (0.1D * 1.3D);
        double last = 0;
        for (int i = 0; i < 40; i++) {
            double z0 = p.z;
            p.tick(w, 1, 0, false, false);
            last = p.z - z0;
            assertEquals(64.0, p.y, 0.0);
            assertTrue(p.onGround);
        }
        assertEquals(0.2806, last, 0.0001);
        PlayerPhysics q = standing(0.5, 64, 0.5);
        for (int i = 0; i < 40; i++) {
            double z0 = q.z;
            q.tick(w, 1, 0, false, false);
            last = q.z - z0;
        }
        assertEquals(0.21585, last, 0.0001);
    }

    @Test
    void jumpArcMatchesVanilla() {
        World w = new World();
        PlayerPhysics p = standing(0.5, 64, 0.5);
        double[] expected = {0.41999998688697815, 0.33319999363422365, 0.24813599859094576, 0.16477328182606651,
                0.08307781780646721, 0.0D, -0.0784000015258789D};
        double y0 = p.y;
        for (int i = 0; i < expected.length; i++) {
            double before = p.y;
            p.tick(w, 0, 0, i == 0, false);
            assertEquals(expected[i], p.y - before, 1e-12, "tick " + i);
        }
        double peak = 0;
        p = standing(0.5, 64, 0.5);
        for (int i = 0; i < 20; i++) {
            p.tick(w, 0, 0, i == 0, false);
            peak = Math.max(peak, p.y - y0);
        }
        assertEquals(1.2491870787446828, peak, 1e-9);
        assertEquals(64.0, p.y, 0.0);
        assertTrue(p.onGround);
    }

    /**
     * alfa 004 (2026-11-18): the client sent z 50.69999998807908 against a wall at z 51 (its box ends exactly on 51).
     * Rebuilt as z + 0.3F the box ends at 51.00000000000001, an ulp inside the wall, which vanilla's offset code would
     * ignore and walk through. Same on the other side: 49.30000001192092 - 0.3F = 48.99999999999999.
     */
    @Test
    void wallStopsBoxRebuiltAnUlpInsideIt() {
        World w = new World().put(-1334, 64, 51, 82, 0).put(-1334, 65, 51, 82, 0)
                .put(-1334, 64, 48, 159, 9).put(-1334, 65, 48, 159, 9);
        PlayerPhysics p = standing(-1333.5943027749652D, 64, 50.69999998807908D);
        p.motionX = 0.03429D;
        p.yaw = -112.32F;
        p.tick(w, 0, -1, false, false);
        assertEquals(50.69999998807908D, p.z, 1e-9);
        assertEquals(0.0D, p.motionZ, 0.0);
        PlayerPhysics q = standing(-1333.6491816047287D, 64, 49.30000001192092D);
        q.yaw = 180.0F;
        q.tick(w, 1, 0, false, false);
        assertEquals(49.30000001192092D, q.z, 1e-9);
    }

    /**
     * Right after a teleport the box is the client's own rebuild from the position ({@code setPosition}, +- 0.3F): an
     * ulp inside the wall, which the move then ignores and walks into (a server setback against a wall).
     */
    @Test
    void wallIsIgnoredByBoxATeleportRebuiltAnUlpInsideIt() {
        World w = new World().put(-1334, 64, 51, 82, 0).put(-1334, 65, 51, 82, 0)
                .put(-1334, 64, 48, 159, 9).put(-1334, 65, 48, 159, 9);
        PlayerPhysics p = standing(-1333.5943027749652D, 64, 50.69999998807908D);
        p.placed();
        p.motionX = 0.03429D;
        p.yaw = -112.32F;
        p.tick(w, 0, -1, false, false);
        assertTrue(p.z > 50.70001D, "z " + p.z);
        PlayerPhysics q = standing(-1333.6491816047287D, 64, 49.30000001192092D);
        q.placed();
        q.yaw = 180.0F;
        q.tick(w, 1, 0, false, false);
        assertTrue(q.z < 49.29999D, "z " + q.z);
    }

    /**
     * The same under a ceiling: 61.20000004768372 + 1.8F is 63.00000000000001, so a player teleported there with its
     * head against a block at 63 swims up into it, where one that swam there is held.
     */
    @Test
    void ceilingIsIgnoredByBoxATeleportRebuiltAnUlpInsideIt() {
        World w = new World().put(0, 61, 0, 9, 0).put(0, 62, 0, 9, 0).put(0, 63, 0, 1, 0);
        double y = 61.20000004768372D;
        PlayerPhysics held = standing(0.5D, y, 0.5D);
        held.onGround = false;
        held.motionY = 0.0D;
        held.tick(w, 0, 0, true, false);
        assertEquals(y, held.y, 1e-9);
        PlayerPhysics put = standing(0.5D, y, 0.5D);
        put.onGround = false;
        put.motionY = 0.0D;
        put.placed();
        put.tick(w, 0, 0, true, false);
        assertEquals(y + 0.04D, put.y, 1e-6);
    }

    /** The box stays the rebuilt one until it moves: standing there first changes nothing, a step away and back does. */
    @Test
    void rebuiltBoxLastsWhileThePlayerStands() {
        World w = new World().put(-1334, 64, 51, 82, 0).put(-1334, 65, 51, 82, 0);
        PlayerPhysics p = standing(-1333.5943027749652D, 64, 50.69999998807908D);
        p.placed();
        for (int i = 0; i < 5; i++) {
            p.tick(w, 0, 0, false, false);
        }
        p.tick(w, 1, 0, false, false);
        assertTrue(p.z > 50.70001D, "z " + p.z);
        PlayerPhysics q = standing(-1333.5943027749652D, 64, 50.69999998807908D);
        q.placed();
        q.tick(w, -1, 0, false, false);
        for (int i = 0; i < 20; i++) {
            q.tick(w, 1, 0, false, false);
        }
        assertEquals(50.69999998807908D, q.z, 1e-9);
    }

    @Test
    void stepsUpSlabAndNotFullBlock() {
        World w = new World().put(0, 64, 2, 44, 0);
        PlayerPhysics p = standing(0.5, 64, 0.5);
        double top = 0;
        for (int i = 0; i < 20; i++) {
            p.tick(w, 1, 0, false, false);
            if (p.z > 1.8 && p.z < 2.6) {
                top = Math.max(top, p.y);
            }
        }
        assertEquals(64.5, top, 1e-9);
        World wall = new World().put(0, 64, 2, 1, 0);
        PlayerPhysics q = standing(0.5, 64, 0.5);
        for (int i = 0; i < 20; i++) {
            q.tick(wall, 1, 0, false, false);
        }
        assertEquals(64.0, q.y, 0.0);
        assertEquals(2.0 - PlayerPhysics.HALF_WIDTH, q.z, 1e-9);
        assertTrue(q.collidedHorizontally);
    }

    @Test
    void sneakStopsAtEdge() {
        World w = new World();
        for (int x = -3; x <= 3; x++) {
            for (int z = 2; z <= 6; z++) {
                w.put(x, 63, z, 0, 0);
            }
        }
        PlayerPhysics p = standing(0.5, 64, 0.5);
        p.sneaking = true;
        for (int i = 0; i < 60; i++) {
            p.tick(w, 1, 0, false, false);
            assertTrue(p.onGround);
            assertEquals(64.0, p.y, 0.0);
        }
        assertTrue(p.z <= 2.0 + PlayerPhysics.HALF_WIDTH + 1e-9);
        assertTrue(p.z > 2.0 + PlayerPhysics.HALF_WIDTH - 0.06);
    }

    @Test
    void waterSlowsTheFall() {
        World w = new World();
        for (int y = 64; y < 74; y++) {
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    w.put(x, y, z, 9, 0);
                }
            }
        }
        PlayerPhysics p = standing(0.5, 70, 0.5);
        p.onGround = false;
        p.tick(w, 0, 0, false, false);
        assertTrue(p.inWater);
        for (int i = 0; i < 40; i++) {
            p.tick(w, 0, 0, false, false);
        }
        // Terminal sink speed in still water: v = 0.8 v - 0.02 -> -0.1.
        assertEquals(-0.1, p.motionY, 0.002);
        assertFalse(p.uncertain);
    }

    /**
     * EntityLivingBase.updateFallState tests the water again after an air move: a player that falls into flowing water
     * is pushed along the flow after the move, before the air friction (and again at the start of the next tick).
     */
    @Test
    void movingIntoWaterPushesAfterTheMove() {
        World w = new World();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                w.put(x, 63, z, 9, 0);
            }
        }
        // A source above the pool: air over water on three sides, stone to the south, so it flows north (-z).
        w.put(0, 64, 0, 9, 0).put(0, 64, 1, 1, 0);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 1.5;
        p.y = 64.5;
        p.z = 0.5;
        p.motionX = -0.4;
        p.tick(w, 0, 0, false, false);
        assertTrue(p.inWater);
        assertEquals(0.5, p.z, 0.0);
        assertEquals(-0.014 * (double) 0.91F, p.motionZ, 1e-12);
        p.tick(w, 0, 0, false, false);
        // The next tick's own push (0.014) on top of the carried one.
        assertEquals(0.5 - 0.014 * (double) 0.91F - 0.014, p.z, 1e-12);
        assertFalse(p.uncertain);
    }

    @Test
    void webSlowsEverything() {
        World w = new World().put(0, 64, 0, 30, 0).put(0, 65, 0, 30, 0);
        PlayerPhysics p = standing(0.5, 64, 0.5);
        p.tick(w, 1, 0, false, false);
        assertTrue(p.inWeb);
        p.tick(w, 1, 0, false, false);
        double z0 = p.z;
        p.tick(w, 1, 0, false, false);
        // Motion is cleared every tick in a web: one tick of input (0.098) x 0.25.
        assertEquals(0.1F * 0.98F * 0.25D, p.z - z0, 1e-6);
    }

    @Test
    void aMotionNoPlayerHasIsNotModelledAndReadsNoBlocksOnItsWay() {
        // A server may send any velocity (S27 is three floats), fly speed or attribute.
        motionNoPlayerHas(Protocols.V1_8);
        motionNoPlayerHas(Protocols.V1_21_11);
    }

    private static void motionNoPlayerHas(int protocol) {
        for (double motion : new double[] {PlayerPhysics.MAX_MOVE + 1.0D, 1.0E9D, Double.POSITIVE_INFINITY, Double.NaN}) {
            for (int axis = 0; axis < 3; axis++) {
                World w = new World();
                int[] reads = {0};
                BlockStates counted = new BlockStates() {
                    @Override
                    public int state(int x, int y, int z) {
                        assertTrue(++reads[0] <= 200, () -> "motion " + motion + " reads the blocks on its way");
                        return w.state(x, y, z);
                    }

                    @Override
                    public int protocol() {
                        return protocol;
                    }
                };
                PlayerPhysics p = standing(0.5, 64, 0.5);
                p.sneaking = true;
                if (axis == 0) {
                    p.motionX = motion;
                } else if (axis == 1) {
                    p.motionY = motion;
                } else {
                    p.motionZ = motion;
                }
                p.tick(counted, 0, 0, false, false);
                assertTrue(p.uncertain, "motion " + motion);
                assertEquals(0.5, p.x, 0.0);
                assertEquals(64.0, p.y, 0.0);
                assertEquals(0.5, p.z, 0.0);
                // The tick after is an ordinary one again.
                p.tick(counted, 0, 0, false, false);
                assertFalse(p.uncertain, "motion " + motion);
                assertEquals(64.0, p.y, 0.0);
            }
        }
    }

    @Test
    void pushOutOfBlocksIsModelled() {
        // EntityPlayerSP.pushOutOfBlocks: a cube at the feet + 0.5. The four points are 0.21 from the centre; each
        // picks the nearest open side, the last one (+x, +z) wins: east (1 - 0.71 = 0.29 beats west 0.71, and the
        // south test needs strictly less than 0.29).
        World w = new World().put(0, 64, 0, 1, 0);
        PlayerPhysics p = standing(0.5, 64, 0.5);
        p.tick(w, 0, 0, false, false);
        assertFalse(p.uncertain);
        assertEquals(0.5 + (double) 0.1F, p.x, 0.0);
        assertEquals(0.5, p.z, 0.0);
        // A neighbour that is not known makes the push unknown.
        BlockStates u = (x, y, z) -> x == -1 && y == 64 && z == 0 ? BlockStates.UNKNOWN : w.state(x, y, z);
        PlayerPhysics q = standing(0.5, 64, 0.5);
        q.tick(u, 0, 0, false, false);
        assertTrue(q.uncertain);
    }

    @Test
    void gourdsAndBarriersPushOutLikeStone() {
        // Block.isNormalCube: pumpkins, jack o'lanterns, melons and barriers are opaque full cubes (BlockOracleTest);
        // only fences and walls leave them out.
        for (int id : new int[]{86, 91, 103, 166}) {
            World w = new World().put(0, 64, 0, id, 0);
            PlayerPhysics p = standing(0.5, 64, 0.5);
            p.tick(w, 0, 0, false, false);
            assertFalse(p.uncertain);
            assertEquals(0.5 + (double) 0.1F, p.x, 0.0, "id " + id);
        }
        // The redstone block gives power: not a normal cube, no push.
        PlayerPhysics r = standing(0.5, 64, 0.5);
        r.tick(new World().put(0, 64, 0, 152, 0), 0, 0, false, false);
        assertEquals(0.5, r.x, 0.0);
    }

    /**
     * A teleport leaves the block that supports a 1.20+ client ({@code Entity.mainSupportingBlockPos}): teleported from
     * slime onto stone it takes one more step with the slime's friction (a real 1.20.4 client, 2026-12-22).
     */
    @Test
    void theFirstStepAfterATeleportHasTheOldFloorsFriction() {
        World floor = new World();
        for (int x = -2; x <= 2; x++) {
            for (int z = -2; z <= 2; z++) {
                floor.put(x, 63, z, 165, 0);
            }
        }
        for (int protocol : new int[] {762, Protocols.V1_20, 765, Protocols.V1_21_5}) {
            BlockStates w = new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return floor.state(x, y, z);
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            };
            PlayerPhysics p = standing(0.5, 64, 0.5);
            p.tick(w, 0, 0, false, false);
            p.motionX = 0.0;
            p.motionY = 0.0;
            p.motionZ = 0.0;
            p.onGround = true;
            p.place(20.5, 64, 0.5);
            p.tick(w, 1, 0, false, false);
            double slip = protocol >= Protocols.V1_20 ? 0.216 / 0.512 : 1.0;
            assertEquals(0.098 * slip, p.z - 0.5, 1.0E-4, "protocol " + protocol);
            // The move found the new floor.
            p.motionZ = 0.0;
            p.onGround = true;
            double z = p.z;
            p.tick(w, 1, 0, false, false);
            assertEquals(0.098, p.z - z, 1.0E-4, "protocol " + protocol);
        }
    }

    /** A knockback up from the ground against a ceiling's edge steps under it: the step ends lower, still a bump. */
    @Test
    void stepUnderACeilingEdgeIsABump() {
        World w = new World().put(1, 66, 0, 1, 0);
        for (int protocol : new int[] {Protocols.V1_8, 340, 578, Protocols.V1_20}) {
            PlayerPhysics p = standing(0.65, 64, 0.5);
            p.protocol = protocol;
            p.motionX = 0.4;
            p.motionY = 0.36;
            p.tick(w, 0, 0, false, false);
            assertTrue(p.x > 1.0, protocol + " x " + p.x);
            assertEquals(64.0, p.y, 1.0e-9, protocol + " y");
            assertFalse(p.collidedHorizontally, protocol + " wall");
            assertTrue(p.bumped, protocol + " bumped");
        }
        PlayerPhysics open = standing(0.2, 64, 0.5);
        open.motionX = 0.4;
        open.motionY = 0.36;
        open.tick(w, 0, 0, false, false);
        assertEquals(64.36, open.y, 1.0e-9);
        assertFalse(open.bumped);
    }
}
