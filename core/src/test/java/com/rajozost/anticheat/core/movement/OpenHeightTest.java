package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** A client that walks off the edge of a block and jumps, while the block goes away on the server. */
class OpenHeightTest {

    private static final int[] RELEASES = {Protocols.V1_8, Protocols.V1_20, Protocols.V1_21_11};

    /** One block to stand on, until it is gone. */
    private static final class Block implements BlockStates {
        private final int protocol;
        private boolean there = true;

        Block(int protocol) {
            this.protocol = protocol;
        }

        @Override
        public int state(int x, int y, int z) {
            return there && x == 0 && y == 0 && z == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return protocol;
        }
    }

    /**
     * How much too high the client was found in the tick it jumps, {@code late} ticks after the one that left it beside
     * the block.
     */
    private static double jump(int protocol, int late) {
        Block seen = new Block(protocol);
        Block world = new Block(protocol);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = -0.2D;
        client.moveSpeed = 0.1F;
        client.onGround = true;
        OpenHeight height = new OpenHeight();
        height.forget();
        ClientTick t = new ClientTick();
        t.protocol = protocol;
        t.exact = true;
        int beside = -1;
        double off = 0.0D;
        for (int i = 0; i < 40 && beside < late; i++) {
            boolean jumps = beside == late - 1;
            world.there = beside < 0;
            client.onGround |= jumps; // from the second tick on only by its own word
            client.tick(seen, i < 8 ? 0 : 1, 0, jumps, false);
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.onGround = client.onGround;
            off = Math.max(Math.abs(height.miss(world, t, Margins.EPSILON)),
                    height.climbed(world, t, Margins.EPSILON, 0));
            height.next(world, t, false, false, false);
            beside += beside >= 0 || client.z - PlayerPhysics.HALF_WIDTH >= 1.0D ? 1 : 0;
        }
        assertEquals(late, beside);
        assertTrue(client.motionY > 0.3D, "it jumped");
        return off;
    }

    @Test
    void theBlockTheLastTickBeganOnHeldIt() {
        for (int protocol : RELEASES) {
            assertEquals(0.0D, jump(protocol, 1), protocol + "");
        }
    }

    @Test
    void afterThatNothingDoes() {
        for (int protocol : RELEASES) {
            assertTrue(jump(protocol, 2) > 0.4D, protocol + "");
        }
    }
}
