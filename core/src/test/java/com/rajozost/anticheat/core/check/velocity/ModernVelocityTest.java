package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.sim.ModernMovementRig;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Knockback on 1.9+ clients (ViaVersion) end to end, through the checks the plugin registers for one
 * ({@link ModernMovementRig}): every push a 1.8.8 server sends (velocity, explosion, both in one tick), each release's
 * precision, and the velocity cheats of {@link ModernMovementSimulation} per release.
 */
class ModernVelocityTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, 404, 498, 754, Protocols.V1_18_2, 763, Protocols.V1_21,
        Protocols.V1_21_2, Protocols.V1_21_5, 773, Protocols.V1_21_11, Protocols.V26_4};
    static final int TICKS = 6000;

    static final class Outcome {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();
        ModernMovementSimulation sim;
        ModernMovementRig rig;

        int flags(CheckType type) {
            return flags.getOrDefault(type, 0);
        }

        int family(String family) {
            int n = 0;
            for (Map.Entry<CheckType, Integer> e : flags.entrySet()) {
                if (e.getKey().family().equals(family)) {
                    n += e.getValue();
                }
            }
            return n;
        }
    }

    static Outcome run(int protocol, long seed, boolean tickEnd, Consumer<ModernMovementSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Outcome out = new Outcome();
        ViolationSink sink = v -> {
            out.flags.merge(v.check, 1, Integer::sum);
            if (out.details.size() < 4) {
                out.details.add(v.check + " " + v.detail);
            }
        };
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ModernMovementRig rig = new ModernMovementRig(ctx, () -> cfg, sink, 0);
        ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, TICKS, Cheat.NONE, tickEnd, 0, 0,
                ctx);
        rig.arena(sim.arena);
        tweak.accept(sim);
        sim.run();
        out.sim = sim;
        out.rig = rig;
        System.out.println(String.format("VELO %3d%s seed %d kb %d explosions %d ground %d resets %d cuts %d held %d "
                        + "judged %d flags %s %s", protocol, tickEnd ? "+end" : "", seed, sim.knockbacksTaken,
                sim.explosionsTaken, sim.groundKnockbacks, sim.jumpResets, sim.cuts, sim.txHeld,
                rig.prediction.judged(), out.flags, out.details));
        return out;
    }

    /**
     * Every push a 1.8.8 server sends a player, as the plugin brackets them: explosions (alone, two in a tick, with a
     * knockback in the same tick) and two knockbacks in one tick; seeds 3 and 4 in a fight (a knockback about every
     * second).
     */
    static void legit(ModernMovementSimulation sim, long seed) {
        sim.bracketKnockback = true;
        sim.explosionEvery = 60;
        sim.pairShare = 0.3D;
        if (seed >= 3) {
            sim.velocityEvery = 20;
        }
    }

    @Test
    void legitPushesOfEveryReleaseFailNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (long seed = 1; seed <= 4; seed++) {
                    long s = seed;
                    Outcome o = run(protocol, seed, tickEnd, sim -> legit(sim, s));
                    assertTrue(o.sim.explosionsTaken > 40, protocol + " explosions " + o.sim.explosionsTaken);
                    if (!o.flags.isEmpty()) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /** A player who mostly stands still and is hit, beside blocks and under ceilings, on good lines and poor ones. */
    @Test
    void hitWhileStandingStillFailsNothing() {
        List<String> failures = new ArrayList<>();
        long hits = 0;
        for (int protocol : RELEASES) {
            for (long seed = 11; seed <= 14; seed++) {
                boolean poor = seed % 2 == 0;
                Outcome o = run(protocol, seed, Protocols.sendsTickEnd(protocol), sim -> {
                    legit(sim, 3);
                    sim.stands = true;
                    sim.stalls = poor;
                });
                hits += o.sim.groundKnockbacks;
                if (!o.flags.isEmpty()) {
                    failures.add(protocol + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
        assertTrue(hits > 5_000, "hits on the ground " + hits);
    }

    /**
     * A jump beside the edge of a ceiling stays on the floor (before 1.14 and from 1.21) or under the ceiling and keeps
     * only its sprint push, because the step gets farther than the jump, here in the tick of a knockback.
     */
    @Test
    void jumpsLostBesideACeilingFailNothing() {
        long[][] runs = {{Protocols.V1_9, 1001}, {Protocols.V1_9, 1015}, {Protocols.V1_9, 1016}, {340, 1032},
                {404, 1027}, {Protocols.V1_21, 1025}, {Protocols.V1_21_11, 1007}, {Protocols.V1_21_11, 1024}};
        for (long[] r : runs) {
            Outcome o = run((int) r[0], r[1], Protocols.sendsTickEnd((int) r[0]), sim -> {
                legit(sim, 3);
                sim.jumpResetChance = 0.6D;
            });
            assertEquals(0, o.flags(CheckType.PREDICTION_A), r[0] + " seed " + r[1] + " " + o.details);
        }
    }

    /** Legit fights ({@code protocol, seed, share of knockbacks the player jumps in, in percent}) that failed once. */
    private static void nothingFails(int[][] fights) {
        for (int[] r : fights) {
            Outcome o = run(r[0], r[1], Protocols.sendsTickEnd(r[0]), sim -> {
                legit(sim, 3);
                sim.jumpResetChance = r[2] / 100.0D;
            });
            o.flags.remove(CheckType.VELOCITY_E);
            o.flags.remove(CheckType.VELOCITY_I);
            assertTrue(o.flags.isEmpty(), r[0] + " seed " + r[1] + " " + o.flags + " " + o.details);
        }
    }

    /**
     * What an idle tick the client does not send hides: an explosion that stops a fall, one up against a ceiling, the
     * first of two pushes, the keys, a jump whose rise a step took, the ice or the end of a wall the player slid to.
     */
    @Test
    void whatAnIdleTickHidesFailsNothing() {
        nothingFails(new int[][] {{Protocols.V1_9, 1029, 60}, {Protocols.V1_9, 1035, 60}, {404, 2108, 0}, {754, 2130, 30},
                {340, 2096, 0}, {340, 1022, 60}, {340, 1042, 30}, {404, 1076, 30}, {754, 2105, 30},
                {Protocols.V1_9, 3203, 0}, {767, 3017, 0}, {754, 4069, 0}});
    }

    /** From a start not exactly known the head met a ceiling's edge or passed beside it. */
    @Test
    void aCeilingsEdgeWithinTheSlackFailsNothing() {
        nothingFails(new int[][] {{Protocols.V1_9, 2078, 0}, {Protocols.V1_9, 2081, 30}});
    }

    /** A sneaker stood still at an edge with a knockback behind it, and jumped. */
    @Test
    void aKnockbackBehindASneakEdgeFailsNothing() {
        nothingFails(new int[][] {{754, 2189, 30}, {767, 2197, 0}, {754, 2453, 30}, {754, 2471, 0}});
    }

    /** From a start not exactly known a wall stopped the client on its way, not where it ended. */
    @Test
    void aWallPassedOnTheWayFailsNothing() {
        nothingFails(new int[][] {{498, 3186, 0}});
    }

    /** 1.13.2: a fall steps onto a carpet and ends above it, a tick not sent sinks to it, and the jump starts there. */
    @Test
    void aJumpAfterSinkingToTheFloorFailsNothing() {
        nothingFails(new int[][] {{404, 3106, 30}});
    }

    /** 1.14-1.20.6: a knockback under a low ceiling steps past it and rises behind it. */
    @Test
    void aKnockbackThatRisesBehindACeilingFailsNothing() {
        nothingFails(new int[][] {{498, 3092, 0}});
    }

    /** 1.14+ sprints on while it eats: the input is the sprint's x0.2. */
    @Test
    void aKnockbackWhileEatingInASprintFailsNothing() {
        nothingFails(new int[][] {{774, 2061, 0}});
    }

    /** The feet end less than 0.001 under the top of a block beside the player, which stops it like any other. */
    @Test
    void fallingCloseBesideABlockFailsNothing() {
        nothingFails(new int[][] {{Protocols.V1_9, 2115, 0}, {340, 2223, 0}, {404, 2024, 0}, {498, 2150, 30}});
    }

    /** A cheat of {@link ModernMovementSimulation} and the family that must flag it on every release. */
    private static void expect(String family, Consumer<ModernMovementSimulation> cheat, String what) {
        List<String> missed = new ArrayList<>();
        for (int protocol : CHEAT_RELEASES) {
            boolean tickEnd = Protocols.sendsTickEnd(protocol);
            Outcome o = run(protocol, 1, tickEnd, sim -> {
                legit(sim, 3);
                cheat.accept(sim);
            });
            if (o.family(family) == 0) {
                missed.add(protocol + (tickEnd ? "+end" : "") + " " + o.flags);
            }
        }
        assertTrue(missed.isEmpty(), what + " not flagged by " + family + " on " + missed);
    }

    static final int[] CHEAT_RELEASES = {Protocols.V1_9, 340, 754, 767, Protocols.V1_21_5, 773, Protocols.V1_21_11};

    @Test
    void refusedKnockbackIsFlaggedOnEveryRelease() {
        expect("Prediction", sim -> {
            sim.velocityHorizontal = 0.0D;
            sim.velocityVertical = 0.0D;
        }, "refused");
    }

    @Test
    void partialKnockbackIsFlaggedOnEveryRelease() {
        expect("Prediction", sim -> sim.velocityHorizontal = 0.8D, "80 % horizontal");
        expect("Prediction", sim -> sim.velocityVertical = 0.8D, "80 % vertical");
    }

    /** An explosion's push alone. */
    @Test
    void cutExplosionsAreFlaggedOnEveryRelease() {
        expect("Prediction", sim -> {
            sim.velocityHorizontal = 0.5D;
            sim.velocityVertical = 0.5D;
            sim.velocityExplosions = true;
            sim.velocityKnockbacks = false;
        }, "explosions 50 %");
    }

    @Test
    void delayedCutsAreFlaggedOnEveryRelease() {
        expect("Prediction", sim -> {
            sim.velocityHorizontal = 0.8D;
            sim.velocityDelayTicks = 1;
        }, "80 % a tick late");
    }

    /** Knockback Delay was judged for 1.8.9 only before 2026-12-22: every hold passed on 1.9+. */
    @Test
    void heldKnockbackIsFlaggedOnEveryRelease() {
        expect("KnockbackDelay", sim -> sim.kbHoldMs = 300.0D, "300 ms on every knockback");
        expect("KnockbackDelay", sim -> {
            sim.kbHoldMs = 300.0D;
            sim.kbHoldChance = 0.1D;
        }, "300 ms on one in ten");
    }

    /**
     * Jump reset on every release that sends its keys, between walls, slabs and explosions: by the jump key it is
     * VelocityI's, by a call of the jump JumpB's. The legit fights above hold both rules to 0.
     */
    @Test
    void jumpResetModulesAreFlaggedByTheKeys() {
        for (int protocol : RELEASES) {
            if (protocol < Protocols.V1_21_2) {
                continue;
            }
            Outcome byKey = run(protocol, 1, true, sim -> {
                legit(sim, 3);
                sim.jumpResetChance = 1.0D;
            });
            assertTrue(byKey.flags(CheckType.VELOCITY_I) >= 3, protocol + " " + byKey.flags);
            assertEquals(0, byKey.flags(CheckType.JUMP_B), protocol + " " + byKey.flags);
            Outcome byCall = run(protocol, 1, true, sim -> {
                legit(sim, 3);
                sim.jumpResetChance = 0.2D;
                sim.jumpResetCalls = true;
            });
            assertTrue(byCall.flags(CheckType.JUMP_B) >= 2, protocol + " " + byCall.flags);
        }
    }
}
