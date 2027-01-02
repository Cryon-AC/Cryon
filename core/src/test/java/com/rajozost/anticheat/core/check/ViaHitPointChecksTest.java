package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.movement.MotionView;
import com.rajozost.anticheat.core.sim.ModernHost;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MisplaceA/B, HitboxD, ReachC and ReachD on 1.9-1.21 clients (ViaVersion), each with its release's pick: the
 * border (0 from 1.9), the sneaking eye (1.27 from 1.14), the look formula and pick yaw, the hit point of an eye inside
 * the box ({@link Protocols#hitPointAtEyeInside}), idle ticks without a flying packet up to 1.21.1 and the tick end from
 * 1.21.2. A legitimate client fails none of them; a client that shows the target moved, ray-traces a grown or moved box
 * or right-clicks beyond reach is caught as a 1.8.9 one is.
 */
class ViaHitPointChecksTest {

    private static final double[][] NETWORK_PROFILES = {
            // base RTT ms, jitter ms
            {0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200},
    };

    /**
     * Releases with their own pick facts: 1.9, 1.11.2, 1.12.2, 1.13.2, 1.14.4, 1.16.5, 1.20.1, 1.21.1; 1.21.4, 1.21.11,
     * 26.1, 26.4.1.
     */
    private static final int[] SKIPPING = {107, 316, 340, 404, 498, 754, 763, 767};
    private static final int[] TICK_END = {769, 774, 775, 778};

    /** Client and modern server: of one release, and with ViaVersion or ViaBackwards between them. */
    private static final int[][] MODERN = {{767, 767}, {774, 774}, {774, 778}, {767, 778}, {778, 774}, {778, 778}};

    private static final CheckType[] JUDGED = {CheckType.MISPLACE_A, CheckType.MISPLACE_B, CheckType.HITBOX_D,
            CheckType.REACH_D, CheckType.REACH_C, CheckType.REACH_A, CheckType.REACH_B, CheckType.HITBOX_A,
            CheckType.HITBOX_B};

    private static final class Run {
        final long[] failures = new long[JUDGED.length];
        final List<Violation> raised = new ArrayList<>();
        final int[] quiet = new int[JUDGED.length];
        long hitPoints;
        long attacks;
        long rightClicks;

        long failures(CheckType type) {
            return failures[index(type)];
        }

        boolean confirmed(CheckType type) {
            if (quiet[index(type)] > 0) {
                return true;
            }
            for (Violation v : raised) {
                if (v.check == type && v.confirmed) {
                    return true;
                }
            }
            return false;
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
    }

    private static int index(CheckType type) {
        for (int i = 0; i < JUDGED.length; i++) {
            if (JUDGED[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.toString());
    }

    private static VanillaCombatSimulation.Config config(int[] pair, double[] net, long seed) {
        VanillaCombatSimulation.Config cfg = config(pair[0], net, seed);
        cfg.serverProtocol = pair[1];
        return cfg;
    }

    private static VanillaCombatSimulation.Config config(int protocol, double[] net, long seed) {
        return config(protocol, net, seed, true);
    }

    /**
     * {@code moving}: ground movement with sprinting input as in a fight (a skipped tick then needs the player to have
     * stopped, so most spans are proven one tick by the move); else the random walk of small steps, which leaves many
     * spans unproven. Idle stretches and frame stalls for a client that skips idle ticks either way.
     */
    private static VanillaCombatSimulation.Config config(int protocol, double[] net, long seed, boolean moving) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        if (moving) {
            cfg.moveAccel = 0.13;
        }
        cfg.protocol = protocol;
        cfg.tickEnd = protocol >= Protocols.V1_21_2;
        cfg.seed = seed * 7919 + (long) net[0] + 31L * protocol;
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1500;
        cfg.rightClickChance = 0.4;
        if (Protocols.skipsTicks(protocol, cfg.tickEnd)) {
            cfg.idleChance = 0.05;
            cfg.idleTicksMax = 12;
            cfg.stallChance = 0.005;
            cfg.stallMs = 200;
        }
        return cfg;
    }

    /** Flat open ground: nothing gives the attacker a lower pose than its packets say. */
    private static final MotionView OPEN_GROUND = new MotionView() {
        @Override
        public boolean clear(double minX, double minY, double minZ, double maxX, double maxY, double maxZ,
                             long ackedSequence) {
            return true;
        }

        @Override
        public boolean upright(double x, double y, double z, long ackedSequence) {
            return true;
        }
    };

    private static Run run(VanillaCombatSimulation.Config cfg) {
        Run r = new Run();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        CombatChecks checks = cfg.serverProtocol == Protocols.V1_8 ? new CombatChecks(CheckConfig::defaults, r.raised::add)
                : onModernServer(ctx, cfg, r);
        if (cfg.serverProtocol == Protocols.V1_8) {
            ctx.addListeners(checks);
        }
        ctx.addTickListener((player, nanos) -> checks.drain(OPEN_GROUND));
        new VanillaCombatSimulation(cfg).run(ctx);
        for (int i = 0; i < JUDGED.length; i++) {
            r.failures[i] = checks.failures(JUDGED[i]);
            r.quiet[i] = checks.quietConfirmations(JUDGED[i]);
        }
        r.hitPoints = checks.judgedHitPoints();
        r.attacks = checks.evaluatedAttacks();
        r.rightClicks = checks.judgedRightClicks();
        return r;
    }

    /** As the plugin registers them there, among all the others. */
    private static CombatChecks onModernServer(PlayerContext ctx, VanillaCombatSimulation.Config cfg, Run r) {
        ModernHost host = new ModernHost(ctx);
        new ModernCheckSet(host, new ModernGates(cfg.protocol, cfg.serverProtocol, false, true, false),
                CheckConfig::defaults, r.raised::add).add(cfg.protocol);
        return host.combat;
    }

    /** 1.8.9 first: the reference each release is held to. */
    private static int[] releases() {
        int[] all = new int[1 + SKIPPING.length + TICK_END.length];
        all[0] = Protocols.V1_8;
        System.arraycopy(SKIPPING, 0, all, 1, SKIPPING.length);
        System.arraycopy(TICK_END, 0, all, 1 + SKIPPING.length, TICK_END.length);
        return all;
    }

    @Test
    void legitimateFightsWithBlockHitsFailNothing() {
        for (int protocol : releases()) {
            long hitPoints = 0;
            long attacks = 0;
            long clicks = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 4; seed++) {
                    Run r = run(config(protocol, net, seed, seed % 2 == 0));
                    hitPoints += r.hitPoints;
                    attacks += r.attacks;
                    clicks += r.rightClicks;
                    for (int i = 0; i < JUDGED.length; i++) {
                        assertEquals(0L, r.failures[i], Protocols.name(protocol) + ": " + JUDGED[i]
                                + " failed a legitimate fight at " + net[0] + "/" + net[1] + " ms, seed " + seed
                                + ": " + r.raised);
                    }
                }
            }
            System.out.printf("%s legit: %d attacks, %d hit points, %d right clicks judged%n", Protocols.name(protocol),
                    attacks, hitPoints, clicks);
            assertTrue(hitPoints > 500, Protocols.name(protocol) + ": too few hit points judged: " + hitPoints);
        }
    }

    /** Between two releases one of which is 26.1+ the hit point arrives rounded, and a 26.1+ server gets no INTERACT. */
    @Test
    void legitimateFightsOnModernServersFailNothing() {
        for (int[] pair : MODERN) {
            long hitPoints = 0;
            for (double[] net : NETWORK_PROFILES) {
                Run r = run(config(pair, net, 5));
                hitPoints += r.hitPoints;
                for (int i = 0; i < JUDGED.length; i++) {
                    assertEquals(0L, r.failures[i], Protocols.name(pair[0]) + " on " + Protocols.name(pair[1]) + ": "
                            + JUDGED[i] + " failed a legitimate fight at " + net[0] + "/" + net[1] + " ms: "
                            + r.raised);
                }
            }
            assertTrue(hitPoints > 200, Protocols.name(pair[0]) + " on " + Protocols.name(pair[1])
                    + ": too few hit points judged: " + hitPoints);
        }
    }

    /** A spear's ray begins two blocks from the eye, maybe inside the target, and also takes one it passes by 0.125. */
    @Test
    void rightClicksWithASpearFailNothing() {
        for (int[] pair : MODERN) {
            if (!Protocols.picksWithItemRange(pair[0])) {
                continue;
            }
            long hitPoints = 0;
            for (double[] net : NETWORK_PROFILES) {
                String at = Protocols.name(pair[0]) + " on " + Protocols.name(pair[1]) + " at " + net[0] + "/" + net[1];
                VanillaCombatSimulation.Config cfg = config(pair, net, 7);
                cfg.rightClickSpear = true;
                Run r = run(cfg);
                hitPoints += r.hitPoints;
                for (int i = 0; i < JUDGED.length; i++) {
                    assertEquals(0L, r.failures[i], at + ": " + JUDGED[i] + " failed: " + r.raised);
                }
                assertTrue(r.raised.stream().noneMatch(v -> v.check == CheckType.AUTOBLOCK_D), at + ": " + r.raised);
                cfg = config(pair, net, 7);
                cfg.rightClickSpear = true;
                cfg.misplace = 0.05;
                assertTrue(run(cfg).confirmed(CheckType.MISPLACE_A), at + ": misplace 0.05");
            }
            assertTrue(hitPoints > 200, Protocols.name(pair[0]) + ": " + hitPoints);
        }
    }

    @Test
    void cheatsOnModernServersAreCaughtFromBlockHits() {
        for (int[] pair : MODERN) {
            for (double[] net : NETWORK_PROFILES) {
                String at = Protocols.name(pair[0]) + " on " + Protocols.name(pair[1]) + " at " + net[0] + "/" + net[1];
                VanillaCombatSimulation.Config cfg = config(pair, net, 6);
                cfg.misplace = 0.05;
                assertTrue(run(cfg).confirmed(CheckType.MISPLACE_A), at + ": misplace 0.05");
                cfg = config(pair, net, 6);
                cfg.hitboxExpand = 0.05;
                assertTrue(run(cfg).confirmed(CheckType.HITBOX_D), at + ": a box grown by 0.05");
                cfg = config(pair, net, 6);
                cfg.interactReach = 3.6;
                cfg.minHitDistance = 3.1;
                assertTrue(run(cfg).confirmed(CheckType.REACH_C), at + ": right clicks to 3.6");
            }
        }
    }

    @Test
    void misplaceIsCaughtFromBlockHits() {
        for (int protocol : releases()) {
            int confirmed = 0;
            int runs = 0;
            long failed = 0;
            long hitPoints = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 2; seed++) {
                    VanillaCombatSimulation.Config cfg = config(protocol, net, seed);
                    cfg.misplace = 0.05;
                    Run r = run(cfg);
                    runs++;
                    hitPoints += r.hitPoints;
                    failed += r.failures(CheckType.MISPLACE_A);
                    confirmed += r.confirmed(CheckType.MISPLACE_A) ? 1 : 0;
                    assertEquals(0L, r.failures(CheckType.HITBOX_D), "a moved target is still a vanilla box");
                }
            }
            System.out.printf("%s misplace 0.05: MisplaceA %d of %d block-hits, confirmed in %d of %d fights%n",
                    Protocols.name(protocol), failed, hitPoints, confirmed, runs);
            assertEquals(runs, confirmed, Protocols.name(protocol) + ": MisplaceA must confirm every fight");
        }
    }

    @Test
    void grownAndMovedBoxesAreCaughtFromBlockHits() {
        for (int protocol : releases()) {
            int grownCaught = 0;
            int movedCaught = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 2; seed++) {
                    VanillaCombatSimulation.Config cfg = config(protocol, net, seed);
                    cfg.hitboxExpand = 0.05;
                    Run grown = run(cfg);
                    grownCaught += grown.confirmed(CheckType.HITBOX_D) ? 1 : 0;
                    cfg = config(protocol, net, seed);
                    cfg.boxShift = 0.4;
                    cfg.reach = 3.4;
                    cfg.interactReach = 3.4;
                    Run moved = run(cfg);
                    movedCaught += moved.caught() ? 1 : 0;
                    runs++;
                }
            }
            System.out.printf("%s: hitbox +0.05 HitboxD confirmed in %d of %d fights, box moved 0.4 caught in %d%n",
                    Protocols.name(protocol), grownCaught, runs, movedCaught);
            assertEquals(runs, grownCaught, Protocols.name(protocol) + ": HitboxD must confirm every fight");
            assertEquals(runs, movedCaught, Protocols.name(protocol) + ": a moved box must be caught in every fight");
        }
    }

    @Test
    void rightClicksBeyondReachFailReachC() {
        for (int protocol : releases()) {
            int confirmed = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = config(protocol, net, 1);
                cfg.interactReach = 3.6;
                cfg.minHitDistance = 3.1;
                Run r = run(cfg);
                runs++;
                confirmed += r.confirmed(CheckType.REACH_C) ? 1 : 0;
            }
            System.out.printf("%s: right clicks to 3.6 ReachC confirmed in %d of %d fights%n",
                    Protocols.name(protocol), confirmed, runs);
            assertEquals(runs, confirmed, Protocols.name(protocol) + ": ReachC must confirm every fight");
        }
    }

    /** Small box growth and MisplaceB's long memory on attacks alone, as on 1.8.9 (MisplaceChecksTest). */
    @Test
    void smallGrowthAndSparseMisplaceOnAttacksAreCaught() {
        for (int protocol : releases()) {
            int edge = 0;
            int misplace = 0;
            int lost = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = config(protocol, net, 2);
                cfg.rightClickChance = 0.0;
                cfg.ticks = 6000;
                cfg.hitboxExpand = 0.04;
                Run grown = run(cfg);
                edge += grown.caught() ? 1 : 0;

                cfg = config(protocol, net, 2);
                cfg.rightClickChance = 0.0;
                cfg.ticks = 6000;
                cfg.misplace = 0.1;
                Run moved = run(cfg);
                boolean b = moved.confirmed(CheckType.MISPLACE_B);
                misplace += b || moved.caught() ? 1 : 0;
                lost += b && !moved.caught() ? 1 : 0;
                runs++;
            }
            System.out.printf("%s: hitbox +0.04 on attacks caught in %d of %d fights, misplace 0.1 in %d%n",
                    Protocols.name(protocol), edge, runs, misplace);
            assertEquals(0, lost, "a fight MisplaceB confirms is reported confirmed");
            assertEquals(runs, misplace, Protocols.name(protocol) + ": misplace 0.1 must be caught in every fight");
            // A span that may hold a skipped tick is judged on every view it may have shown (eye within the move
            // threshold, optional ticks of the target): a box grown by a few hundredths is caught less there.
            // A 1.21.11+ attack is allowed along two yaws (the item pick's and the normal one), so an attack just beside
            // the box along the one often lies on it along the other: one fight more to confirm at the most.
            int floor = Protocols.skipsTicks(protocol, protocol >= Protocols.V1_21_2) ? runs / 2
                    : Protocols.picksWithItemRange(protocol) ? runs - 1 : runs;
            assertTrue(edge >= floor, Protocols.name(protocol) + ": a box grown 0.04 caught in " + edge);
        }
    }
}
