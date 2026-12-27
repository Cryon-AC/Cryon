package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** A jump beside a wall after standing still: its height is known, so a wall climbed right after the jump is seen. */
class CutRiseTest {

    /** Stone floor at y = 0, walls at x = 0 and x = 4, and between them now and then a ceiling two or three blocks up. */
    private static final BlockStates ROOM = (x, y, z) -> y == 0 || x <= 0 || x >= 4
            || y == 3 && Math.floorMod(z, 5) == 0 || y == 4 && Math.floorMod(z, 5) == 2 ? 1 << 4 : 0;

    /** The room with snow of any height on its floor, so that a jump may end on the next, higher snow. */
    private static final BlockStates SNOW = (x, y, z) -> y == 1 && x > 0 && x < 4
            ? 78 << 4 | Math.floorMod(x * 5 + z * 3, 8) : ROOM.state(x, y, z);

    private BlockStates room = ROOM;
    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private int failed;

    @Test
    void jumpsBesideWallsAndUnderCeilingsAreFollowed() {
        jumpAround();
    }

    @Test
    void jumpsThatStepUpAreFollowed() {
        room = SNOW;
        jumpAround();
    }

    private void jumpAround() {
        Random random = new Random(7L);
        start(2.5D);
        int forward = 0;
        for (int i = 0; i < 100_000; i++) {
            if (random.nextInt(8) == 0) {
                forward = random.nextInt(3) - 1;
                client.yaw = random.nextFloat() * 360.0F;
            }
            tick(forward, random.nextInt(6) == 0, 0.0D);
        }
        assertEquals(0, failed);
    }

    @Test
    void aWallClimbedRightAfterTheJumpFails() {
        for (double up : new double[]{0.1D, 0.2D, 0.3D}) {
            start(0.0D);
            client.x = 1.3D;
            client.z = 1.5D;
            client.yaw = 90.0F;
            for (int i = 0; i < 40; i++) {
                tick(i < 5 ? 1 : 0, false, 0.0D);
            }
            tick(1, true, 0.0D);
            assertEquals(0, failed);
            tick(1, false, up);
            assertEquals(1, failed, "up " + up);
        }
    }

    @Test
    void aHigherJumpBesideAWallFails() {
        start(0.0D);
        client.x = 1.3D;
        client.z = 1.5D;
        client.yaw = 90.0F;
        for (int i = 0; i < 40; i++) {
            tick(i < 5 ? 1 : 0, false, 0.0D);
        }
        tick(1, true, 0.44D);
        assertTrue(failed == 1);
    }

    private void start(double x) {
        client.place(x, 1.0D, 1.5D);
        client.onGround = true;
        client.motionX = 0.0D;
        client.motionY = 0.0D;
        client.motionZ = 0.0D;
        predictor.forget();
        t.exact = false;
        t.x = Double.MAX_VALUE;
        failed = 0;
    }

    /** {@code up}: the height the client goes instead of its own, if not 0. */
    private void tick(int forward, boolean jump, double up) {
        double before = client.y;
        client.moveSpeed = 0.1F;
        client.tick(room, forward, 0, jump, false);
        if (up != 0.0D) {
            client.y = before + up;
        }
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = !(dx * dx + dy * dy + dz * dz <= 9.0E-4D);
        if (t.exact) {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        }
        t.yaw = client.yaw;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(room, t);
        failed += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
    }
}
