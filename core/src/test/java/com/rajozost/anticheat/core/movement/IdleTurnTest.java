package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/**
 * From 1.18.2 a client leaves out only what moves less than 0.0002, so a tick it sent as a look alone is judged nearly as
 * exactly as one with a position, and a tick without a packet may have come before it.
 */
class IdleTurnTest {

    private static final double THRESHOLD = 2.0E-4D;
    /** Floor, and a wall at x = 1. */
    private static final BlockStates WALL = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 || x == 1 && y < 4 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return Protocols.V1_18_2;
        }
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();
    private float sentYaw;
    private int hidden;

    private void tick(float yaw, int forward) {
        client.yaw = yaw;
        client.moveSpeed = 0.1F;
        client.tick(WALL, forward, 0, false, false);
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = dx * dx + dy * dy + dz * dz > THRESHOLD * THRESHOLD;
        if (!t.exact && yaw == sentYaw) {
            hidden++;
            return;
        }
        t.protocol = Protocols.V1_18_2;
        t.ghosts = hidden;
        hidden = 0;
        if (t.exact) {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        }
        t.yaw = sentYaw = yaw;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(WALL, t);
    }

    /**
     * Slides along the wall, and a tick with the forward key into the wall and a little back stops it: no packet.
     * Then it lets go and turns. Without the tick before it, the turn alone would have slid on.
     */
    @Test
    void aTickWithoutAPacketMayComeBeforeALook() {
        client.x = 0.7D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0.0F, 1);
        }
        tick(1.0F, 0);
        tick(2.0F, 0);
        // The slide left after one more tick, and the look that turns the key's push of 0.098 against it.
        double slide = client.motionZ * 0.6D * 0.91D;
        assertTrue(slide > 0.01D && slide < 0.05D, "slides " + slide);
        float into = (float) -Math.toDegrees(Math.acos(-slide / 0.098D));
        tick(into, 0);
        assertTrue(t.exact);
        assertTrue(predictor.strict());
        tick(into, 1);
        assertEquals(1, hidden);
        tick(into + 5.0F, 0);
        assertFalse(t.exact);
        assertEquals(1, t.ghosts);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D);
    }

    /** The same without the tick before it: a client cannot stop its slide. */
    @Test
    void aSlideThatStopsWithoutOneFails() {
        client.x = 0.7D;
        client.y = 1.0D;
        client.z = 0.5D;
        client.onGround = true;
        for (int i = 0; i < 20; i++) {
            tick(0.0F, 1);
        }
        tick(1.0F, 0);
        tick(2.0F, 0);
        client.motionZ = 0.0D;
        tick(3.0F, 0);
        assertFalse(t.exact);
        assertTrue(predictor.judged());
        assertTrue(predictor.offset() > 0.01D, "off " + predictor.offset());
    }
}
