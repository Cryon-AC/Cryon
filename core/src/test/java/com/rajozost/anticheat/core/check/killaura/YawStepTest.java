package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** KillAuraD's second rule: a yaw that is no whole mouse step in a tick whose pitch is. No attack anywhere. */
class YawStepTest {

    private static final float[] SENSITIVITIES = {0.0F, 0.15F, 0.35F, 0.5F, 0.75F, 1.0F};

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
    private final Random random = new Random(7);
    private long nanos = 1;
    private short transaction;
    private float yaw;
    private float pitch;

    YawStepTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        answer();
        send();
    }

    private void answer() {
        ctx.serverTransaction(nanos, 0, --transaction, false);
        ctx.clientTransaction(nanos, 0, transaction, true);
    }

    private void send() {
        nanos += 50_000_000L;
        ctx.clientFlying(nanos, true, 0.5D, 64.0D, 0.5D, true, yaw, pitch, true);
    }

    private static float step(float sensitivity) {
        float f = sensitivity * 0.6F + 0.2F;
        return f * f * f * 8.0F;
    }

    /** Three frames of a hand on the mouse, each axis with its own step; the pitch stays near the horizon. */
    private void hand(float yawStep, float pitchStep) {
        for (int frame = 0; frame < 3; frame++) {
            yaw = (float) (yaw + 0.15D * (float) (random.nextInt(41) - 20) * yawStep);
            int back = pitch > 20.0F ? -4 : pitch < -20.0F ? 4 : 0;
            pitch = (float) (pitch + 0.15D * (float) (random.nextInt(9) - 4 + back) * pitchStep);
        }
    }

    private long failures() {
        return checks.failures(CheckType.KILLAURA_D);
    }

    @Test
    void handAtEverySensitivityPasses() {
        for (float s : SENSITIVITIES) {
            for (int i = 0; i < 6000; i++) {
                hand(step(s), step(s));
                send();
            }
        }
        assertEquals(0, failures());
        assertTrue(checks.judged(CheckType.KILLAURA_D) > 20_000);
    }

    @Test
    void assistOnTheYawAloneIsConfirmed() {
        for (int i = 0; i < 1200; i++) {
            hand(step(0.5F), step(0.5F));
            if (i % 10 == 0) {
                yaw += (float) random.nextGaussian() * 3.0F;
            }
            send();
        }
        assertTrue(checks.violations(CheckType.KILLAURA_D) > 0);
    }

    /** A "GCD fix" that rounds the angle itself to 0.15 degrees, whatever the player's sensitivity. */
    @Test
    void yawRoundedToAForeignStepIsConfirmed() {
        for (int i = 0; i < 1200; i++) {
            hand(step(0.35F), step(0.35F));
            if (i % 10 < 3) {
                yaw = (float) (Math.rint(yaw / 0.15D) * 0.15D);
            }
            send();
        }
        assertTrue(checks.violations(CheckType.KILLAURA_D) > 0);
    }

    /** A flick of more than half a circle in one tick (few frames, a fast mouse) is whole steps as it was turned. */
    @Test
    void flicksOfMoreThanHalfACirclePass() {
        for (float s : SENSITIVITIES) {
            for (int i = 0; i < 3000; i++) {
                hand(step(s), step(s));
                if (i % 8 == 0) {
                    int counts = (int) ((190.0F + random.nextFloat() * 120.0F) / (0.15F * step(s)));
                    yaw = (float) (yaw + 0.15D * (float) (i % 16 == 0 ? counts : -counts) * step(s));
                }
                send();
            }
        }
        assertEquals(0, failures());
    }

    @Test
    void anotherSensitivityForTheYawPasses() {
        for (int i = 0; i < 6000; i++) {
            hand(step(0.62F), step(0.5F));
            send();
        }
        assertEquals(0, failures());
    }

    @Test
    void smoothedCameraAndServerRotationsPass() {
        float smoothYaw = 0.0F;
        float smoothPitch = 0.0F;
        for (int i = 0; i < 12_000; i++) {
            float fromYaw = yaw;
            float fromPitch = pitch;
            hand(step(0.5F), step(0.5F));
            if (i / 60 % 4 == 3) {
                smoothYaw += (yaw - fromYaw - smoothYaw) * 0.37F;
                smoothPitch += (pitch - fromPitch - smoothPitch) * 0.37F;
                yaw = fromYaw + smoothYaw;
                pitch = fromPitch + smoothPitch;
            } else if (i % 25 == 0) {
                yaw = random.nextFloat() * 360.0F;
                ctx.serverPlayerPosLook(nanos + 1, 0.5D, 64.0D, 0.5D, yaw, pitch, 0);
                send();
                answer();
            }
            send();
        }
        assertEquals(0, failures());
        assertTrue(checks.judged(CheckType.KILLAURA_D) > 1000);
    }
}
