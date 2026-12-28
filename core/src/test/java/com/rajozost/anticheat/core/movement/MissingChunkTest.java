package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A 1.8.9 client in a chunk column it has not been sent (join, a far teleport) holds an empty chunk: all air, and
 * {@code EntityLivingBase.moveEntityWithHeading} sets {@code motionY} to -0.1 (0 at or below y 0) instead of
 * subtracting gravity. A legit sink there is judged with no failure; hovering or falling with gravity fails.
 */
class MissingChunkTest {

    /** {@code motionY *= 0.9800000190734863D} (a float written as a double). */
    private static final double DRAG = 0.9800000190734863D;

    /** All air; the column at block x 16..31 is missing on the client. */
    private static final BlockStates WORLD = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return 0;
        }

        @Override
        public boolean columnLoaded(int x, int z) {
            return x >> 4 != 1;
        }
    };

    @Test
    void theClientSinksAtAFixedSpeedInAMissingColumn() {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 20.5;
        p.y = 80.0;
        p.z = 0.5;
        p.tick(WORLD, 0, 0, false, false);
        assertEquals(-0.1 * DRAG, p.motionY, 1e-12);
        p.tick(WORLD, 0, 0, false, false);
        assertEquals(80.0 - 0.1 * DRAG, p.y, 1e-12);
        assertEquals(-0.1 * DRAG, p.motionY, 1e-12);
        // At or below 0: no motion.
        p.y = -0.5;
        p.tick(WORLD, 0, 0, false, false);
        assertEquals(0.0, p.motionY, 0.0);
        // The loaded column next to it: gravity.
        p.x = 10.5;
        p.y = 80.0;
        p.motionY = 0.0;
        p.tick(WORLD, 0, 0, false, false);
        assertEquals(-0.08 * DRAG, p.motionY, 1e-12);
    }

    /** 1.16.4+: {@code ClientLevel.hasChunk} is always true, so the player falls; 1.13-1.16.3 is not judged. */
    @Test
    void aNewClientFallsInAMissingColumn() {
        for (int protocol : new int[] {340, 393, Protocols.V1_16, Protocols.V1_16_4, Protocols.V1_21_5}) {
            PlayerPhysics p = new PlayerPhysics();
            p.x = 20.5;
            p.y = 80.0;
            p.z = 0.5;
            p.tick(new BlockStates() {
                @Override
                public int state(int x, int y, int z) {
                    return 0;
                }

                @Override
                public boolean columnLoaded(int x, int z) {
                    return false;
                }

                @Override
                public int protocol() {
                    return protocol;
                }
            }, 0, 0, false, false);
            assertEquals((protocol >= Protocols.V1_16_4 ? -0.08 : -0.1) * DRAG, p.motionY, 1e-12, "" + protocol);
            assertEquals(protocol >= Protocols.V1_13 && protocol < Protocols.V1_16_4, p.uncertain, "" + protocol);
        }
    }

    @Test
    void theColumnIsTheTruncatedPositionsAsOnTheClient() {
        // (int) -0.5 is 0: column 0, loaded, although the block is in column -1.
        BlockStates world = new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return 0;
            }

            @Override
            public boolean columnLoaded(int x, int z) {
                return x >> 4 == 0;
            }
        };
        PlayerPhysics p = new PlayerPhysics();
        p.x = -0.5;
        p.y = 80.0;
        p.z = 0.5;
        p.tick(world, 0, 0, false, false);
        assertEquals(-0.08 * DRAG, p.motionY, 1e-12);
        p.x = -1.5;
        p.motionY = 0.0;
        p.tick(world, 0, 0, false, false);
        assertEquals(-0.1 * DRAG, p.motionY, 1e-12);
    }

    /**
     * The column at block x 16..31 sent but not answered yet ({@code BlockSync.column} unknown): the plugin's world
     * calls it loaded and every cell in it unknown ({@code BlockSync.clientState} -1).
     */
    private static final BlockStates IN_FLIGHT = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return x >> 4 == 1 ? UNKNOWN : 0;
        }
    };

    private static int[] fall(double startX, boolean hover, boolean gravity) {
        return fall(startX, hover, gravity, WORLD);
    }

    private static int[] fall(double startX, boolean hover, boolean gravity, BlockStates server) {
        PlayerPhysics p = new PlayerPhysics();
        p.x = startX;
        p.y = 80.0;
        p.z = 0.5;
        BlockStates client = gravity ? (x, y, z) -> 0 : WORLD;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        int judged = 0;
        int failed = 0;
        for (int i = 0; i < 40; i++) {
            if (hover) {
                p.y = 80.0;
                p.motionY = 0.0;
            } else {
                p.tick(client, 0, 0, false, false);
            }
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.exact = true;
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.yaw = 0.0F;
            t.onGround = false;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            predictor.tick(server, t);
            if (predictor.judged()) {
                judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    failed++;
                }
            }
        }
        return new int[] {judged, failed};
    }

    @Test
    void aLegitSinkIsJudgedWithoutFailure() {
        int[] r = fall(20.5, false, false);
        assertTrue(r[0] > 30, "judged " + r[0]);
        assertEquals(0, r[1]);
    }

    /** Flying or not is open after a world change: a sink keeps nothing of the motion followed, a flight 0.6 of it. */
    @Test
    void aFlightThatMayBeASinkIsFollowedAsEither() {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 20.5;
        p.y = 80.0;
        p.z = 0.5;
        p.flying = true;
        p.flySpeed = 0.05F;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.exact = true;
        t.flySpeed = 0.05F;
        t.fly = ClientFlight.WALKING | ClientFlight.FLYING;
        int judged = 0;
        int ticks = 0;
        boolean[] up = {true, false, false, true, false, true, false, true, true};
        for (boolean jump : up) {
            if (jump) {
                // EntityPlayerSP.onLivingUpdate: before the tick.
                p.motionY += 0.15F;
            }
            p.tick(WORLD, 0, 0, false, false);
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.unknown = ticks++ == 0;
            predictor.tick(WORLD, t);
            if (predictor.judged()) {
                judged++;
                assertTrue(predictor.offset() <= predictor.tolerance(), predictor.offset() + " > "
                        + predictor.tolerance());
            }
        }
        assertTrue(judged >= 5, "judged " + judged);
    }

    /** #174: a column whose data is in flight may be empty or loaded on the client; its ticks are not judged. */
    @Test
    void aColumnInFlightIsNotJudged() {
        assertArrayEquals(new int[] {0, 0}, fall(20.5, false, false, IN_FLIGHT), "sink");
        assertArrayEquals(new int[] {0, 0}, fall(20.5, false, true, IN_FLIGHT), "gravity");
    }

    @Test
    void hoveringOrFallingWithGravityInAMissingColumnFails() {
        assertTrue(fall(20.5, true, false)[1] > 0);
        assertTrue(fall(20.5, false, true)[1] > 0);
    }

    /** Ground up to y 4. The chunks at block z 480 and on come in tick {@code first}, the ones before it in {@code second}. */
    private static final class Arriving implements BlockStates {
        private final int first;
        private final int second;
        private int tick;

        Arriving(int first, int second) {
            this.first = first;
            this.second = second;
        }

        @Override
        public boolean columnLoaded(int x, int z) {
            return tick >= (z >= 480 ? first : second);
        }

        @Override
        public int state(int x, int y, int z) {
            return y < 4 && columnLoaded(x, z) ? 1 << 4 : 0;
        }
    }

    /**
     * #709: the client sinks into the ground at the edge of two chunks. The one it is in comes, and it is pushed out of
     * the ground towards the other, still empty, by 0.1F a tick: from the middle of a block to a hair inside it. Then
     * that one comes, and the client's own collision does not stop a box that is already in.
     */
    @Test
    void aClientPushedAHairIntoAMissingChunkWalksOnWhenItComes() {
        Arriving world = new Arriving(12, 14);
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.y = 4.0D;
        p.z = 480.5D;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.exact = true;
        double[] in = new double[20];
        int judged = 0;
        for (int i = 0; i < in.length; i++) {
            world.tick = i;
            p.tick(world, 0, 0, false, false);
            in[i] = 480.0D - (p.z - PlayerPhysics.HALF_WIDTH);
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.onGround = p.onGround;
            predictor.tick(world, t);
            if (predictor.judged()) {
                judged++;
                assertTrue(predictor.offset() <= predictor.tolerance(), "tick " + i + " off " + predictor.offset());
            }
        }
        assertTrue(judged > 15, "judged " + judged);
        assertEquals(1.5E-8D, in[13], 1.0E-9D);
        assertEquals(0.0910D, in[14], 1.0E-4D);
        assertEquals(0.1738D, in[15], 1.0E-4D);
    }
}
