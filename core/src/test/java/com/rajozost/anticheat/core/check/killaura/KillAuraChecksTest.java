package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAuraA, B and D against {@link KillAuraSimulation}: legitimate clients under hostile frame-rate, network and camera
 * profiles must never fail; each aura must fail the check made for it, and only that one. Rates and the time to the
 * first alert are printed per profile.
 */
class KillAuraChecksTest {

    private static final int SEEDS = 10;
    private static final CheckType[] CHECKS = {CheckType.KILLAURA_A, CheckType.KILLAURA_B, CheckType.KILLAURA_D};

    static final class Result {
        final Map<CheckType, Long> failures = new EnumMap<>(CheckType.class);
        final Map<CheckType, Long> judged = new EnumMap<>(CheckType.class);
        final Map<CheckType, Double> firstFail = new EnumMap<>(CheckType.class);
        final Map<CheckType, Double> firstConfirm = new EnumMap<>(CheckType.class);
        long failedRotations;
        double step;
        KillAuraSimulation.Stats stats;

        long failures(CheckType t) {
            return failures.getOrDefault(t, 0L);
        }

        long judged(CheckType t) {
            return judged.getOrDefault(t, 0L);
        }
    }

    static Result simulate(Profile profile, long seed) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] now = {0};
        ctx.addTickListener((p, nanos) -> now[0] = nanos);
        Result r = new Result();
        KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
            double at = now[0] / 1e9;
            r.firstFail.putIfAbsent(v.check, at);
            if (v.confirmed) {
                r.firstConfirm.putIfAbsent(v.check, at);
            }
        });
        ctx.addAttackListener(checks);
        ctx.addTickListener(checks);
        KillAuraSimulation sim = new KillAuraSimulation(profile, seed);
        sim.run(ctx);
        for (CheckType t : CHECKS) {
            r.failures.put(t, checks.failures(t));
            r.judged.put(t, checks.judged(t));
        }
        r.failedRotations = checks.failedRotations();
        r.step = checks.mouseStep();
        r.stats = sim.stats();
        return r;
    }

    static List<Profile> legitProfiles() {
        List<Profile> list = new ArrayList<>();
        list.add(new Profile().named("ideal 40ms 120fps"));
        Profile p;

        p = new Profile().named("250ms, 80ms jitter");
        p.pingMs = 250;
        p.jitterMs = 80;
        list.add(p);

        p = new Profile().named("30fps, stutters");
        p.fps = 30;
        p.stutterPerSecond = 0.3;
        list.add(p);

        p = new Profile().named("20fps, 16cps");
        p.fps = 20;
        p.cps = 16;
        list.add(p);

        p = new Profile().named("400fps");
        p.fps = 400;
        list.add(p);

        p = new Profile().named("cinematic camera");
        p.cinematic = true;
        list.add(p);

        p = new Profile().named("cinematic in fights");
        p.cinematicInFightPerSecond = 0.3;
        list.add(p);

        p = new Profile().named("cinematic in fights, 30fps");
        p.cinematicInFightPerSecond = 0.3;
        p.fps = 30;
        list.add(p);

        p = new Profile().named("OptiFine zoom");
        p.zoomPerSecond = 0.3;
        list.add(p);

        p = new Profile().named("OptiFine zoom, 25fps");
        p.zoomPerSecond = 0.3;
        p.fps = 25;
        list.add(p);

        p = new Profile().named("zoom scaling the mouse");
        p.scaledZoomPerSecond = 0.3;
        list.add(p);

        p = new Profile().named("sensitivity changes");
        p.sensitivityChangesPerMinute = 3;
        list.add(p);

        p = new Profile().named("server teleports");
        p.teleportPerSecond = 0.5;
        list.add(p);

        p = new Profile().named("respawn");
        p.respawnAtMs = 30_000;
        list.add(p);

        p = new Profile().named("yaw 3,000,000");
        p.startYaw = 3.0e6F;
        list.add(p);

        p = new Profile().named("yaw 4,000");
        p.startYaw = 4000F;
        list.add(p);

        p = new Profile().named("sensitivity 0%");
        p.sensitivity = 0.0F;
        list.add(p);

        p = new Profile().named("sensitivity 200%");
        p.sensitivity = 1.0F;
        list.add(p);

        p = new Profile().named("no sprint");
        p.sprint = false;
        list.add(p);

        p = longFights(new Profile().named("fights of 30-60 s"));
        list.add(p);

        p = longFights(new Profile().named("fights of 30-60 s, cinematic"));
        p.cinematicInFightPerSecond = 0.3;
        list.add(p);
        return list;
    }

    /** Five minutes of fights lasting 30 to 60 seconds each, with short breaks. */
    static Profile longFights(Profile p) {
        p.durationMs = 300_000;
        p.fightMinMs = 30_000;
        p.fightMaxMs = 60_000;
        return p;
    }

    @Test
    void legitimateClientsNeverFail() {
        StringBuilder out = new StringBuilder(String.format(
                "KillAura, legit, %d seeds x 2 min: judged (failed) attacks A, attack ticks B, combat rotations D%n",
                SEEDS));
        for (Profile profile : legitProfiles()) {
            long[] judged = new long[CHECKS.length];
            long[] failed = new long[CHECKS.length];
            for (long seed = 1; seed <= SEEDS; seed++) {
                Result r = simulate(profile, seed);
                for (int i = 0; i < CHECKS.length; i++) {
                    judged[i] += r.judged(CHECKS[i]);
                    failed[i] += r.failures(CHECKS[i]);
                    assertEquals(0, r.failures(CHECKS[i]), profile + " seed " + seed + ": " + CHECKS[i].id());
                }
            }
            out.append(String.format("  %-28s", profile));
            for (int i = 0; i < CHECKS.length; i++) {
                out.append(String.format("  %s %6d (%d)", CHECKS[i].id(), judged[i], failed[i]));
            }
            out.append('\n');
        }
        System.out.print(out);
    }

    @Test
    void aurasFailTheirOwnCheckOnly() {
        StringBuilder out = new StringBuilder(String.format(
                "KillAura, auras, %d seeds x 2 min: failed / judged; seconds from the first fight's start to the "
                        + "first alert / first confirmed (worst seed)%n", SEEDS));
        for (Aura aura : Aura.values()) {
            if (aura == Aura.NONE || aura == Aura.SWITCH) {
                continue; // SWITCH is judged by the rotation checks (SwitchAuraTest), not one of A, B, D
            }
            CheckType expected = expectedCheck(aura);
            long failed = 0;
            long judged = 0;
            long failedRotations = 0;
            long gcdFailures = 0;
            double worstAlert = 0;
            double worstConfirm = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                Result r = simulate(new Profile().named(aura.name()).aura(aura), seed);
                for (CheckType t : CHECKS) {
                    // A GCD aura passing KillAuraD is a known limitation, not a requirement.
                    if (t != expected && !(aura == Aura.ROTATE_GCD && t == CheckType.KILLAURA_D)) {
                        assertEquals(0, r.failures(t), aura + " seed " + seed + " must not fail " + t.id());
                    }
                }
                if (expected == null) {
                    gcdFailures += aura == Aura.ROTATE_GCD ? r.failures(CheckType.KILLAURA_D) : 0;
                    continue;
                }
                failed += r.failures(expected);
                judged += r.judged(expected);
                failedRotations += r.failedRotations;
                switch (aura) {
                    case NO_SWING:
                    case SPRINT_RESET:
                        assertEquals(r.judged(expected), r.failures(expected), aura + " seed " + seed
                                + ": every attack fails");
                        break;
                    case POST:
                        // The attacks of a tick whose transaction answer has not arrived yet look in order.
                        assertTrue(r.failures(expected) >= 0.95D * r.judged(expected), aura + " seed " + seed);
                        break;
                    case MULTI:
                        assertEquals(r.judged(expected), r.failures(expected), aura + " seed " + seed
                                + ": every tick with two targets fails");
                        break;
                    default:
                        break;
                }
                Double alert = r.firstFail.get(expected);
                Double confirm = r.firstConfirm.get(expected);
                assertTrue(confirm != null, aura + " seed " + seed + ": " + expected.id() + " never confirmed");
                worstAlert = Math.max(worstAlert, alert - r.stats.firstFightSeconds);
                worstConfirm = Math.max(worstConfirm, confirm - r.stats.firstFightSeconds);
            }
            if (expected == null) {
                out.append(String.format("  %-16s no check expected (see docs/checks/killaura.md)%s%n", aura,
                        aura == Aura.ROTATE_GCD ? String.format(", KillAuraD failed %d runs", gcdFailures) : ""));
                continue;
            }
            out.append(String.format("  %-16s %s %6d / %6d", aura, expected.id(), failed, judged));
            if (expected == CheckType.KILLAURA_D) {
                out.append(String.format(" (%d failed runs holding %d rotations)", failed, failedRotations));
            }
            out.append(String.format("   %.1f / %.1f s%n", worstAlert, worstConfirm));
        }
        System.out.print(out);
    }

    /**
     * The check each aura is built to fail, or null when none can: an aura that rounds its turns to whole mouse steps
     * makes the rotations a mouse makes.
     */
    private static CheckType expectedCheck(Aura aura) {
        switch (aura) {
            case NO_SWING:
            case POST:
            case SPRINT_RESET:
                return CheckType.KILLAURA_A;
            case MULTI:
            case MULTI_ALIGNED:
                return CheckType.KILLAURA_B;
            case ROTATE_VISIBLE:
            case ROTATE_SILENT:
                return CheckType.KILLAURA_D;
            default:
                return null;
        }
    }

    @Test
    void longFightsAreJudgedWhileTheyLast() {
        // KillAuraD judges a run once it spans RotationCheck.MAX_RUN_TICKS, so an aura that never stops fighting
        // still fails about once per that many ticks of fighting.
        for (Aura aura : new Aura[]{Aura.ROTATE_VISIBLE, Aura.ROTATE_SILENT}) {
            long failed = 0;
            for (long seed = 1; seed <= SEEDS; seed++) {
                Result r = simulate(longFights(new Profile().named(aura.name()).aura(aura)), seed);
                long expected = r.stats.fightTicks / RotationCheck.MAX_RUN_TICKS;
                assertTrue(r.failures(CheckType.KILLAURA_D) >= expected * 3 / 4, aura + " seed " + seed + ": "
                        + r.failures(CheckType.KILLAURA_D) + " failed runs in " + r.stats.fightTicks + " fight ticks");
                assertTrue(r.firstConfirm.containsKey(CheckType.KILLAURA_D));
                failed += r.failures(CheckType.KILLAURA_D);
            }
            System.out.printf("KillAuraD, %s in fights of 30-60 s, %d seeds x 5 min: %d failed runs%n", aura, SEEDS,
                    failed);
        }
    }

    @Test
    void mouseStepIsLearnedForEverySensitivity() {
        for (float sensitivity : new float[]{0.0F, 0.25F, 0.5F, 0.75F, 1.0F}) {
            Profile p = new Profile().named("sensitivity " + sensitivity);
            p.sensitivity = sensitivity;
            Result r = simulate(p, 1);
            float f = sensitivity * 0.6F + 0.2F;
            double expected = 0.15D * (f * f * f * 8.0F);
            assertEquals(expected, r.step, 1e-6D, p.name);
        }
    }
}
