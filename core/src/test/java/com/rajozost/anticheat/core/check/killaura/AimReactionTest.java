package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimJ: the yaw follows the target's own moves without a reaction time. */
class AimReactionTest {

    private static final int A = 7;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private float yaw;
    private final double[] seen = new double[16];
    private int ticks;

    AimReactionTest() {
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        ctx.addFlagListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addPlaceListener(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, A, (int) (0.5D * 32), 64 * 32, (int) (3.5D * 32));
        ctx.serverTransaction(4, 0, (short) -1, false);
        ctx.clientTransaction(5, 0, (short) -1, true);
        ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
    }

    /** Direction from the player (0.5, 0.5) to where the client shows target A. */
    private double shown() {
        TrackedPlayer p = ctx.entities().get(A);
        return Math.toDegrees(Math.atan2(p.branchZ(0) - 0.5D, p.branchX(0) - 0.5D)) - 90.0D;
    }

    /**
     * Target A strafes around the player 3 blocks away, its speed changing at random every tick; the player hits every
     * 4 ticks. Each tick the yaw closes {@code gain} of the angle to where the target was shown {@code delay} ticks
     * before, plus {@code noise} degrees of hand jitter.
     */
    private void fight(Random random, int delay, double gain, double noise, int length) {
        fight(random, delay, gain, noise, 0.0D, 0.0D, length);
    }

    /** As above, the aim point wandering by AR(1) noise of {@code wanderDeg} with correlation {@code rho} per tick. */
    private void fight(Random random, int delay, double gain, double noise, double wanderDeg, double rho, int length) {
        double wander = 0.0D;
        double angle = Math.PI / 2.0D;
        double speed = 0.0D;
        for (int i = 0; i < length; i++) {
            speed = random.nextGaussian() * 0.04D;
            angle += speed;
            int fx = (int) Math.floor((0.5D + 3.0D * Math.cos(angle)) * 32.0D);
            int fz = (int) Math.floor((0.5D + 3.0D * Math.sin(angle)) * 32.0D);
            ctx.serverEntityTeleport(t++, A, fx, 64 * 32, fz, true);
            short id = (short) -(2 + ticks % 30000);
            ctx.serverTransaction(t++, 0, id, false);
            ctx.clientTransaction(t++, 0, id, true);
            seen[ticks % seen.length] = shown();
            wander = rho * wander + Math.sqrt(1.0D - rho * rho) * random.nextGaussian() * wanderDeg;
            double goal = seen[(ticks - delay + seen.length * 4) % seen.length] + wander;
            ticks++;
            yaw = (float) (yaw + gain * Math.IEEEremainder(goal - yaw, 360.0D)
                    + (random.nextDouble() * 2.0D - 1.0D) * noise);
            if (i % 4 == 3) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, A);
            }
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
        }
    }

    @Test
    void aimAssistReactingAtOnceFails() {
        // Turns on the position the client showed in the last frame: the turn follows the target's move at lag 1.
        fight(new Random(1), 0, 0.8D, 0.3D, 2000);
        assertTrue(checks.failures(CheckType.AIM_J) >= 2, raised.toString());
        assertTrue(raised.stream().anyMatch(v -> v.check == CheckType.AIM_J && v.confirmed), raised.toString());
    }

    @Test
    void aimAssistWithAddedDelayIsNotCaught() {
        // Known gap: an assist that waits one more tick before it turns peaks at lag 2, inside the human band.
        fight(new Random(2), 1, 0.8D, 0.3D, 2000);
        assertEquals(0, checks.failures(CheckType.AIM_J), raised.toString());
    }

    @Test
    void handWithReactionTimePasses() {
        for (int delay = 3; delay <= 5; delay++) {
            fight(new Random(delay), delay, 0.3D, 1.0D, 2000);
        }
        // Windows whose turns barely follow the target at lags 0-1 are not judged; the rest must pass.
        assertEquals(0, checks.failures(CheckType.AIM_J), raised.toString());
    }

    @Test
    void slowAssistReactingAtOnceIsNotCaught() {
        // Known gap (2026-12-20, #43): an assist that turns at once but closes only 20-50 % of the angle per tick
        // spreads its correlation over lags 0-5 like an exponential filter, so the lead stays under the limit. With an
        // aim point that wanders smoothly (correlation 0.9 per tick) it passes AimM too. A regression of the turn on
        // lags 0-6 of the target's motion reads its instant gain exactly (0.2-0.5), but legit traces reach 0.66.
        for (double gain : new double[]{0.2, 0.3, 0.5}) {
            AimReactionTest x = new AimReactionTest();
            x.fight(new Random(7), 0, gain, 0.3D, 3.0D, 0.9D, 2000);
            assertTrue(x.checks.judged(CheckType.AIM_J) > 0, "gain " + gain);
            assertEquals(0, x.checks.failures(CheckType.AIM_J), "gain " + gain);
        }
    }

    @Test
    void noFightIsNotJudged() {
        for (int i = 0; i < 2000; i++) {
            yaw += 1.0F;
            ctx.clientFlying(t++, true, 0.5D, 64, 0.5D, true, yaw, 0.0F, true);
        }
        assertEquals(0, checks.judged(CheckType.AIM_J));
    }
}
