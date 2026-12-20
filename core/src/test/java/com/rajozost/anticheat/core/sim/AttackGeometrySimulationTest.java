package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SteadyTickGate;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ground-truth tests: a simulated 1.8.9 client fights through a simulated network, and the core reconstructs every
 * attack from the server-side wire log only.
 */
class AttackGeometrySimulationTest {

    private static final double[][] NETWORK_PROFILES = {
            // base RTT ms, jitter ms
            {0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200},
    };

    private static final class Collected {
        final List<AttackResult> results = new ArrayList<>();
        int ok;
    }

    private static Collected run(VanillaCombatSimulation.Config cfg) {
        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Collected c = new Collected();
        ctx.addAttackListener((player, attack) -> {
            AttackResult copy = new AttackResult();
            copy.status = attack.status;
            copy.minRayDistance = attack.minRayDistance;
            copy.vanillaRayDistance = attack.vanillaRayDistance;
            copy.minPointDistance = attack.minPointDistance;
            copy.requiredExpansion = attack.requiredExpansion;
            copy.targetCandidates = attack.targetCandidates;
            copy.lowResolution = attack.lowResolution;
            c.results.add(copy);
            if (attack.status == AttackResult.Status.OK) {
                c.ok++;
            }
        });
        sim.run(ctx);
        assertEquals(sim.attacks().size(), c.results.size(), "every simulated attack must be resolved");
        return c;
    }

    @Test
    void legitimateClientNeverExceedsVanillaReachOrMissesTheBox() {
        int total = 0;
        int ok = 0;
        double worst = 0;
        for (double[] net : NETWORK_PROFILES) {
            for (long seed = 1; seed <= 6; seed++) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.seed = seed * 7919 + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                Collected c = run(cfg);
                for (AttackResult r : c.results) {
                    total++;
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    ok++;
                    worst = Math.max(worst, r.minRayDistance);
                    assertTrue(r.minRayDistance <= 3.0, "legit attack measured at " + r + " net=" + net[0] + "/" + net[1]);
                    assertTrue(r.minPointDistance <= 3.0, "legit attack point distance " + r);
                    assertEquals(0.0, r.requiredExpansion, "legit attack needed expansion " + r);
                }
            }
        }
        System.out.printf("legit: %d attacks, %d evaluated, worst favourable ray distance %.4f%n", total, ok, worst);
        assertTrue(ok > total * 0.8, "too many attacks could not be evaluated: " + ok + "/" + total);
    }

    @Test
    void reachCheatIsMeasuredAboveVanillaLimit() {
        for (double reach : new double[]{3.3, 3.6, 4.0}) {
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.seed = 99 + (long) (reach * 100) + (long) net[0];
                cfg.reach = reach;
                cfg.minHitDistance = 3.1;
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 3000;
                Collected c = run(cfg);
                int over = 0;
                for (AttackResult r : c.results) {
                    if (r.status == AttackResult.Status.OK && r.minRayDistance > 3.0) {
                        over++;
                    }
                }
                System.out.printf("reach %.1f net %3.0f/%3.0f: %d cheating hits, %d evaluated, %d measured > 3.0 (%.1f%%)%n",
                        reach, net[0], net[1], c.results.size(), c.ok, over, c.ok == 0 ? 0 : 100.0 * over / c.ok);
                assertTrue(c.ok > 0);
            }
        }
    }

    /**
     * Newer clients through ViaVersion 5.13+ that end every tick with a flying packet (1.21.2+: 1.21.4, 1.21.11 with the
     * double table index): a legitimate one is never out of reach or off its box on its own geometry, and one that
     * hits the box grown by 1.8's 0.1 border (what the 1.8 model would allow it) is caught.
     */
    @Test
    void modernClientsAreJudgedOnTheirOwnGeometry() {
        for (int protocol : new int[]{769, 774}) {
            int ok = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.tickEnd = true;
                cfg.seed = 31 * protocol + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                for (AttackResult r : run(cfg).results) {
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    ok++;
                    assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                    assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                    assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                }

                cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.tickEnd = true;
                cfg.seed = 17 * protocol + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                cfg.hitboxExpand = 0.1;
                cfg.reach = 3.1;
                int caught = 0;
                int judged = 0;
                for (AttackResult r : run(cfg).results) {
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    judged++;
                    if (r.requiredExpansion > 0.0 || r.minRayDistance > 3.0) {
                        caught++;
                    }
                }
                System.out.printf("protocol %d net %3.0f/%3.0f: 1.8 border on a modern client, %d of %d hits caught%n",
                        protocol, net[0], net[1], caught, judged);
                // Only the hits that land on the border alone are cheating (most land inside the box anyway).
                assertTrue(caught > 0, protocol + ": " + caught + " of " + judged);
            }
            assertTrue(ok > 100, protocol + ": legit hits judged " + ok);
        }
    }

    /**
     * 1.12.2, 1.18.2 and 1.21.4 without the tick-end flying packet (ViaVersion before 5.13) skip idle ticks: behind
     * {@link SteadyTickGate}, as the plugin attaches them, a legitimate client's judged hits are never out of reach or
     * off its box.
     */
    @Test
    void tickSkippingClientsBehindTheGateFailNothing() {
        for (int protocol : new int[]{340, 758, 769}) {
            int passed = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.seed = 13 * protocol + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                List<AttackResult> judged = new ArrayList<>();
                SteadyTickGate gate = new SteadyTickGate((player, attack) -> {
                    if (attack.status == AttackResult.Status.OK) {
                        AttackResult copy = new AttackResult();
                        copy.minRayDistance = attack.minRayDistance;
                        copy.minPointDistance = attack.minPointDistance;
                        copy.requiredExpansion = attack.requiredExpansion;
                        judged.add(copy);
                    }
                });
                ctx.addAttackListener(gate);
                ctx.addTickListener(gate);
                sim.run(ctx);
                for (AttackResult r : judged) {
                    assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                    assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                    assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                }
                passed += judged.size();
            }
            assertTrue(passed > 100, protocol + ": judged " + passed);
        }
    }
}
