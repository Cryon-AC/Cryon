package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.geometry.LookVector;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MisplaceA, MisplaceB and HitboxD against the simulated 1.8.9 client: legitimate fights with block-hits never fail,
 * a client that shows the target moved or ray-traces a grown box is caught from its right clicks.
 */
class MisplaceChecksTest {

    private static final double[][] NETWORK_PROFILES = {
            // base RTT ms, jitter ms
            {0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200},
    };

    private static final CheckType[] JUDGED = {CheckType.MISPLACE_A, CheckType.MISPLACE_B, CheckType.HITBOX_D,
            CheckType.REACH_A, CheckType.HITBOX_A, CheckType.HITBOX_B};

    private static final class Run {
        final long[] failures = new long[JUDGED.length];
        final List<Violation> raised = new ArrayList<>();
        final int[] quiet = new int[JUDGED.length];
        long hitPoints;
        long attacks;

        long failures(CheckType type) {
            for (int i = 0; i < JUDGED.length; i++) {
                if (JUDGED[i] == type) {
                    return failures[i];
                }
            }
            throw new IllegalArgumentException(type.toString());
        }

        /** Confirmed, reported or quietly (another family reported the cheat). */
        boolean wouldConfirm(CheckType type) {
            for (int i = 0; i < JUDGED.length; i++) {
                if (JUDGED[i] == type && quiet[i] > 0) {
                    return true;
                }
            }
            return confirmed(type);
        }

        /** Some Reach, Hitbox or Misplace check reported a confirmed violation. */
        boolean caught() {
            for (Violation v : raised) {
                String f = v.check.family();
                if (v.confirmed && (f.equals("Reach") || f.equals("Hitbox") || f.equals("Misplace"))) {
                    return true;
                }
            }
            return false;
        }

        boolean confirmed(CheckType type) {
            for (Violation v : raised) {
                if (v.check == type && v.confirmed) {
                    return true;
                }
            }
            return false;
        }
    }

