package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A 1.20.5+ client the last bit of a double below the top of the stone it stands on, over the edge to honey: only if the
 * stone is the last block it collides with ({@code Shapes.collide}) does the tick put it on top. Else its feet stay in
 * the honey's block, which slows it.
 */
class LastBoxTest {

    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};
    private static final double[] LOW = {0, 0, 0, 1, 0.9375D, 1};
    private static final BlockTable TABLE;
    private static final int STONE = BlockTable.FIRST;
    private static final int HONEY = BlockTable.FIRST + 1;
    private static final double BELOW = Math.nextDown(64.0D);

    static {
        BlockTable.Builder b = new BlockTable.Builder();
        b.add(CUBE, CUBE, 0.6F, 1.0F, 1.0F, 0, BlockTable.MOTION);
        b.add(LOW, CUBE, 0.6F, 0.4F, 1.0F, 0, BlockTable.MOTION);
        TABLE = b.build();
    }

    /** Stone up to x 0 and honey from 1, a wall of stone before (z -1) and behind (z 1). */
    private static BlockStates world(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                if (z != 0) {
                    return y == 63 || y == 64 ? STONE : 0;
                }
                return y != 63 ? 0 : x > 0 ? HONEY : STONE;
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

    private static PlayerPhysics walk(int protocol, double z, double motionZ) {
        PlayerPhysics client = new PlayerPhysics();
        client.x = 1.2588766741123658D;
        client.y = BELOW;
        client.z = z;
        client.onGround = true;
        client.motionX = -0.1156363544200132D;
        client.motionY = -0.049D; // not down to the honey
        client.motionZ = motionZ;
        client.tick(world(protocol), 0, 0, false, false);
        assertTrue(client.onGround);
        return client;
    }

    @Test
    void theStoneLast() {
        for (int protocol : new int[] {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11}) {
            PlayerPhysics client = walk(protocol, 0.30000001192092896D, -0.05D);
            assertEquals(64.0D, client.y, protocol + " is put on top");
            assertEquals(client.wantedX * 0.91D * 0.6D, client.motionX, 1.0E-6D, "" + protocol);
        }
    }

    @Test
    void theWallLast() {
        for (int protocol : new int[] {Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_11}) {
            PlayerPhysics client = walk(protocol, 0.699999988079071D, 0.05D);
            assertEquals(BELOW, client.y, protocol + " keeps the rounding");
            assertEquals(client.wantedX * 0.91D * 0.6D * 0.4D, client.motionX, 1.0E-6D, "" + protocol);
        }
    }
}
