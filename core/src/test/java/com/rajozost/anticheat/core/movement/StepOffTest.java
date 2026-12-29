package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import java.util.function.IntBinaryOperator;
import org.junit.jupiter.api.Test;

/**
 * A 1.21+ client that falls onto a low block, steps up onto a full one and off it again in the same move: it stands on
 * nothing, and the block under its centre slows it ({@code Entity.getOnPos} without a {@code mainSupportingBlockPos}).
 */
class StepOffTest {

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] LOW = {0, 0, 0, 1, 0.875D, 1};
    private static final BlockTable TABLE;
    private static final int MUD = BlockTable.FIRST;
    private static final int STONE = BlockTable.FIRST + 1;
    private static final int SOUL_SAND = BlockTable.FIRST + 2;
    private static final int ICE = BlockTable.FIRST + 3;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(LOW, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(LOW, CUBE, 0.6F, 0.4F, 1.0F, 0, BlockTable.MOTION);
        b.add(CUBE, CUBE, 0.98F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        TABLE = b.build();
    }

    private static BlockStates world(int protocol) {
        return world(protocol, (x, z) -> x == -4 && z < -2 ? MUD : x == -5 && z >= -2 ? SOUL_SAND : STONE);
    }

    private static BlockStates world(int protocol, IntBinaryOperator floor) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y != 50 ? 0 : floor.applyAsInt(x, z);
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

    @Test
    void theBlockUnderItsCentreSlowsIt() {
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_11}) {
            PlayerPhysics client = new PlayerPhysics();
            client.x = -3.6672954309720307D;
            client.y = 50.92159999847412D;
            client.z = -2.699999988079071D;
            client.motionX = -0.656407735074942D;
            client.motionY = -0.5407403342933028D;
            client.motionZ = 1.0109125074625394D;
            client.tick(world(protocol), 0, 0, false, false);
            assertTrue(client.onGround);
            assertEquals(51.0D, client.y);
            assertTrue(client.x + 0.3D < -4.0D, "off the stone: " + client.x);
            assertEquals(client.wantedX * 0.91D * 0.4D, client.motionX, 1.0E-6D, "" + protocol);
        }
    }

    /** Off the stone's end onto lower soul sand, along ice its box touched, which held it or not by a rounding. */
    @Test
    void iceItTouchedMayHaveHeldIt() {
        BlockStates world = world(Protocols.V1_21_4, (x, z) -> x < 0 ? ICE : z < 3 ? STONE : SOUL_SAND);
        for (int i = 1; i <= 200; i++) {
            double motion = 2.0E-4D * i;
            assertTrue(unsure(world, 0.30000001192092896D, motion), "touches it, x +" + motion);
            assertFalse(unsure(world, 0.35D, motion), "beside it, x +" + motion);
        }
    }

    private static boolean unsure(BlockStates world, double x, double motionX) {
        PlayerPhysics client = new PlayerPhysics();
        client.x = x;
        client.y = 51.0D;
        client.z = 3.25D;
        client.onGround = true;
        client.motionX = motionX;
        client.motionY = -0.0784000015258789D;
        client.motionZ = 0.1D;
        client.tick(world, 0, 0, false, false);
        assertTrue(client.onGround && client.z - 0.3D > 3.0D, "off the stone: " + client.z);
        return client.uncertain;
    }

    @Test
    void whatRestsKeepsTheMotionOfItsEffects() {
        OwnTraits own = new OwnTraits();
        assertEquals(-0.08D * TickFollower.DRAG, own.fallsOn(0.0D));
        assertEquals(-0.08D * TickFollower.DRAG, own.otherLift(0.1D, 0.3D));
        assertEquals((0.3D - 0.08D) * TickFollower.DRAG, own.otherLift(-0.0784D, 0.3D));
        own.levitation = 2;
        assertEquals(0.0196D, own.fallsOn(0.0D), 1.0E-6D);
        assertEquals(0.0196D, own.otherLift(0.06D, 0.06D), 1.0E-6D);
        assertEquals((0.06D + 0.04D * 0.2D) * 0.98D, own.otherLift(own.fallsOn(0.0D), 0.06D), 1.0E-6D);
    }
}
