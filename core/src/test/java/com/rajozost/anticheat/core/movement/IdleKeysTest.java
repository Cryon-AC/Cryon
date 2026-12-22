package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A 1.9-1.21.1 client sends nothing for a tick that moves less than 0.03 from the last sent position. Its keys may
 * change between two such ticks.
 */
class IdleKeysTest {

    private static final int PROTOCOL = 498;
    private static final BlockStates FLOOR = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return PROTOCOL;
        }
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();
    private double sentX;
    private double sentZ;
    private int hidden;

    /** One tick sneaking with these keys, sent if it moved far enough. */
    private void tick(int forward, int strafe) {
        tick(forward, strafe, true, false);
    }

    /** {@code reminder}: sent wherever it ended, as every 20th tick is. */
    private void tick(int forward, int strafe, boolean sneak, boolean reminder) {
        client.moveSpeed = 0.1F;
        client.crouched = client.sneaking;
        client.sneaking = sneak;
        client.tick(FLOOR, forward, strafe, false, false);
        double dx = client.x - sentX;
        double dz = client.z - sentZ;
        if (!reminder && dx * dx + dz * dz <= 9.0E-4D) {
            hidden++;
            return;
        }
        t.ghosts = hidden;
        hidden = 0;
        t.exact = true;
        t.sneaking = sneak;
        t.x = sentX = client.x;
        t.y = client.y;
        t.z = sentZ = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(FLOOR, t);
    }

    @Test
    void keysPressedBetweenTwoIdleTicksAreFollowed() {
        assertTrue(Protocols.newerThan18(PROTOCOL));
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 10; i++) {
            tick(1, 0);
        }
        assertTrue(predictor.strict());
        // Slides on without keys, then walks back: the second of these ends near where the last packet was sent.
        tick(0, 0);
        tick(0, 0);
        tick(-1, 1);
        assertEquals(2, hidden);
        tick(-1, 1);
        assertEquals(0, hidden);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
        tick(-1, 1);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    @Test
    void theIdleTickThatReleasesSneakStillCrouches() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0, 0, true, true);
        }
        assertTrue(predictor.strict());
        // The pose comes from the tick before: 0.3 of the speed once more, within the 0.03.
        tick(1, 0, false, false);
        assertEquals(1, hidden);
        tick(1, 0, false, false);
        assertEquals(0, hidden);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }
}
