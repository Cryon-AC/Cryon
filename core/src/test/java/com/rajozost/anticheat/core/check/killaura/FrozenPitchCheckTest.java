package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AimP's frozen pitch: the yaw follows the attacked player while the pitch is the exact same float tick after tick (a yaw-only aim
 * assist). Synthetic fights against a player standing 2 blocks east while the attacker strafes north (the bearing moves
 * about 2.9 degrees per tick), after calm mouse turns at 100 % sensitivity (step 0.15 degrees) so the step is learnt;
 * then {@link KillAuraSimulation}: every legit hand profile never fails, a yaw-only assist with the hand off the mouse
 * is confirmed.
 */
class FrozenPitchCheckTest {

    private static final int TARGET = 7;
    private static final int SEEDS = 10;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<Violation> raised = new ArrayList<>();
    private final KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, raised::add);
    private long t = 10;
    private double x = 0.5D;
    private double z = 0.5D;
    /** Where the attacker stands on its circle of radius 2 around the target (radians, 0 = west of it). */
    private double angle;
    private float yaw = -90.0F;
    private float pitch = 5.0F;
    /** {@code f * f * f * 8} at 100 % sensitivity: one count turns 0.15 degrees. */
    private static final float F1 = 0.5F * 0.5F * 0.5F * 8.0F;

    FrozenPitchCheckTest() {
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        ctx.serverTransaction(2, 0, (short) -1, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        tick();
        tick();
    }

    /** 60 calm ticks of whole mouse counts on both axes (no attack): the step is learnt from the pitch changes. */
    private void calmMouse() {
        java.util.Random r = new java.util.Random(3);
        for (int i = 0; i < 60; i++) {
            int dx = r.nextInt(13) - 6;
            int dy = r.nextInt(13) - 6;
            yaw = (float) ((double) yaw + (double) ((float) dx * F1) * 0.15D);
            pitch = (float) ((double) pitch - (double) ((float) (dy == 0 ? 1 : dy) * F1) * 0.15D);
            tick();
        }
        assertEquals(0.15D, checks.mouseStep(), 1e-6D);
    }

    /** Turns the yaw by whole counts. */
    private void counts(int n) {
        yaw = (float) ((double) yaw + (double) ((float) n * F1) * 0.15D);
    }

    private void tick() {
        ctx.clientFlying(t++, true, x, 64.0D, z, true, yaw, pitch, true);
    }

    private void attack() {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, TARGET);
    }

    /** The yaw that looks at the target's centre from the current position, plus {@code offset} degrees. */
    private float bearing(double offset) {
        return (float) (Math.toDegrees(Math.atan2(0.5D - z, 2.5D - x)) - 90.0D + offset);
    }

    /**
     * Circles the target at 2 blocks (0.1 blocks per tick, the bearing turns 2.9 degrees per tick) for {@code ticks}
     * ticks with an attack every 4th; {@code look} turns the view each tick.
     */
    private void strafe(int ticks, Runnable look) {
        for (int i = 0; i < ticks; i++) {
            if (i % 4 == 0) {
                attack();
            }
            angle += 0.05D;
            x = 2.5D - 2.0D * Math.cos(angle);
            z = 0.5D - 2.0D * Math.sin(angle);
            look.run();
            tick();
        }
    }

    private long failures() {
        return checks.failures(CheckType.AIM_P);
    }

    private boolean confirmed() {
        return raised.stream().anyMatch(v -> v.check == CheckType.AIM_P && v.confirmed);
    }

    @Test
    void yawThatTracksWithAFrozenPitchFailsAndIsConfirmed() {
        calmMouse();
        // Every turn is about 2.9 degrees: the step may be up to twice the learnt one, 24 tracking ticks per failure.
        strafe(24, () -> yaw = bearing(1.0D));
        assertEquals(0, failures(), "23 tracking ticks after the first");
        strafe(1, () -> yaw = bearing(1.0D));
        assertEquals(1, failures());
        assertTrue(!confirmed());
        strafe(24, () -> yaw = bearing(1.0D));
        assertEquals(2, failures());
        assertTrue(confirmed(), "48 tracking ticks in one run");
        assertEquals(48, checks.longestFrozenPitchRun());
    }

    @Test
    void aOneCountTurnInTheRunBringsTheLimitDownToTheLearntStep() {
        calmMouse();
        strafe(1, () -> yaw = bearing(1.0D));
        counts(1);
        tick();
        strafe(12, () -> yaw = bearing(1.0D));
        assertEquals(1, failures(), "12 tracking ticks at a step of 0.15 degrees");
    }

    @Test
    void withoutALearntStepTheLargestStepHolds() {
        strafe(90, () -> yaw = bearing(1.0D));
        assertEquals(0, failures(), "limit 97 ticks");
        assertEquals(89, checks.longestFrozenPitchRun());
        strafe(10, () -> yaw = bearing(1.0D));
        assertEquals(1, failures());
    }

    @Test
    void aFightWithoutCalmTurnsLearnsTheStepFromItsOwnPitchChanges() {
        // Fights only (no calm pitch change): the hand's pitch changes between the frozen runs teach the step.
        java.util.Random r = new java.util.Random(5);
        for (int i = 0; i < 48; i++) {
            int dy = r.nextInt(13) - 6;
            strafe(1, () -> {
                yaw = bearing(1.0D);
                pitch = (float) ((double) pitch - (double) ((float) (dy == 0 ? 1 : dy) * F1) * 0.15D);
            });
        }
        assertEquals(0.0D, checks.mouseStep(), "no calm step");
        assertEquals(0.15D, checks.frozenPitch().fallbackStep(), 1e-6D);
        strafe(25, () -> yaw = bearing(1.0D));
        assertEquals(1, failures(), "24 tracking ticks with the fight's own step");
    }

    @Test
    void onePitchStepEvery11TicksNeverFails() {
        // 10 frozen ticks between the steps, with a learnt step of 0.15 degrees (limit 12).
        calmMouse();
        int[] n = {0};
        strafe(200, () -> {
            yaw = bearing(1.0D);
            if (++n[0] % 11 == 0) {
                pitch = (float) ((double) pitch - (double) F1 * 0.15D);
            }
        });
        assertEquals(0, failures());
        assertEquals(10, checks.longestFrozenPitchRun());
    }

    @Test
    void pitchClampedStraightDownOrUpNeverFails() {
        calmMouse();
        pitch = 90.0F;
        strafe(60, () -> yaw = bearing(1.0D));
        pitch = -90.0F;
        strafe(60, () -> yaw = bearing(1.0D));
        assertEquals(0, failures());
        assertEquals(0, checks.longestFrozenPitchRun());
    }

    @Test
    void yawOffTheTargetsBoxNeverTracks() {
        // The box is atan(0.4 / 2) = 11.3 degrees wide each side at 2 blocks: 15 degrees off follows but misses.
        calmMouse();
        strafe(60, () -> yaw = bearing(15.0D));
        assertEquals(0, failures());
        assertEquals(0, checks.longestFrozenPitchRun());
    }

    /** On the box for three ticks, 40 degrees beside it for two, again and again, as in a fight at point blank. */
    private void swinging(int ticks) {
        int[] n = {0};
        strafe(ticks, () -> yaw = bearing(n[0]++ % 5 >= 3 ? 40.0D : 1.0D));
    }

    @Test
    void aFullCircleOfYawWithoutAPitchStepFails() {
        calmMouse();
        swinging(20);
        assertTrue(checks.longestFrozenYaw() < 360.0D, "turned " + checks.longestFrozenYaw());
        assertEquals(0, failures(), "less than a circle");
        swinging(10);
        assertEquals(1, failures(), "turned " + checks.longestFrozenYaw());
        swinging(50);
        assertEquals((int) (checks.longestFrozenYaw() / 360.0D), failures(), "once per circle");
        assertTrue(raised.get(0).detail.contains("with the pitch frozen"), raised.get(0).detail);
    }

    @Test
    void aPitchStepEndsTheCircle() {
        calmMouse();
        for (int i = 0; i < 20; i++) {
            swinging(20);
            pitch = (float) ((double) pitch - (double) F1 * 0.15D);
        }
        assertEquals(0, failures(), "turned " + checks.longestFrozenYaw());
    }

    @Test
    void outsideAFightNothingIsJudged() {
        calmMouse();
        for (int i = 0; i < 60; i++) {
            angle += 0.05D;
            x = 2.5D - 2.0D * Math.cos(angle);
            z = 0.5D - 2.0D * Math.sin(angle);
            yaw = bearing(1.0D);
            tick();
        }
        assertEquals(0, failures());
        assertEquals(0, checks.longestFrozenPitchRun());
    }

    @Test
    void aStillYawWhileTheTargetMovesDoesNotTrack() {
        calmMouse();
        strafe(60, () -> { });
        assertEquals(0, failures());
    }

    // ---- KillAuraSimulation -------------------------------------------------------------------------------------

    static final class Run {
        final KillAuraChecks checks;
        double firstConfirm = -1;

        Run(Profile p, long seed) {
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
            long[] now = {0};
            ctx.addTickListener((pp, nanos) -> now[0] = nanos);
            checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                if (v.check == CheckType.AIM_P && v.confirmed && firstConfirm < 0) {
                    firstConfirm = now[0] / 1e9;
                }
            });
            ctx.addListeners(checks);
            new KillAuraSimulation(p, seed).run(ctx);
        }
    }

    static Profile yawOnly(double share, double noise, boolean counts, boolean frames) {
        Profile p = new Profile().named(String.format("yaw only %.2f, noise %.1f%s", share, noise,
                frames ? ", frames" : counts ? ", one frame" : ", GCD fix"));
        p.aura = Aura.SMOOTH;
        p.smoothMin = share;
        p.smoothMax = share;
        p.smoothNoiseDeg = noise;
        p.smoothMouseCounts = counts;
        p.smoothFrames = frames;
        p.smoothYawOnly = true;
        return p;
    }

    @Test
    void legitimateClientsNeverFail() {
        List<Profile> all = new ArrayList<>(KillAuraChecksTest.legitProfiles());
        all.addAll(CorrectionTest.lowFps());
        for (float sensitivity : new float[]{0.0F, 0.1F, 0.7F, 0.8F, 0.9F, 1.0F}) {
            Profile p = new Profile().named("sensitivity " + sensitivity);
            p.sensitivity = sensitivity;
            all.add(p);
        }
        // 200 %: the coarsest step, where a hand's vertical wobble most often stays under one count.
        for (int i = 0; i < 7; i++) {
            Profile p = new Profile();
            p.sensitivity = 1.0F;
            switch (i) {
                case 0:
                    p.named("200 %, cinematic in fights").cinematicInFightPerSecond = 0.3;
                    break;
                case 1:
                    p.named("200 %, OptiFine zoom").zoomPerSecond = 0.3;
                    break;
                case 2:
                    p.named("200 %, zoom scaling the mouse").scaledZoomPerSecond = 0.3;
                    break;
                case 3:
                    p.named("200 %, 400 fps").fps = 400;
                    break;
                case 4:
                    p.named("200 %, 20 fps").fps = 20;
                    break;
                case 5:
                    p.named("200 %, 250 ms, 80 ms jitter").pingMs = 250;
                    p.jitterMs = 80;
                    break;
                default:
                    p.named("200 %, fights of 30-60 s").fightMinMs = 30_000;
                    p.fightMaxMs = 60_000;
                    p.durationMs = 300_000;
                    break;
            }
            all.add(p);
        }
        StringBuilder out = new StringBuilder(String.format(
                "AimP, frozen pitch, legit, %d seeds: judged runs, most tracking ticks in one frozen-pitch run%n", SEEDS));
        for (Profile p : all) {
            int longest = 0;
            long judged = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                Run r = new Run(p, seed);
                assertEquals(0, r.checks.failures(CheckType.AIM_P), p + " seed " + seed + ": longest "
                        + r.checks.longestFrozenPitchRun());
                longest = Math.max(longest, r.checks.longestFrozenPitchRun());
                judged += r.checks.frozenPitch().judged();
            }
            out.append(String.format("  %-34s %4d  %d%n", p, judged, longest));
        }
        System.out.print(out);
    }

    @Test
    void yawOnlyAssistIsConfirmed() {
        StringBuilder out = new StringBuilder("AimP, yaw-only assist, 5 seeds x 2 min: confirmed, seconds to the first"
                + " confirmation (worst), most tracking ticks in one run\n");
        for (double share : new double[]{0.2, 0.3, 0.5, 0.8, 1.0}) {
            for (double noise : new double[]{0.0, 1.0, 2.0}) {
                for (int mode = 0; mode < 3; mode++) {
                    Profile p = yawOnly(share, noise, mode > 0, mode == 2);
                    int confirmed = 0;
                    double worst = 0;
                    int longest = 0;
                    for (long seed = 1; seed <= 5; seed++) {
                        Run r = new Run(p, seed);
                        if (r.firstConfirm >= 0) {
                            confirmed++;
                            worst = Math.max(worst, r.firstConfirm);
                        }
                        longest = Math.max(longest, r.checks.longestFrozenPitchRun());
                    }
                    out.append(String.format("  %-38s %d/5  %4.0f s  %d%n", p, confirmed, worst, longest));
                    assertEquals(5, confirmed, p + ": confirmed in " + confirmed + " of 5");
                }
            }
        }
        System.out.print(out);
    }

    /**
     * The strongest yaw-only assist of each smoothing shape that every other check passes (the red team's
     * {@code aim-yaw-only-*} rows, #381): only the frozen pitch catches them, so AimP confirms each one
     * on every seed. Settings: strength, noise (degrees), noise correlation, then momentum or whole-count noise.
     */
    @Test
    void yawOnlyShapesNoOtherCheckCatchesAreConfirmed() {
        Object[][] shapes = {
                {KillAuraSimulation.SmoothShape.LINEAR, 30.0, 2.669, 0.847, 0.0, 0},
                {KillAuraSimulation.SmoothShape.EASED, 0.392, 0.0, 0.614, 0.0, 0},
                {KillAuraSimulation.SmoothShape.MOMENTUM, 1.0, 2.391, 0.877, 0.752, 0},
                {KillAuraSimulation.SmoothShape.SHARE, 0.973, 2.553, 0.877, 0.0, 2},
        };
        StringBuilder out = new StringBuilder("AimP, yaw-only shapes no other check catches, 5 seeds x 2 min: confirmed,"
                + " seconds to the first confirmation (worst)\n");
        for (Object[] s : shapes) {
            Profile p = new Profile().named("yaw only, " + s[0]);
            p.aura = Aura.SMOOTH;
            p.smoothShape = (KillAuraSimulation.SmoothShape) s[0];
            p.smoothMin = (Double) s[1];
            p.smoothMax = (Double) s[1];
            p.smoothNoiseDeg = (Double) s[2];
            p.smoothNoiseCorr = (Double) s[3];
            p.smoothMomentum = (Double) s[4];
            p.smoothNoiseCounts = (Integer) s[5];
            p.smoothMouseCounts = true;
            p.smoothFrames = true;
            p.smoothYawOnly = true;
            int confirmed = 0;
            double worst = 0;
            for (long seed = 1; seed <= 5; seed++) {
                Run r = new Run(p, seed);
                if (r.firstConfirm >= 0) {
                    confirmed++;
                    worst = Math.max(worst, r.firstConfirm);
                }
            }
            out.append(String.format("  %-28s %d/5  %4.0f s%n", p, confirmed, worst));
            assertEquals(5, confirmed, p + ": confirmed in " + confirmed + " of 5");
        }
        System.out.print(out);
    }
}
