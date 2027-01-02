package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** In a cobweb most positions are left out, but no motion outlives a tick there: each sent position is held to it. */
class WebHoldTest {

    private static final int STONE = 1 << 4;
    private static final int WEB = 30 << 4;

    private final BlockStates world = (x, y, z) -> y == 0 ? STONE : y > 0 && y < 12 ? WEB : 0;
    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private int sent;

    @Test
    void sinkingAndWalkingIsFollowed() {
        for (int i = 0; i < 2000; i++) {
            tick(i / 7 % 3 - 1, i / 5 % 3 - 1, i % 90 > 80);
            assertTrue(!predictor.judged() || predictor.offset() <= predictor.tolerance(), "tick " + i);
        }
        assertTrue(sent > 200, "sent " + sent);
    }

    @Test
    void aStepOfAnOpenPlaceFails() {
        int seen = 0;
        int steps = 0;
        for (int i = 0; i < 600; i++) {
            boolean step = i > 40 && i % 20 == 0;
            if (step) {
                // As far as a walk without the cobweb goes in a tick.
                client.x += 0.08D;
                steps++;
            }
            tick(1, 0, false);
            seen += step && predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
        assertEquals(steps, seen);
    }

    /**
     * Sneaks along a cobweb at its head that it may have broken, and sprints out. Which of its first moves the cobweb
     * held is not known, so neither is the motion they leave.
     */
    @Test
    void sprintingOutBesideAWebIsFollowed() {
        for (int x = 0; x < 30; x++) {
            for (int sneaks = 108; sneaks <= 120; sneaks += 6) {
                for (int runs = 150; runs <= 160; runs += 5) {
                    sprintOut(-0.3D + x * 0.001D, sneaks, runs);
                }
            }
        }
    }

    private static void sprintOut(double x, int sneaks, int runs) {
        int[] tick = {0};
        BlockStates own = (bx, y, bz) -> y == 0 ? STONE : bx == 0 && y == 2 && bz == 0 ? WEB : 0;
        BlockStates told = (bx, y, bz) -> own.state(bx, y, bz) | (y == 2 && bx == 0 && bz == 0 && tick[0] < 3
                ? BlockStates.OR_AIR : 0);
        PlayerPhysics p = new PlayerPhysics();
        p.x = x;
        p.y = 1.0D;
        p.z = 0.6D;
        MovementPredictor engine = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        for (int i = 0; i < 17; i++) {
            tick[0] = i;
            t.sneaking = i >= 5 && i < 11;
            p.airSprinting = t.sprinting;
            t.sprinting = i >= 11;
            t.yaw = t.sprinting ? runs : sneaks;
            p.yaw = t.yaw;
            p.sneaking = t.sneaking;
            p.sprinting = t.sprinting;
            p.moveSpeed = t.sprinting ? t.sprintSpeed : 0.1F;
            p.tick(own, t.sprinting ? 1 : 0, t.sneaking ? 1 : t.sprinting ? -1 : 0, false, false);
            double dx = p.x - t.x;
            double dy = p.y - t.y;
            double dz = p.z - t.z;
            t.exact = dx * dx + dy * dy + dz * dz > 9.0E-4D;
            if (t.exact) {
                t.x = p.x;
                t.y = p.y;
                t.z = p.z;
            }
            t.onGround = p.onGround;
            engine.tick(told, t);
            assertTrue(!engine.judged() || engine.offset() <= engine.tolerance(), "from " + x + ", " + sneaks + ", "
                    + runs + ", tick " + i + ": off " + engine.offset());
        }
    }

    private void tick(int forward, int strafe, boolean jump) {
        if (sent == 0) {
            client.x = 0.5D;
            client.y = 9.0D;
            client.z = 0.5D;
        }
        client.moveSpeed = 0.1F;
        client.tick(world, forward, strafe, jump, false);
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = sent == 0 || dx * dx + dy * dy + dz * dz > 9.0E-4D;
        if (t.exact) {
            sent++;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        }
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(world, t);
    }
}
