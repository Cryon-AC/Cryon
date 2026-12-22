package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import com.rajozost.anticheat.core.check.killaura.ViaKillAuraSimulationTest.Run;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The aim checks (KillAuraD, F, G, M, N, AimA-O) for 1.9+ clients (ViaVersion) against {@link KillAuraSimulation} with
 * each version's mouse ({@link Protocols#mouseTurn}): 1.12.2 (LWJGL 2 counts per frame, float), 1.16.5 (a turn per
 * GLFW cursor event, double), 1.20.1 (per event, float), 1.21.1 (per frame, float) and 1.21.4 with the translator's
 * tick end. Every legitimate profile of {@link KillAuraChecksTest}, the low frame rates of {@link CorrectionTest} and
 * the 1.13+ mice (125-8000 Hz, the system cursor, fractional deltas) fail no more than a 1.8.9 client with the same
 * hand; the rotation auras are confirmed.
 */
class ViaAimSimulationTest {

    private static final int[] PROTOCOLS = {340, 754, 763, 767, 769};
    private static final int SEEDS = 5;

    static final CheckType[] AIM = {CheckType.KILLAURA_D, CheckType.KILLAURA_F, CheckType.KILLAURA_G,
            CheckType.KILLAURA_M, CheckType.KILLAURA_N, CheckType.AIM_A, CheckType.AIM_B, CheckType.AIM_C,
            CheckType.AIM_D, CheckType.AIM_E, CheckType.AIM_F, CheckType.AIM_G, CheckType.AIM_H, CheckType.AIM_I,
            CheckType.AIM_K, CheckType.AIM_L, CheckType.AIM_M, CheckType.AIM_N, CheckType.AIM_P};

    static Run run(Profile p, int protocol, long seed) {
        p.tickEnd = Protocols.sendsTickEnd(protocol);
        return ViaKillAuraSimulationTest.run(p, protocol, seed);
    }

    /** The 1.13+ mice: report rates, the system cursor (one event per frame), Wayland's and macOS' fractional deltas. */
    static List<Profile> mice() {
        List<Profile> list = new ArrayList<>();
        for (double hz : new double[]{125, 8000}) {
            Profile p = new Profile().named(String.format("%.0f Hz mouse", hz));
            p.pollHz = hz;
            list.add(p);
        }
        Profile p = new Profile().named("system cursor");
        p.pollHz = 0;
        list.add(p);
        p = new Profile().named("1/256 counts (Wayland)");
        p.mouseResolution = 1.0D / 256.0D;
        list.add(p);
        p = new Profile().named("any delta (macOS)");
        p.mouseResolution = 0.0D;
        list.add(p);
        p = new Profile().named("system cursor, 30fps, cinematic");
        p.pollHz = 0;
        p.fps = 30;
        p.cinematicInFightPerSecond = 0.3;
        list.add(p);
        p = new Profile().named("125 Hz, 400fps, sensitivity changes");
        p.pollHz = 125;
        p.fps = 400;
        p.sensitivityChangesPerMinute = 3;
        list.add(p);
        return list;
    }

    /**
     * Checks the simulated 1.8.9 hand never fails (their 1.8.9 simulation tests require 0): 0 for every release too.
     * The rest are tuned on real traces, and the simulated hand fails them now and then on 1.8.9 as well (its aim noise
     * and steady speed are no real hand's): a release may fail them in no more runs than 1.8.9 on the same profiles and
     * seeds, give or take {@value #SLACK_RUNS} runs or a third (the runs diverge once a packet differs).
     */
    static final CheckType[] ZERO = {CheckType.KILLAURA_D, CheckType.KILLAURA_M, CheckType.KILLAURA_N,
            CheckType.AIM_K, CheckType.AIM_L, CheckType.AIM_N, CheckType.AIM_P};
    private static final int SLACK_RUNS = 4;

