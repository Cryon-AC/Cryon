package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** How far up a step of a client before 1.21 tries to go, as Mojang's own clients do. */
class StepUpTest {

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] LECTERN = {0, 0, 0, 1, 0.125D, 1, 0.25D, 0.125D, 0.25D, 0.75D, 0.875D, 0.75D};
    private static final BlockTable TABLE;
    private static final int STONE = BlockTable.FIRST;
    private static final int LECTERNS = BlockTable.FIRST + 1;

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(LECTERN, LECTERN, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        TABLE = b.build();
    }

    private interface Blocks {
        int at(int x, int y, int z);
    }

    private static BlockStates world(int protocol, Blocks blocks) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return blocks.at(x, y, z);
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

    /**
     * Somebody who lies in front of two lecterns, one on the other: grown into the lower one, the box goes up to the
     * next eighth of its foot only, not to the upper one. From there the foot still stops it.
     */
    @Test
    void aShapeStopsTheWayUpAtTheNextLineOfItsGrid() {
        for (int protocol : new int[] {Protocols.V1_16, Protocols.V1_18, Protocols.V1_20_5}) {
            PlayerPhysics client = new PlayerPhysics();
            client.protocol = protocol;
            client.x = 0.5D;
            client.y = 64.0D;
            client.z = 1.4D;
            client.onGround = true;
            client.body = Body.SWIMMING;
            client.motionY = -0.0784000015258789D;
            client.motionZ = -0.9D;
            client.tick(world(protocol, (x, y, z) -> y == 63 ? STONE : z == 0 && (y == 64 || y == 65) ? LECTERNS : 0),
                    0, 0, false, false);
            assertEquals(64.0D, client.y, "" + protocol);
            assertEquals(1.300000011920929D, client.z, 1.0E-9D, "" + protocol);
        }
    }

    /**
     * Off a block, against the wall of a shaft: a client before 1.18 measures a move along one axis from each block, so
     * its step comes a bit of a double nearer to the wall, goes all the way down again, and lands by that rounding.
     */
    @Test
    void theLastBitOfAMoveAlongOneAxis() {
        for (int protocol : new int[] {Protocols.V1_16, Protocols.V1_18}) {
            PlayerPhysics client = new PlayerPhysics();
            client.protocol = protocol;
            client.x = 0.38864116145662114D;
            client.y = 73.0D;
            client.z = 0.5D;
            client.onGround = true;
            client.motionX = -0.15D;
            client.motionY = -0.0784000015258789D;
            client.tick(world(protocol, (x, y, z) -> (x != 0 || z != 0) && y < 75 ? STONE : y == 75 ? STONE : 0),
                    0, 0, false, false);
            assertEquals(72.92159999847412D, client.y, 1.0E-9D, "" + protocol);
            assertEquals(protocol < Protocols.V1_18, client.onGround, "" + protocol);
        }
    }
}
