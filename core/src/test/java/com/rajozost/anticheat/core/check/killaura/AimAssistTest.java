package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimF (no overshoot) and AimG (sensitivity only changes in fights); the target stands 2 blocks east. */
class AimAssistTest {

    private static final int TARGET = 7;
    /** Yaw that looks at the target's centre. */
    private static final float ON_TARGET = -90.0F;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw = ON_TARGET;
    private float pitch;
    private double z = 0.5D;

    AimAssistTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, z, true, yaw, pitch, true);
    }

    private void attackTick() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
        tick();
    }

    /** Turns 20 degrees off the target, then slowly back to 2 degrees off its centre; or on through its far edge. */
    private void acquire(boolean overshoot) {
        acquire(overshoot ? 20.0F : 0.0F);
    }

    /** As {@link #acquire(boolean)}, then on by {@code past} degrees more (the hitbox half-width here is 11.3). */
    private void acquire(float past) {
        attackTick();
        yaw = ON_TARGET + 20.0F;
        tick();
        for (int i = 0; i < 6; i++) {
            yaw -= 3.0F;
            tick();
        }
        for (float left = past; left > 0.0F; left -= 5.0F) {
            yaw -= Math.min(5.0F, left);
            tick();
        }
        for (int i = 0; i < 9; i++) {
            tick();
        }
    }

    @Test
    void crosshairThatAlwaysStopsFailsAimF() {
        for (int i = 0; i < OvershootCheck.WINDOW; i++) {
            acquire(false);
        }
        assertTrue(checks.failures(CheckType.AIM_F) >= 1, raised.toString());
    }

    @Test
    void crosshairThatSometimesOvershootsPassesAimF() {
        for (int i = 0; i < 3 * OvershootCheck.WINDOW; i++) {
            acquire(i % 3 == 0);
        }
        assertEquals(0, checks.failures(CheckType.AIM_F), raised.toString());
        assertTrue(checks.judged(CheckType.AIM_F) >= 3 * OvershootCheck.WINDOW);
    }

    @Test
    void steadyTrackerPassesAimF() {
        // 2026-12-19, alfa: a good tracker crosses the centre by a little in 1 of 7 slow approaches (2 degrees off on
        // the entry side becomes 7.5 past it, two thirds of the half-width) and never leaves through the far edge.
        for (int i = 0; i < 3 * OvershootCheck.WINDOW; i++) {
            acquire(i % 7 == 0 ? 9.5F : 0.0F);
        }
        assertEquals(0, checks.failures(CheckType.AIM_F), raised.toString());
    }

    @Test
    void crosshairThatOnlyGrazesTheCentreFailsAimF() {
        // Past the centre by a quarter of the half-width (2.8 degrees) every time: that is resting in the middle, not
        // crossing through.
        for (int i = 0; i < OvershootCheck.WINDOW; i++) {
            acquire(4.8F);
        }
        assertTrue(checks.failures(CheckType.AIM_F) >= 1, raised.toString());
    }

    private static double step(double sensitivity) {
        double f = sensitivity * 0.6D + 0.2D;
        return 0.15D * f * f * f * 8.0D;
    }

    /** Pitch changes of 1-6 whole steps, up and down; attacks every 5 ticks if {@code fight}. */
    private void mouse(Random random, double step, int ticks, boolean fight) {
        for (int i = 0; i < ticks; i++) {
            int counts = 1 + random.nextInt(6);
            double next = pitch + (pitch > 20.0F ? -1 : pitch < -20.0F ? 1 : random.nextBoolean() ? 1 : -1)
                    * counts * step;
            pitch = (float) next;
            if (fight && i % 5 == 0) {
                attackTick();
            } else {
                tick();
            }
        }
    }

    @Test
    void sensitivityThatChangesOnlyInFightsFailsAimG() {
        Random random = new Random(3);
        mouse(random, step(0.5D), 120, false);
        mouse(random, step(0.6D), 200, true);
        mouse(random, step(0.5D), 30, false);
        assertTrue(checks.failures(CheckType.AIM_G) >= 1, raised.toString());
    }

    @Test
    void sameSensitivityInFightsPassesAimG() {
        Random random = new Random(4);
        mouse(random, step(0.5D), 120, false);
        mouse(random, step(0.5D), 200, true);
        mouse(random, step(0.5D), 30, false);
        assertTrue(checks.judged(CheckType.AIM_G) >= 1);
        assertEquals(0, checks.failures(CheckType.AIM_G), raised.toString());
    }

    @Test
    void zoomGlidesInFightsAreNotJudgedAimG() {
        // Live 2026-12-20 (two legit players): a few glides of a zoom or cinematic camera between the fight's mouse
        // turns made the fight's step fall to the calm one / 9 and / 12, which failed AimG.
        Random random = new Random(5);
        mouse(random, step(0.5D), 120, false);
        for (int round = 0; round < 25; round++) {
            mouse(random, step(0.5D), 6, true);
            for (int i = 0; i < 2; i++) {
                pitch += (float) (0.004D + 0.03D * random.nextDouble()) * (random.nextBoolean() ? 1 : -1);
                tick();
            }
        }
        mouse(random, step(0.5D), 30, false);
        assertEquals(0, checks.failures(CheckType.AIM_G), raised.toString());
    }

    /**
     * Simulated smoothing aim against a target that moves sideways (the player strafes at 0.15 block a tick, 2 blocks
     * from it): each tick turns {@code share} of the angle left plus up to {@code noise} mouse steps of noise, rounded
     * to whole mouse steps ("GCD fix"). Three approaches from 40 degrees off.
     */
    private void smoothApproaches(Random random, double step, double minShare, double maxShare, int noise) {
        smoothApproaches(random, step, minShare, maxShare, noise, 1);
    }

    /** As above, turning only every {@code every}-th tick (a slow assist that pauses between its turns). */
    private void smoothApproaches(Random random, double step, double minShare, double maxShare, int noise, int every) {
        mouse(random, step, 120, false);
        for (int approach = 0; approach < 3; approach++) {
            yaw += approach % 2 == 0 ? 40.0F : -40.0F;
            attackTick();
            for (int i = 0; i < 14 * every; i++) {
                z += 0.15D / every;
                double targetYaw = Math.toDegrees(Math.atan2(0.5D - z, 2.0D)) - 90.0D;
                double error = Math.IEEEremainder(targetYaw - yaw, 360.0D);
                double share = minShare + random.nextDouble() * (maxShare - minShare);
                long counts = Math.round(share * error / step) + (noise == 0 ? 0 : random.nextInt(2 * noise + 1) - noise);
                if (i % every == 0) {
                    yaw = (float) (yaw + counts * step);
                }
                if (i % 5 == 4) {
                    attackTick();
                } else {
                    tick();
                }
            }
            z = 0.5D;
            tick();
        }
    }

    @Test
    void fixedShareSmoothingFailsAimH() {
        smoothApproaches(new Random(5), step(0.5D), 0.3D, 0.3D, 0);
        assertTrue(checks.failures(CheckType.AIM_H) >= 1, raised.toString());
    }

    @Test
    void slightlyRandomShareSmoothingFailsAimH() {
        // A "randomised" smoothing of 0.28-0.32 per tick still fits one share within a mouse step at these angles.
        smoothApproaches(new Random(6), step(0.5D), 0.28D, 0.32D, 0);
        assertTrue(checks.failures(CheckType.AIM_H) >= 1, raised.toString());
    }

    @Test
    void handLikeTurnsPassAimH() {
        // Shares that change from tick to tick plus a few mouse counts of noise, like the legit traces.
        smoothApproaches(new Random(7), step(0.5D), 0.1D, 0.7D, 4);
        assertEquals(0, checks.failures(CheckType.AIM_H), raised.toString());
        assertTrue(checks.judged(CheckType.AIM_H) >= 10);
    }

    @Test
    void smoothingEverySecondTickFailsAimH() {
        // A slow assist that turns its share only every second tick: the ticks without a turn do not end the run.
        smoothApproaches(new Random(8), step(0.5D), 0.2D, 0.2D, 0, 2);
        assertTrue(checks.failures(CheckType.AIM_H) >= 1, raised.toString());
    }

    @Test
    void handLikeTurnsWithPausesPassAimH() {
        smoothApproaches(new Random(9), step(0.5D), 0.1D, 0.7D, 4, 2);
        assertEquals(0, checks.failures(CheckType.AIM_H), raised.toString());
    }
}
