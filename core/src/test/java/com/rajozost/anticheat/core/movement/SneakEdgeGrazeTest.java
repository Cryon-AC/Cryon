package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A crawling client falls inside a slab with the shift key down. Moved down as far as it may still step, its box ends
 * 1.4E-8 inside the slab: nothing for a shape that is no whole block, so no edge holds the client.
 */
class SneakEdgeGrazeTest {

    /** Stone below 64, and {@code block} at 65. */
    private static PredictionWorld world(int block) {
        return new PredictionWorld() {
            @Override
            public int state(int x, int y, int z) {
                return y < 64 ? 1 << 4 : y == 65 && x == 0 && z == 0 ? block << 4 : 0;
            }

            @Override
            public void at(long ackedSequence) {
            }

            @Override
            public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                return true;
            }
        };
    }

    private static double moved(int protocol, int block) {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.y = 64.92159999847412D;
        p.z = 0.5D;
        p.body = Body.SWIMMING;
        p.sneaking = true;
        p.crouched = true;
        p.moveSpeed = 0.1F;
        p.fallDistance = 0.0784000015258789D;
        p.motionX = 0.05D;
        p.motionY = -0.1552320045166016D;
        p.tick(new ModernBlocks().of(world(block), protocol, 0), 0, 0, false, false);
        return p.x - 0.5D;
    }

    @Test
    void aSlabThatTheBoxGrazesIsNoGround() {
        for (int protocol : new int[] {Protocols.V1_17, Protocols.V1_18_2, 763, 765}) {
            assertEquals(0.05D, moved(protocol, 44), 1.0E-9D, Protocols.name(protocol));
        }
    }

    @Test
    void aWholeBlockIs() {
        for (int protocol : new int[] {Protocols.V1_17, Protocols.V1_18_2, 763, 765}) {
            assertTrue(moved(protocol, 1) < 0.01D, Protocols.name(protocol));
        }
    }
}