    @Test
    void legitClientsFailNoMoreThanOnOneEight() {
        List<Profile> all = new ArrayList<>(KillAuraChecksTest.legitProfiles());
        all.addAll(CorrectionTest.lowFps());
        all.addAll(mice());
        all.add(AimReflexTest.hand(0, 0.0, 1, 5));
        all.add(AimReflexTest.hand(6, 0.0, 2, 5));
        int[] protocols = new int[PROTOCOLS.length + 1];
        protocols[0] = Protocols.V1_8;
        System.arraycopy(PROTOCOLS, 0, protocols, 1, PROTOCOLS.length);
        long[][] runs = new long[AIM.length][protocols.length];
        List<String> problems = new ArrayList<>();
        for (int p = 0; p < protocols.length; p++) {
            for (Profile profile : all) {
                for (long seed = 1; seed <= SEEDS; seed++) {
                    Run r = run(profile, protocols[p], seed);
                    for (int c = 0; c < AIM.length; c++) {
                        if (r.failed(AIM[c]) == 0) {
                            continue;
                        }
                        runs[c][p]++;
                        if (zero(AIM[c])) {
                            problems.add(protocols[p] + " " + profile.name + " seed " + seed + ": " + AIM[c].id() + " "
                                    + r.failed(AIM[c]));
                        }
                    }
                }
            }
        }
        StringBuilder out = new StringBuilder(String.format("1.9+ aim, legit, %d profiles x %d seeds x 2 min: runs with"
                + " a failure%n  %-10s", all.size(), SEEDS, "check"));
        for (int protocol : protocols) {
            out.append(String.format(" %5d", protocol));
        }
        out.append('\n');
        for (int c = 0; c < AIM.length; c++) {
            out.append(String.format("  %-10s", AIM[c].id()));
            long allowed = runs[c][0] + Math.max(SLACK_RUNS, runs[c][0] / 3);
            for (int p = 0; p < protocols.length; p++) {
                out.append(String.format(" %5d", runs[c][p]));
                if (p > 0 && !zero(AIM[c]) && runs[c][p] > allowed) {
                    problems.add(protocols[p] + ": " + AIM[c].id() + " fails " + runs[c][p] + " runs, 1.8.9 " + runs[c][0]);
                }
            }
            out.append('\n');
        }
        System.out.print(out);
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    private static boolean zero(CheckType t) {
        for (CheckType z : ZERO) {
            if (z == t) {
                return true;
            }
        }
        return false;
    }

    /**
     * A rotation aura on each version: the same check confirms it as on 1.8, in each run or (AimL, whose runs are long
     * against 2 minutes) in one of them.
     */
    @Test
    void rotationAurasAreConfirmed() {
        List<String> missed = new ArrayList<>();
        StringBuilder out = new StringBuilder("1.9+ aim, auras, 2 seeds x 2 min: confirmed violations\n");
        for (int protocol : PROTOCOLS) {
            for (Object[] c : auras(protocol)) {
                Profile p = (Profile) c[0];
                CheckType[] expected = (CheckType[]) c[1];
                boolean each = expected[0] != CheckType.AIM_L;
                int all = 0;
                StringBuilder line = new StringBuilder(String.format("  %3d %-30s", protocol, p.name));
                for (long seed = 1; seed <= 2; seed++) {
                    Run r = run(p, protocol, seed);
                    int confirmed = 0;
                    for (CheckType t : expected) {
                        confirmed += r.confirmed.getOrDefault(t, 0);
                    }
                    line.append(String.format("  %s", r.confirmed));
                    all += confirmed;
                    if (each && confirmed == 0) {
                        missed.add(protocol + " " + p.name + " seed " + seed + ": " + r.failed);
                    }
                }
                if (all == 0) {
                    missed.add(protocol + " " + p.name + ": no run");
                }
                out.append(line).append('\n');
            }
        }
        System.out.print(out);
        assertTrue(missed.isEmpty(), String.join("\n", missed));
    }

    private static List<Object[]> auras(int protocol) {
        List<Object[]> list = new ArrayList<>();
        list.add(new Object[]{new Profile().named("rotate visible").aura(Aura.ROTATE_VISIBLE),
                new CheckType[]{CheckType.KILLAURA_D}});
        list.add(new Object[]{new Profile().named("rotate silent").aura(Aura.ROTATE_SILENT),
                new CheckType[]{CheckType.KILLAURA_D}});
        Profile p = new Profile().named("switch 4 ticks, 40 deg").aura(Aura.SWITCH);
        p.secondYawDeg = 40;
        p.switchTicks = 4;
        list.add(new Object[]{p, new CheckType[]{CheckType.KILLAURA_F, CheckType.KILLAURA_G}});
        p = new Profile().named("switch 2 ticks, visible, steps").aura(Aura.SWITCH);
        p.secondYawDeg = 70;
        p.switchTicks = 2;
        p.switchVisible = true;
        p.switchGcd = true;
        list.add(new Object[]{p, new CheckType[]{CheckType.KILLAURA_F, CheckType.KILLAURA_G}});
        list.add(new Object[]{CorrectionTest.assist(0.4, 0.4, 1.5), new CheckType[]{CheckType.AIM_M}});
        list.add(new Object[]{FrozenPitchCheckTest.yawOnly(0.4, 0.5, true, true), new CheckType[]{CheckType.AIM_P}});
        list.add(new Object[]{AimReflexTest.hand(0, 0.4, 1, 5), new CheckType[]{CheckType.AIM_P}});
        if (!Protocols.sliderSensitivity(protocol)) {
            // The exact sensitivity is unknown: AimL also judges the turns AimK does up to 1.12.2 (a GCD fix).
            list.add(new Object[]{smooth("smoothing in mouse counts", true), new CheckType[]{CheckType.AIM_L}});
            list.add(new Object[]{smooth("smoothing with a GCD fix", false), new CheckType[]{CheckType.AIM_L}});
        }
        return list;
    }

    private static Profile smooth(String name, boolean counts) {
        Profile p = new Profile().named(name).aura(Aura.SMOOTH);
        p.smoothMin = 0.43D;
        p.smoothMax = 1.0D;
        p.smoothNoiseDeg = 1.7D;
        p.smoothMouseCounts = counts;
        return p;
    }
}
