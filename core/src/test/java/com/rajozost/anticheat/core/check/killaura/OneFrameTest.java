package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AimL: fight turns made in one frame per tick. The mouse turns frame by frame (each frame a whole number of counts,
 * the float rounded after every frame); the aura adds its whole counts once per tick, as one frame would.
 */
class OneFrameTest {

    private static final int TARGET = 7;

    private static final class Sim {

        private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
        private final Random random;
        private long t = 10;
        private float yaw = 37.25F;
        private float pitch = 4.0F;
        /** Every this many ticks, a swing and C02 on an id the server never spawned (0: never). */
        private int bogusEvery;
        private long ticks;

        private Sim(long seed) {
            random = new Random(seed);
            ctx.addAttackListener(checks);
            ctx.addTickListener(checks);
            ctx.serverJoinGame(0, 1);
            ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
            ctx.serverTransaction(2, 0, (short) -1, false);
            ctx.clientTransaction(3, 0, (short) -1, true);
            send(false);
            send(false);
        }

        private void send(boolean attack) {
            if (bogusEvery > 0 && ++ticks % bogusEvery == 0) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, 4242);
            }
            if (attack) {
                ctx.clientSwing(t++);
                ctx.clientAttack(t++, TARGET);
            }
            ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, yaw, pitch, true);
        }

        private int[] turn(int maxYaw, int maxPitch) {
            int dx = random.nextInt(2 * maxYaw + 1) - maxYaw;
            int dy = random.nextInt(2 * maxPitch + 1) - maxPitch;
            if (pitch > 50.0F) {
                dy = Math.abs(dy);
            } else if (pitch < -50.0F) {
                dy = -Math.abs(dy);
            }
            return new int[]{dx, dy};
        }

        /** A mouse at {@code fps}: the tick's counts land in random frames; {@code frames} 1 = one frame per tick. */
        private void mouseTick(float sensitivity, int fps, boolean attack) {
            float f1 = MouseFloat.f1(sensitivity);
            int frames = Math.max(1, fps / 20 + random.nextInt(3) - 1);
            int[] c = turn(40, 25);
            int[] dx = new int[frames];
            int[] dy = new int[frames];
            for (int i = 0; i < Math.abs(c[0]); i++) {
                dx[random.nextInt(frames)] += Integer.signum(c[0]);
            }
            for (int i = 0; i < Math.abs(c[1]); i++) {
                dy[random.nextInt(frames)] += Integer.signum(c[1]);
            }
            for (int i = 0; i < frames; i++) {
                if (dx[i] != 0 || dy[i] != 0) {
                    yaw = MouseFloat.yawFrame(yaw, dx[i], f1);
                    pitch = MouseFloat.pitchFrame(pitch, dy[i], f1);
                }
            }
            send(attack);
        }

        /** The aura: the tick's whole counts in one frame ({@code Entity.setAngles} once per tick). */
        private void auraTick(float sensitivity, boolean attack) {
            float f1 = MouseFloat.f1(sensitivity);
            int[] c = turn(40, 25);
            yaw = MouseFloat.yawFrame(yaw, c[0], f1);
            pitch = MouseFloat.pitchFrame(pitch, c[1], f1);
            send(attack);
        }

        private void calm(float sensitivity, int fps, int ticks) {
            for (int i = 0; i < ticks; i++) {
                mouseTick(sensitivity, fps, false);
            }
        }

        private void mouseFight(float sensitivity, int fps, int ticks) {
            for (int i = 0; i < ticks; i++) {
                mouseTick(sensitivity, fps, i % 4 == 0);
            }
        }

        private void auraFight(float sensitivity, int ticks) {
            for (int i = 0; i < ticks; i++) {
                auraTick(sensitivity, i % 4 == 0);
            }
        }
    }

    @Test
    void mouseAtAnyFrameRateNeverFails() {
        long judged = 0;
        for (int fps : new int[]{20, 30, 45, 60, 144, 300, 1000}) {
            for (int k : new int[]{0, 17, 71, 120, 142}) {
                Sim test = new Sim(31L * fps + k);
                float sensitivity = (float) k / 142.0F;
                for (int round = 0; round < 8; round++) {
                    test.calm(sensitivity, fps, 300);
                    test.mouseFight(sensitivity, fps, 600);
                }
                assertEquals(0, test.checks.failures(CheckType.AIM_L), fps + " fps, slider " + k + ": "
                        + test.raised);
                judged += test.checks.judged(CheckType.AIM_L);
            }
        }
        assertTrue(judged > 10_000, "judged: " + judged);
    }

    @Test
    void wholeCountsOncePerTickFail() {
        for (int k : new int[]{0, 30, 71, 120, 142}) {
            float sensitivity = (float) k / 142.0F;
            Sim test = new Sim(97L + k);
            test.calm(sensitivity, 144, 600);
            for (int round = 0; round < 3; round++) {
                test.auraFight(sensitivity, 200);
                test.calm(sensitivity, 144, 100);
            }
            assertTrue(test.checks.violations(CheckType.AIM_L) >= 1, "slider " + k + ": "
                    + test.checks.failures(CheckType.AIM_L) + " failures, " + test.checks.floatProfile());
        }
    }

    /**
     * Review 2026-12-20: a C02 on an id the server never spawned, every 15 ticks from join, made every turn a fight
     * turn, so the sensitivity was never learnt and AimL (also KillAuraD, AimG, AimK) never judged.
     */
    @Test
    void attacksOnUnknownIdsDoNotHideTheSensitivity() {
        for (int k : new int[]{0, 71, 142}) {
            float sensitivity = (float) k / 142.0F;
            Sim test = new Sim(197L + k);
            test.bogusEvery = 15;
            test.calm(sensitivity, 144, 600);
            for (int round = 0; round < 3; round++) {
                test.auraFight(sensitivity, 200);
                test.calm(sensitivity, 144, 100);
            }
            assertTrue(test.checks.violations(CheckType.AIM_L) >= 1, "slider " + k + ": "
                    + test.checks.failures(CheckType.AIM_L) + " failures, " + test.checks.floatProfile());
        }
    }

    @Test
    void clientAtTwentyFpsOrLessIsNotJudged() {
        Sim test = new Sim(5L);
        float sensitivity = 71 / 142.0F;
        for (int round = 0; round < 6; round++) {
            for (int i = 0; i < 300; i++) {
                test.auraTick(sensitivity, false);
            }
            test.auraFight(sensitivity, 600);
        }
        assertEquals(0, test.checks.judged(CheckType.AIM_L), test.checks.floatProfile());
    }

    @Test
    void legitSimulationsNeverFail() {
        for (Profile profile : KillAuraChecksTest.legitProfiles()) {
            for (long seed = 1; seed <= 5; seed++) {
                KillAuraChecksTest.Result r = KillAuraChecksTest.simulate(profile, seed);
                assertTrue(!r.firstFail.containsKey(CheckType.AIM_L), profile + " seed " + seed);
            }
        }
    }

    @Test
    void smoothingThroughMouseCountsIsConfirmed() {
        double[][] settings = {{0.43, 1.0, 1.7}, {0.2, 0.3, 0.0}, {0.05, 0.1, 0.5}, {0.6, 0.9, 3.0}};
        for (double[] s : settings) {
            for (long seed = 1; seed <= 5; seed++) {
                Profile p = new Profile().named("smooth " + s[0] + "-" + s[1] + ", noise " + s[2]);
                p.aura = KillAuraSimulation.Aura.SMOOTH;
                p.smoothMin = s[0];
                p.smoothMax = s[1];
                p.smoothNoiseDeg = s[2];
                p.smoothMouseCounts = true;
                KillAuraChecksTest.Result r = KillAuraChecksTest.simulate(p, seed);
                assertTrue(r.firstConfirm.containsKey(CheckType.AIM_L), p + " seed " + seed + ": first failure "
                        + r.firstFail.get(CheckType.AIM_L));
            }
        }
    }
}
