package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Aura;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation.Profile;
import com.rajozost.anticheat.core.check.killaura.ViaKillAuraSimulationTest.Run;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KillAura, Aim and AutoClicker for a client on a modern server of its own release ({@link Profile#server}) against
 * {@link KillAuraSimulation}: 1.20.5 (a tick without movement sends nothing) and 1.21.11 (every tick is seen).
 */
class ModernServerAuraTest {

    private static final int[] PROTOCOLS = {Protocols.V1_20_5, Protocols.V1_21_11};

    private static Run run(Profile p, int protocol, long seed) {
        p.server = protocol;
        p.tickEnd = Protocols.sendsTickEnd(protocol);
        return ViaKillAuraSimulationTest.run(p, protocol, seed);
    }

    @Test
    void legitClientsFailNothing() {
        List<Profile> all = new ArrayList<>(KillAuraChecksTest.legitProfiles());
        all.addAll(ViaAimSimulationTest.mice());
        List<CheckType> judged = new ArrayList<>(Arrays.asList(ViaAimSimulationTest.ZERO));
        for (CheckType t : CheckType.values()) {
            if (t.family().equals("AutoClicker") || t == CheckType.KILLAURA_A || t == CheckType.KILLAURA_B) {
                judged.add(t);
            }
        }
        List<String> problems = new ArrayList<>();
        for (int protocol : PROTOCOLS) {
            for (Profile profile : all) {
                for (long seed = 1; seed <= 3; seed++) {
                    Run r = run(profile, protocol, seed);
                    assertTrue(r.stats.attacks > 0 && r.aura.judged(CheckType.KILLAURA_A) > 0, profile.name);
                    for (CheckType t : judged) {
                        if (r.failed(t) > 0) {
                            problems.add(protocol + " " + profile.name + " seed " + seed + ": " + t + " " + r.failed(t));
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void aurasAreConfirmed() {
        List<String> missed = new ArrayList<>();
        for (int protocol : PROTOCOLS) {
            for (Object[] c : ViaAimSimulationTest.auras(protocol)) {
                Profile p = (Profile) c[0];
                for (long seed = 1; seed <= 2; seed++) {
                    Run r = run(p, protocol, seed);
                    int confirmed = 0;
                    for (CheckType t : (CheckType[]) c[1]) {
                        confirmed += r.confirmed.getOrDefault(t, 0);
                    }
                    if (confirmed == 0) {
                        missed.add(protocol + " " + p.name + " seed " + seed + ": " + r.failed);
                    }
                }
            }
        }
        assertTrue(missed.isEmpty(), String.join("\n", missed));
    }

    @Test
    void anAuraWithoutSwingsOrOnTwoPlayersATickIsConfirmed() {
        for (int protocol : PROTOCOLS) {
            Profile p = new Profile().named("no swing").aura(Aura.NO_SWING);
            p.durationMs = 30_000;
            Run r = run(p, protocol, 1);
            assertEquals(r.stats.attacks, r.ctx.attacksWithoutSwing(), protocol + ": every attack without its swing");
            assertTrue(r.confirmed.getOrDefault(CheckType.KILLAURA_A, 0) > 0, protocol + ": " + r.failed);
            p = new Profile().named("multi").aura(Aura.MULTI);
            p.durationMs = 30_000;
            r = run(p, protocol, 1);
            assertTrue(r.confirmed.getOrDefault(CheckType.KILLAURA_B, 0) > 0, protocol + ": " + r.failed);
            assertEquals(0, r.failed(CheckType.KILLAURA_A), protocol + ": swings after each attack");
        }
    }

    /** 1.21.11: every tick is seen, so a clicker is caught as on 1.8 (the bounded one within 2 minutes on most seeds). */
    @Test
    void clickersAreConfirmed() {
        for (double[] delay : new double[][]{{50, 50}, {70, 130}, {63, 70}}) {
            int caught = 0;
            StringBuilder failed = new StringBuilder();
            for (long seed = 1; seed <= 4; seed++) {
                Profile p = new Profile().named(delay[0] + "-" + delay[1] + " ms");
                p.clickMinMs = delay[0];
                p.clickMaxMs = delay[1];
                Run r = run(p, Protocols.V1_21_11, seed);
                failed.append(' ').append(r.failed);
                for (CheckType t : r.confirmed.keySet()) {
                    if (t.family().equals("AutoClicker")) {
                        caught++;
                        break;
                    }
                }
            }
            assertTrue(caught >= 3, delay[0] + "-" + delay[1] + " ms: " + caught + " of 4 seeds," + failed);
        }
    }
}
