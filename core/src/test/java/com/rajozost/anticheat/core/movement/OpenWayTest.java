package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
import org.junit.jupiter.api.Test;

/** Among steps and edges with positions left out: every way a client goes is followed, and a push it cannot make is seen. */
class OpenWayTest {

    private static final int STONE = 1 << 4;
    private static final int SOUL_SAND = 88 << 4;
    private static final int WEB = 30 << 4;

    /** Stone, slabs, soul sand and holes at y = 1 on a floor, a cobweb here and there. */
    private static final BlockStates STEPS = (x, y, z) -> {
        int h = Math.floorMod(x * 7 + z * 13 + x * z, 11);
        return y == 0 ? STONE : y == 1 ? h < 3 ? STONE : h < 5 ? 44 << 4 : h == 5 ? SOUL_SAND : h == 6 ? WEB : 0 : 0;
    };

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final ClientTick t = new ClientTick();
    private final Random random = new Random(3L);
    private int forward;
    private int strafe;
    private boolean jump;
    private boolean sneak;
    private int hidden;

    @Test
    void walkingSneakingAndFallingIsFollowed() {
        for (int trig : new int[] {PlayerPhysics.TRIG_VANILLA, PlayerPhysics.TRIG_FAST}) {
            start(trig);
            hidden = 0;
            for (int i = 0; i < 60_000; i++) {
                keys();
                tick(0.0D);
                assertTrue(!missed(), "trig " + trig + " tick " + i + " off " + predictor.offset());
            }
            assertTrue(hidden > 5_000, "hidden " + hidden);
        }
    }

    @Test
    void aPushAfterAPositionLeftOutIsSeen() {
        start(PlayerPhysics.TRIG_VANILLA);
        int pushes = 0;
        int seen = 0;
        int wait = 0;
        for (int i = 0; i < 60_000; i++) {
            keys();
            boolean push = --wait < 0 && !t.exact && client.onGround;
            tick(push ? 0.1D : 0.0D);
            if (push) {
                wait = 40;
                pushes++;
                seen += missed() ? 1 : 0;
                start(PlayerPhysics.TRIG_VANILLA);
            }
        }
        assertTrue(pushes > 300 && seen > pushes * 3 / 4, seen + " of " + pushes);
    }

    @Test
    void standingStillLeavesNoMotion() {
        start(PlayerPhysics.TRIG_VANILLA);
        forward = 0;
        for (int i = 0; i < 30; i++) {
            tick(0.0D);
        }
        tick(0.04D);
        assertEquals(true, missed());
    }

    private void keys() {
        if (random.nextInt(6) == 0) {
            forward = random.nextInt(3) - 1;
            strafe = random.nextInt(3) - 1;
            sneak = random.nextBoolean();
            client.yaw += (random.nextFloat() - 0.5F) * 200.0F;
        }
        jump = random.nextInt(12) == 0;
    }

    private void start(int trig) {
        client.place(0.5D, 3.0D, 0.5D);
        client.trig = trig;
        client.motionX = 0.0D;
        client.motionY = 0.0D;
        client.motionZ = 0.0D;
        client.onGround = false;
        client.inWeb = false;
        predictor.forget();
        t.x = Double.MAX_VALUE;
        jump = false;
        sneak = false;
        for (int i = 0; i < 12; i++) {
            tick(0.0D);
        }
    }

    private boolean missed() {
        return predictor.judged() && predictor.offset() > predictor.tolerance();
    }

    /** {@code push}: how much further the client goes than its keys take it. */
    private void tick(double push) {
        client.moveSpeed = 0.1F;
        client.sneaking = sneak;
        client.tick(STEPS, forward, strafe, jump, false);
        client.x += push;
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = !(dx * dx + dy * dy + dz * dz <= 9.0E-4D);
        if (t.exact) {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        } else {
            hidden++;
        }
        t.yaw = client.yaw;
        t.onGround = client.onGround;
        t.sneaking = sneak;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(STEPS, t);
    }
}