    private static VanillaCombatSimulation.Config config(double[] net, long seed) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.seed = seed * 7919 + (long) net[0];
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1500;
        cfg.rightClickChance = 0.4;
        return cfg;
    }

    private static Run run(VanillaCombatSimulation.Config cfg) {
        Run r = new Run();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        CombatChecks checks = new CombatChecks(CheckConfig::defaults, r.raised::add);
        ctx.addListeners(checks);
        new VanillaCombatSimulation(cfg).run(ctx);
        for (int i = 0; i < JUDGED.length; i++) {
            r.failures[i] = checks.failures(JUDGED[i]);
            r.quiet[i] = checks.quietConfirmations(JUDGED[i]);
        }
        r.hitPoints = checks.judgedHitPoints();
        r.attacks = checks.evaluatedAttacks();
        return r;
    }

    @Test
    void legitimateBlockHitsNeverFail() {
        long hitPoints = 0;
        for (double[] net : NETWORK_PROFILES) {
            for (long seed = 1; seed <= 6; seed++) {
                Run r = run(config(net, seed));
                hitPoints += r.hitPoints;
                for (int i = 0; i < JUDGED.length; i++) {
                    assertEquals(0L, r.failures[i], JUDGED[i] + " failed a legitimate fight at " + net[0] + "/"
                            + net[1] + " ms, seed " + seed + ": " + r.raised);
                }
            }
        }
        System.out.printf("legit: %d block-hit points judged%n", hitPoints);
        assertTrue(hitPoints > 1000, "too few hit points judged: " + hitPoints);
    }

    /**
     * MisplaceB judges on the reading the player's hits have narrowed to, so the client's own (sine table, and the
     * previous yaw of a client without a mouse delay fix) must put every legitimate hit within reach.
     */
    @Test
    void theClientsOwnReadingExplainsEveryHit() {
        int[] hits = {0};
        for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
            int own = 1 << trig;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = config(net, 11 + trig);
                cfg.trig = trig;
                cfg.ticks = 6000;
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                ctx.addAttackListener((p, a) -> {
                    if (a.status == AttackResult.Status.OK) {
                        hits[0]++;
                        assertTrue((a.reachInterpretations & own) != 0, () -> net[0] + "/" + net[1] + " ms: " + a);
                    }
                });
                new VanillaCombatSimulation(cfg).run(ctx);
            }
        }
        assertTrue(hits[0] > 10_000, "hits " + hits[0]);
    }

    @Test
    void misplaceIsCaughtFromBlockHits() {
        double[] shifts = {0.01, 0.02, 0.03, 0.05, 0.1};
        for (double shift : shifts) {
            long hitPoints = 0;
            long failedA = 0;
            int confirmedA = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 3; seed++) {
                    VanillaCombatSimulation.Config cfg = config(net, seed);
                    cfg.misplace = shift;
                    Run r = run(cfg);
                    runs++;
                    hitPoints += r.hitPoints;
                    failedA += r.failures(CheckType.MISPLACE_A);
                    confirmedA += r.confirmed(CheckType.MISPLACE_A) ? 1 : 0;
                    assertEquals(0L, r.failures(CheckType.HITBOX_D), "a moved target is still a vanilla box");
                }
            }
            System.out.printf("misplace %.2f: MisplaceA %d of %d block-hits, confirmed in %d of %d fights%n",
                    shift, failedA, hitPoints, confirmedA, runs);
            if (shift >= 0.05) {
                assertEquals(runs, confirmedA, "MisplaceA must confirm every fight with a shift of " + shift);
            }
            if (shift >= 0.02) {
                assertTrue(failedA > 0, "MisplaceA never failed a shift of " + shift);
            }
        }
    }

    @Test
    void grownHitboxIsCaughtFromBlockHits() {
        double[] grows = {0.01, 0.05, 0.1};
        for (double grow : grows) {
            long hitPoints = 0;
            long failedD = 0;
            int confirmedD = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 3; seed++) {
                    VanillaCombatSimulation.Config cfg = config(net, seed);
                    cfg.hitboxExpand = grow;
                    Run r = run(cfg);
                    runs++;
                    hitPoints += r.hitPoints;
                    failedD += r.failures(CheckType.HITBOX_D);
                    confirmedD += r.confirmed(CheckType.HITBOX_D) ? 1 : 0;
                }
            }
            System.out.printf("hitbox +%.2f: HitboxD %d of %d block-hits, confirmed in %d of %d fights%n",
                    grow, failedD, hitPoints, confirmedD, runs);
            assertEquals(runs, confirmedD, "HitboxD must confirm every fight with a box grown by " + grow);
        }
    }

    /**
     * Small misplace on attacks alone (no block-hits): MisplaceB's long memory against ReachA's short one. Attacks alone
     * cannot tell Misplace from longer reach or a grown box, so MisplaceB may stay quiet while one of those reports the
     * cheat ({@link CombatAttribution}); a fight it would confirm must still be reported confirmed by some check.
     */
    @Test
    void sparseSmallMisplaceIsCaughtByMisplaceB() {
        double[] shifts = {0.03, 0.05, 0.1};
        for (double shift : shifts) {
            int confirmedB = 0;
            int confirmedReach = 0;
            int lost = 0;
            long failedB = 0;
            long attacks = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 3; seed++) {
                    VanillaCombatSimulation.Config cfg = config(net, seed);
                    cfg.rightClickChance = 0.0;
                    cfg.ticks = 6000;
                    cfg.misplace = shift;
                    cfg.reach = 3.0;
                    Run r = run(cfg);
                    runs++;
                    attacks += r.attacks;
                    failedB += r.failures(CheckType.MISPLACE_B);
                    boolean b = r.wouldConfirm(CheckType.MISPLACE_B);
                    confirmedB += b ? 1 : 0;
                    confirmedReach += r.wouldConfirm(CheckType.REACH_A) || r.wouldConfirm(CheckType.HITBOX_B) ? 1 : 0;
                    lost += b && !r.caught() ? 1 : 0;
                }
            }
            System.out.printf("misplace %.2f on attacks: MisplaceB %d of %d attacks, confirmed in %d of %d fights"
                    + " (ReachA/HitboxB: %d)%n", shift, failedB, attacks, confirmedB, runs, confirmedReach);
            assertTrue(confirmedB >= confirmedReach, "MisplaceB must not confirm fewer fights than ReachA");
            assertEquals(0, lost, "a fight MisplaceB confirms is reported confirmed");
        }
    }
}
