package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * A client that has hovered right on the floor since it joined, and says so. It ends where a walk would, only its on-ground
 * differs. A tick may have been left out before each (1.9 to 1.21.1), and still it has to be known in the end.
 */
class NeverOnGroundTest {

    private static final BlockStates FLOOR = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return Protocols.V1_21;
        }
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();

    private void tick() {
        client.onGround = false;
        client.motionY = 0.0D;
        client.moveSpeed = 0.1F;
        client.tick(FLOOR, 1, 0, false, false);
        client.endPose(FLOOR);
        t.protocol = Protocols.V1_21;
        t.exact = true;
        t.ghosts = 1;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = false;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(FLOOR, t);
    }

    @Test
    void itIsJudgedAndFails() {
        client.x = 0.5D;
        client.y = 1.0D;
        client.z = 0.5D;
        for (int i = 0; i < 20; i++) {
            tick();
        }
        for (int i = 0; i < 20; i++) {
            tick();
            assertTrue(predictor.judged() && predictor.strict(), "tick " + i);
            assertTrue(predictor.groundMismatch() || predictor.offset() > predictor.tolerance(), "tick " + i);
        }
    }
}
