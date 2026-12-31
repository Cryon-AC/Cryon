package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** A boat over a sprinter in the water keeps it low, with its eyes in the water: it swims, also when the boat is gone. */
class HeldSwimTest {

    private static final int SPRINTS = 10;
    private static final int COMES = 30;
    private static final int LEAVES = 40;
    private static final int JUMPS = 60;
    private static final int TICKS = 70;

    private static BlockStates pool(int protocol) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y < 0 ? 1 << 4 : y < 60 ? 9 << 4 : 0;
            }

            @Override
            public int protocol() {
                return protocol;
            }
        };
    }

    @Test
    void whoABoatPushedUnderSwimsOn() {
        for (int protocol : new int[] {Protocols.V1_20_5, Protocols.V1_21_11, Protocols.V26_4}) {
            BlockStates w = pool(protocol);
            PlayerPhysics client = new PlayerPhysics();
            client.x = 8.5D;
            client.y = 59.15D;
            client.z = 8.5D;
            client.pitch = -31.0F;
            MovementPredictor predictor = new MovementPredictor();
            ClientTick t = new ClientTick();
            t.protocol = protocol;
            t.exact = true;
            int judged = 0;
            for (int i = 0; i < TICKS; i++) {
                client.airSprinting = client.sprinting;
                client.sprinting = i >= SPRINTS;
                client.moveSpeed = client.sprinting ? (float) (0.1D * 1.3D) : 0.1F;
                t.sprinting = client.sprinting;
                if (i == COMES) {
                    client.body = Body.SWIMMING;
                }
                t.besideVehicle = i >= COMES && i < LEAVES;
                t.noJudge = t.besideVehicle;
                assertTrue(i != JUMPS || (client.body & Body.SWIMS) != 0, protocol + ": swims");
                client.tick(w, 1, 0, i >= JUMPS, false);
                if (!t.besideVehicle) {
                    client.poses.endPose(w);
                }
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
                t.yaw = client.yaw;
                t.pitch = client.pitch;
                t.onGround = client.onGround;
                predictor.tick(w, t);
                if (i >= JUMPS && predictor.judged()) {
                    judged++;
                    assertEquals(0.0D, predictor.offset(), predictor.tolerance(), protocol + " tick " + i);
                }
            }
            assertTrue(judged > 5, protocol + ": judged " + judged);
        }
    }
}
