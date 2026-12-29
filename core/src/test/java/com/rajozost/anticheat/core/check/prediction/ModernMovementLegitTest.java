package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.Outcome;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.RELEASES;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.SURFACE_RELEASES;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.TICKS;
import static com.rajozost.anticheat.core.check.prediction.ModernMovementChecksTest.run;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Legit 1.9+ clients of every release against the movement checks (a class of its own, so the test forks share the runs
 * with {@link ModernMovementChecksTest}): knockback, hunger, edges, ceilings and skipped idle ticks.
 */
class ModernMovementLegitTest {

    @Test
    void legitClientOfEveryReleaseFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (long seed = 1; seed <= 4; seed++) {
                    // Seeds 3 and 4 hold the jump key (bunny hops; 4 under a ceiling everywhere): the delay every time.
                    long s = seed;
                    Outcome o = run(protocol, seed, Cheat.NONE, tickEnd, sim -> {
                        sim.holdJump = s >= 3;
                        sim.ceilingAll = s == 4;
                    });
                    assertTrue(o.prediction.judged() > TICKS / 4, protocol + " judged " + o.prediction.judged());
                    if (!o.flags.isEmpty()) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * ViaBackwards on a proxy tells a 1.21.6+ server by a timer beside the client's packets when one before 1.21.2 sneaks:
     * up to some ticks late, and nothing of a short tap. Every tick is tried with the key held and not.
     */
    @Test
    void legitClientWhoseSneaksAreToldLateFailsNothing() {
        List<String> failures = new ArrayList<>();
        int everything = ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS | ModernClientSimulation.SHAPES;
        for (int protocol : new int[] {763, Protocols.V1_20_5, Protocols.V1_21}) {
            for (long seed = 1; seed <= 4; seed++) {
                long s = seed;
                Outcome o = run(protocol, seed, Cheat.NONE, false, seed > 2 ? everything : 0,
                        ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES, sim -> sim.lateSneaks = new Random(s));
                assertTrue(o.prediction.judged() > TICKS / 4, protocol + " judged " + o.prediction.judged());
                if (!o.flags.isEmpty()) {
                    failures.add(protocol + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * Knockbacks that 100 random runs met once each: one stopped by a ceiling 0.0006 in over the box (VelocityA), one
     * after idle ticks that had left the plain floor for ice (VelocityJ), one beside a ceiling's edge that a start 0.03
     * off would have ducked under with a step (PredictionA), one that flew 1.2 blocks in a tick onto a vine with the
     * jump key held (PredictionA).
     */
    @Test
    void legitKnockbackAtAnEdgeFailsNothing() {
        int everything = ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS | ModernClientSimulation.SHAPES;
        int[][] runs = {{107, 11, 0}, {210, 12, 0}, {340, 19, 0}, {767, 18, everything}};
        for (int[] run : runs) {
            Outcome o = run(run[0], run[1], Cheat.NONE, false, run[2], ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES,
                    sim -> { });
            assertTrue(o.flags.isEmpty(), run[0] + " seed " + run[1] + " " + o.flags + " " + o.details);
        }
    }

    /**
     * Soul sand (1.15+ it slows from half a block below the feet too), snow layers, ladders and vines, fences, walls and
     * panes; and the same with stairs, chests, doors, trapdoors and farmland between them.
     */
    @Test
    void legitClientOnEverySurfaceFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : SURFACE_RELEASES) {
            for (long seed : new long[] {11, 12, 14, 15}) {
                int shapes = seed > 12 ? ModernClientSimulation.SHAPES : 0;
                Outcome o = run(protocol, seed, Cheat.NONE, false,
                        ModernClientSimulation.SURFACES | ModernClientSimulation.JOINS | shapes,
                        ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES, sim -> { });
                if (!o.flags.isEmpty()) {
                    failures.add(protocol + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * The uplink stands still for longer than the second of packets that bounds the skipped ticks, then all of it arrives
     * at once: by arrival times every span of that burst is one tick ({@code SkippedTicks}). Until 2026-12-22 a tick that
     * 1.9-1.18 had not sent in there (moved less than 0.03) failed PredictionA, SpeedB and FlyA, in 14 of these 24 runs.
     */
    @Test
    void legitClientAfterLongUplinkStallsFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : new int[] {Protocols.V1_9, 340, 498, 754, 763, Protocols.V1_21}) {
            for (long seed = 1; seed <= 4; seed++) {
                Outcome o = run(protocol, seed, Cheat.NONE, false, sim -> sim.uplinkStall = 2_000_000_000L);
                assertTrue(o.prediction.judged() > TICKS / 4, protocol + " judged " + o.prediction.judged());
                if (!o.flags.isEmpty()) {
                    failures.add(protocol + " seed " + seed + " " + o.flags + " " + o.details);
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * 300 ms with jitter and 3 % of the packets lost each way: the delay on the way up may fall by a tick just as the
     * one on the way down rises, and a skipped tick then arrives as if there were none. At the top of a jump it moves less
     * than 0.03, and the tick after it failed PredictionA in 21 of 594 such runs until 2026-12-23 (the first five). Two:
     * a knockback whose answer came more than eight ticks late, applied against a wall (VelocityB). Three: two skipped
     * ticks in one burst. The last two: 1.14-1.20.6 steps off the edge it lands on, and a rounded sum says whether it landed;
     * a skipped tick within a second of joining, before the client had answered often enough to tell the delay.
     */
    @Test
    void legitClientOnALineThatLosesPacketsFailsNothing() {
        List<String> failures = new ArrayList<>();
        int[][] runs = {{107, 1}, {107, 32}, {498, 8}, {754, 4}, {754, 12}, {767, 239}, {107, 293},
                {498, 1112}, {498, 1127}, {340, 1193}, {754, 926}, {754, 670}};
        for (int[] run : runs) {
            Outcome o = run(run[0], run[1], Cheat.NONE, false, sim -> {
                sim.lossyLine = true;
                sim.holdJump = run[1] % 2 == 0;
            });
            assertTrue(o.prediction.judged() > TICKS / 4, run[0] + " judged " + o.prediction.judged());
            if (!o.flags.isEmpty()) {
                failures.add(run[0] + " seed " + run[1] + " " + o.flags + " " + o.details);
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * At 18-22 fps a frame takes about as long as a tick: every tick of a second may come late, until one frame runs two
     * of them and the first, an idle one, has no packet. The arrival times say no tick was skipped there. Each of these
     * runs failed PredictionA before the frames were followed ({@code SkippedTicks.frame}; 14 of 750).
     */
    @Test
    void legitClientAtALowFrameRateFailsNothing() {
        List<String> failures = new ArrayList<>();
        int[][] runs = {{107, 41, 19}, {107, 141, 19}, {340, 11, 19}, {340, 47, 20}, {340, 52, 20}, {340, 102, 20},
                {498, 62, 20}, {498, 102, 20}, {754, 77, 20}, {754, 137, 20}};
        for (int[] run : runs) {
            Outcome o = run(run[0], run[1], Cheat.NONE, false, sim -> {
                sim.frameNanos = 1_000_000_000L / run[2];
                sim.holdJump = run[1] % 4 == 0;
            });
            assertTrue(o.prediction.judged() > TICKS / 4, run[0] + " judged " + o.prediction.judged());
            if (!o.flags.isEmpty()) {
                failures.add(run[0] + " seed " + run[1] + " " + o.flags + " " + o.details);
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /**
     * 1.14+ on ladders and vines under a low ceiling with the jump key held: within 10 ticks of the last jump it does
     * not jump, but still climbs ({@code (horizontalCollision || jumping) && onClimbable()}). Each run failed
     * PredictionA before that was tried (38 of 680 such runs).
     */
    @Test
    void heldJumpKeyOnALadderFailsNothing() {
        List<String> failures = new ArrayList<>();
        int[][] runs = {{498, 1031}, {754, 1019}, {757, 1003}, {758, 1021}, {763, 1038}, {767, 1031}, {768, 1010},
                {769, 1031}, {774, 1039},
                // The key held in a tick without a packet.
                {498, 1099}, {757, 1063}};
        for (int[] run : runs) {
            int seed = run[1];
            Outcome o = run(run[0], seed, Cheat.NONE, false, ModernClientSimulation.SURFACES
                            | ModernClientSimulation.JOINS | (seed % 2 == 0 ? ModernClientSimulation.SHAPES : 0),
                    ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES, sim -> {
                        sim.holdJump = seed % 4 >= 2;
                        sim.ceilingAll = seed % 4 == 3;
                    });
            if (!o.flags.isEmpty()) {
                failures.add(run[0] + " seed " + seed + " " + o.flags + " " + o.details);
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }
}
