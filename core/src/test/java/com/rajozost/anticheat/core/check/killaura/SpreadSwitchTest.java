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

/** AimI (aim error spread over 20 hits) and KillAuraN (smoothed turn onto a new target). */
class SpreadSwitchTest {

    private static final int A = 7;
    private static final int B = 8;
    /** Target A stands at (2.5, 64, 0.5), B at (2.5, 64, 2.2), 40 degrees apart from the player at (0.5, 64, 0.5). */
    private static final double AX = 2.5D;
    private static final double AZ = 0.5D;
    private static final double BX = 2.5D;
    private static final double BZ = 2.2D;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw = -90.0F;
    private float pitch;
    private double x = 0.5D;
    private double z = 0.5D;

    SpreadSwitchTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, A, (int) (AX * 32), 64 * 32, (int) (AZ * 32));
        ctx.serverSpawnPlayer(3, B, (int) (BX * 32), 64 * 32, (int) (BZ * 32));
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientTransaction(5, 0, (short) -1, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, x, 64, z, true, yaw, pitch, true);
    }

    private void attackTick(int target) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, target);
        tick();
    }

    private double towards(double tx, double tz) {
        return Math.toDegrees(Math.atan2(tz - z, tx - x)) - 90.0D;
    }

    private static double step(double sensitivity) {
        double f = sensitivity * 0.6D + 0.2D;
        return 0.15D * f * f * f * 8.0D;
    }

    /** Calm pitch changes of whole mouse steps, so KillAuraD learns the step. */
    private void calm(Random random, double step) {
        for (int i = 0; i < 120; i++) {
            pitch = (float) (pitch + (pitch > 20.0F ? -1 : pitch < -20.0F ? 1 : random.nextBoolean() ? 1 : -1)
                    * (1 + random.nextInt(6)) * step);
            tick();
        }
    }

    /** The player strafes past target A (6 blocks along z, 2 blocks away), hitting every 5 ticks, 40 hits. */
    private void strafeAndHit(Random random, double noise) {
        z = -2.5D;
        for (int i = 0; i < 200; i++) {
            z += 0.03D;
            yaw = (float) (towards(AX, AZ) + (random.nextDouble() * 2.0D - 1.0D) * noise);
            if (i % 5 == 4) {
                attackTick(A);
            } else {
                tick();
            }
        }
    }

    @Test
    void auraOnTheCentreFailsAimI() {
        strafeAndHit(new Random(1), 0.0D);
        assertTrue(checks.failures(CheckType.AIM_I) >= 1, raised.toString());
    }

    @Test
    void auraWithSmallJitterFailsAimI() {
        // Uniform +-1.5 degrees has a spread of 0.87 degree: under the limit.
        strafeAndHit(new Random(2), 1.5D);
        assertTrue(checks.failures(CheckType.AIM_I) >= 1, raised.toString());
    }

    @Test
    void handAimPassesAimI() {
        // A hand hits anywhere within +-4 degrees of the centre (spread 2.3), legit traces at least 1.45.
        strafeAndHit(new Random(3), 4.0D);
        assertEquals(0, checks.failures(CheckType.AIM_I), raised.toString());
        assertTrue(checks.judged(CheckType.AIM_I) >= 10);
    }

    @Test
    void standingStillIsNotJudgedByAimI() {
        for (int i = 0; i < 100; i++) {
            attackTick(A);
        }
        assertEquals(0, checks.judged(CheckType.AIM_I));
    }

    /**
     * Hits A, then turns onto B (or back) with {@code share} of the angle left per tick plus up to {@code noise} mouse
     * counts, rounded to whole mouse steps, and hits it after 8 ticks; {@code switches} times.
     */
    private void switches(Random random, double step, double minShare, double maxShare, int noise, int switches) {
        calm(random, step);
        yaw = (float) towards(AX, AZ);
        attackTick(A);
        attackTick(A);
        int to = B;
        for (int s = 0; s < switches; s++) {
            double tx = to == B ? BX : AX;
            double tz = to == B ? BZ : AZ;
            for (int i = 0; i < 8; i++) {
                double error = Math.IEEEremainder(towards(tx, tz) - yaw, 360.0D);
                double share = minShare + random.nextDouble() * (maxShare - minShare);
                long counts = Math.round(share * error / step)
                        + (noise == 0 ? 0 : random.nextInt(2 * noise + 1) - noise);
                yaw = (float) (yaw + counts * step);
                tick();
            }
            attackTick(to);
            attackTick(to);
            to = to == B ? A : B;
        }
    }

    @Test
    void smoothedSwitchFailsKillAuraN() {
        switches(new Random(4), step(0.5D), 0.3D, 0.3D, 0, 6);
        assertTrue(checks.failures(CheckType.KILLAURA_N) >= 2, raised.toString());
        assertTrue(checks.violations(CheckType.KILLAURA_N) >= 1, raised.toString());
    }

    @Test
    void slightlyRandomSmoothedSwitchFailsKillAuraN() {
        // A share that varies by 0.02 per tick fits one share within a mouse step only near the end of a 40-degree turn.
        switches(new Random(5), step(0.5D), 0.28D, 0.32D, 0, 6);
        assertTrue(checks.failures(CheckType.KILLAURA_N) >= 1, checks.failures(CheckType.KILLAURA_N) + " of "
                + checks.judged(CheckType.KILLAURA_N) + " " + raised);
    }

    @Test
    void handSwitchPassesKillAuraN() {
        switches(new Random(6), step(0.5D), 0.1D, 0.7D, 4, 6);
        assertEquals(0, checks.failures(CheckType.KILLAURA_N), raised.toString());
        assertEquals(6, checks.judged(CheckType.KILLAURA_N));
    }

    @Test
    void smoothedTurnOntoTheCurrentTargetIsLeftToAimH() {
        // Turning away and smoothly back onto the same target is AimH's case, not a switch.
        Random random = new Random(7);
        double step = step(0.5D);
        calm(random, step);
        for (int s = 0; s < 6; s++) {
            yaw = (float) towards(AX, AZ) + 40.0F;
            attackTick(A);
            for (int i = 0; i < 8; i++) {
                double error = Math.IEEEremainder(towards(AX, AZ) - yaw, 360.0D);
                yaw = (float) (yaw + Math.round(0.3D * error / step) * step);
                tick();
            }
        }
        assertEquals(0, checks.failures(CheckType.KILLAURA_N), raised.toString());
    }
}
