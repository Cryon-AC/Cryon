package com.rajozost.anticheat.replay.grim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reach/Hitbox for 1.9+ clients that skip idle ticks against Grim's 1.9+ rules ({@link GrimReference#modelModern}),
 * on the same simulated packet streams ({@link VanillaCombatSimulation}): legit clients running, stopping and standing
 * still over six networks, and the red team's reach cheat that leaves out flying packets on purpose. Ours counts an
 * attack caught when its ray is beyond 3.0 (ReachA), Grim when {@code Reach} or {@code Hitboxes} flags it.
 */
class GrimViaComparisonTest {

    private static final double[][] NETWORKS = {{0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200}};

    /** {judged by ours, failed by ours (any of ray, point, expansion), attacks made, Grim flags}. */
    private static long[] run(VanillaCombatSimulation.Config cfg) {
        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        long[] ours = new long[3];
        ctx.addAttackListener((player, a) -> {
            if (a.status != AttackResult.Status.OK) {
                return;
            }
            ours[0]++;
            if (a.minRayDistance > a.reachLimit) {
                ours[1]++;
            } else if (a.minPointDistance > a.reachLimit || a.requiredExpansion > 0.0D) {
                ours[2]++;
            }
        });
        GrimReference grim = new GrimReference();
        grim.modelModern = true;
        sim.run(new ConnectionEventsTee(ctx, grim));
        long flags = 0;
        for (GrimReference.Flag f : grim.flags) {
            if (f.check.equals("Reach") || f.check.equals("Hitboxes")) {
                flags++;
            }
        }
        return new long[]{ours[0], ours[1], ours[2], sim.attacks().size(), flags};
    }

    @Test
    void legitClientsFailNothingHere() {
        for (int protocol : new int[]{340, 758, 769}) {
            long judged = 0;
            long ray = 0;
            long other = 0;
            long attacks = 0;
            long grim = 0;
            for (double accel : new double[]{0.13, 0.098}) {
                for (double[] net : NETWORKS) {
                    for (long seed = 1; seed <= 2; seed++) {
                        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                        cfg.protocol = protocol;
                        cfg.seed = 17 * protocol + (long) net[0] + 1000 * seed + (long) (accel * 1000);
                        cfg.baseLatencyMs = net[0];
                        cfg.jitterMs = net[1];
                        cfg.ticks = 1500;
                        cfg.moveAccel = accel;
                        cfg.idleChance = 0.05;
                        cfg.idleTicksMax = 12;
                        cfg.stallChance = 0.005;
                        cfg.stallMs = 200;
                        long[] r = run(cfg);
                        judged += r[0];
                        ray += r[1];
                        other += r[2];
                        attacks += r[3];
                        grim += r[4];
                    }
                }
            }
            System.out.printf("grim-via legit %d: ours judged %d of %d, failed %d; Grim flagged %d%n",
                    protocol, judged, attacks, ray + other, grim);
            assertEquals(0, ray + other, protocol + ": legit failures");
        }
    }

    @Test
    void reachCheatLeavingOutTicks() {
        double[][] nets = {{20, 5}, {60, 20}, {150, 40}, {300, 120}};
        double[] accels = {0.13, 0.098};
        double[] reaches = {3.3, 3.6};
        int[] gaps = {0, 20, 5};
        StringBuilder behind = new StringBuilder();
        for (double accel : accels) {
            for (double reach : reaches) {
                for (int gap : gaps) {
                    long attacks = 0;
                    long ours = 0;
                    long grim = 0;
                    for (double[] net : nets) {
                        for (long seed = 1; seed <= 3; seed++) {
                            VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                            cfg.protocol = 340;
                            cfg.seed = 31 * seed + (long) net[0];
                            cfg.baseLatencyMs = net[0];
                            cfg.jitterMs = net[1];
                            cfg.ticks = 1500;
                            cfg.reach = reach;
                            cfg.minHitDistance = 3.0;
                            cfg.skipEvery = gap;
                            cfg.moveAccel = accel;
                            long[] r = run(cfg);
                            attacks += r[3];
                            ours += r[1];
                            grim += r[4];
                        }
                    }
                    System.out.printf("grim-via 1.12.2 %s, reach %.1f, gap %d: %d attacks, ours %.0f %%, Grim %.0f %%%n",
                            accel == 0.13 ? "sprinting" : "walking", reach, gap, attacks,
                            100.0 * ours / attacks, 100.0 * grim / attacks);
                    if (ours < grim) {
                        behind.append(accel).append('/').append(reach).append('/').append(gap).append(' ');
                    }
                }
            }
        }
        assertEquals("", behind.toString(), "behind Grim");
    }
}
