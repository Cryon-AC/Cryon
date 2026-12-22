package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Arena;
import com.rajozost.anticheat.core.sim.ModernClientSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PredictionA's version branches for 1.9+ clients ({@link PlayerPhysics} with {@link ModernBlocks}): a client of each
 * release ({@link ModernClientSimulation}) is always explained, and its knockback refused is seen.
 */
class ModernMovementTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, Protocols.V1_13, Protocols.V1_14, 578, 754,
        Protocols.V1_18_2, 765, Protocols.V1_20_5, Protocols.V1_21, 769, Protocols.V1_21_5, Protocols.V1_21_11};

    static final class Outcome {
        long ticks;
        long packets;
        long idle;
        long judged;
        long strict;
        long failed;
        long knockbacks;
        long knockbackFound;
        long ghostStarts;
        /** Judged ticks that ended on a ladder or vine, on soul sand, on snow layers. */
        long climbJudged;
        long soulJudged;
        long snowJudged;
        /** Judged ticks that ended touching a fence, wall, pane or iron bars. */
        long thinJudged;
        /** Judged ticks that ended touching stairs, a chest, door or trapdoor, or on farmland. */
        long shapedJudged;
        String firstFail;
    }

    static Outcome run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd) {
        return run(protocol, seed, ticks, cheat, tickEnd, false);
    }

    static Outcome run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, boolean surfaces) {
        return run(protocol, seed, ticks, cheat, tickEnd, surfaces ? ModernClientSimulation.SURFACES : 0, 0);
    }

    static Outcome run(int protocol, long seed, int ticks, Cheat cheat, boolean tickEnd, int features, int via) {
        MovementPredictor predictor = new MovementPredictor();
        Outcome out = new Outcome();
        long[] ghostBefore = {0};
        ModernClientSimulation.Counts counts = ModernClientSimulation.run(protocol, seed, ticks, cheat, tickEnd,
                features, via, (i, t, w, c) -> {
                    predictor.tick(w, t);
                    if (predictor.ghostTicks() != ghostBefore[0]) {
                        ghostBefore[0] = predictor.ghostTicks();
                        out.ghostStarts++;
                    }
                    if (predictor.knockbackFound()) {
                        out.knockbackFound++;
                    }
                    if (predictor.judged()) {
                        out.judged++;
                        int feet = w.state(PlayerPhysics.floor(c.x), PlayerPhysics.floor(c.y), PlayerPhysics.floor(c.z))
                                >>> 4;
                        int under = w.state(PlayerPhysics.floor(c.x), PlayerPhysics.floor(c.y) - 1,
                                PlayerPhysics.floor(c.z)) >>> 4;
                        if (feet == 65 || feet == 106) {
                            out.climbJudged++;
                        }
                        if (feet == 88 && c.onGround) {
                            out.soulJudged++;
                        }
                        if ((feet == 78 || under == 78) && c.onGround) {
                            out.snowJudged++;
                        }
                        if (touchesThin(w, c)) {
                            out.thinJudged++;
                        }
                        if (touchesShaped(w, c)) {
                            out.shapedJudged++;
                        }
                        if (predictor.strict()) {
                            out.strict++;
                        }
                        if (predictor.offset() > predictor.tolerance()) {
                            out.failed++;
                            if (out.firstFail == null) {
                                out.firstFail = "tick " + i + " " + predictor.missKind(t) + " off "
                                        + predictor.offset() + " tolerance " + predictor.tolerance();
                            }
                        }
                    }
                });
        out.ticks = counts.ticks;
        out.packets = counts.packets;
        out.idle = counts.idle;
        out.knockbacks = counts.knockbacks;
        return out;
    }

    @Test
    void legitClientOfEveryReleaseIsExplained() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                long judged = 0;
                long strict = 0;
                long idle = 0;
                long ticks = 0;
                long ghosts = 0;
                for (long seed = 1; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, 2500, Cheat.NONE, tickEnd);
                    assertEquals(0, o.failed, Protocols.name(protocol) + (tickEnd ? " tick end" : "") + " seed "
                            + seed + ": " + o.firstFail);
                    assertEquals(0, o.knockbackFound, Protocols.name(protocol) + " knockback share, seed " + seed);
                    judged += o.judged;
                    strict += o.strict;
                    idle += o.idle;
                    ticks += o.ticks;
                    ghosts += o.ghostStarts;
                }
                System.out.printf("1.9+ legit %-14s%s: ticks %d, idle %d, judged %d, strict %d, after idle %d%n",
                        Protocols.name(protocol), tickEnd ? " tick end" : "", ticks, idle, judged, strict, ghosts);
                assertTrue(strict > ticks / 4, Protocols.name(protocol) + " strict " + strict);
            }
        }
    }

    @Test
    void aSprintHitInASkippedTickIsExplained() {
        for (int protocol : RELEASES) {
            long ghosts = 0;
            long failed = 0;
            for (long seed = 11; seed <= 20; seed++) {
                Outcome o = run(protocol, seed, 2500, Cheat.NONE, false, ModernClientSimulation.HIT_TAPS, 0);
                failed += o.failed;
                ghosts += o.ghostStarts;
            }
            // Without the hit in the skipped tick 1.9 fails 10 times here. One is still open: seed 11-20, 1.15.2, a run
            // of two inputs in the skipped ticks (one input per run is searched).
            assertTrue(failed <= 1, Protocols.name(protocol) + " failed " + failed + " after " + ghosts + " idle runs");
        }
    }

    @Test
    void aSidewaysMoveNearZeroIsNoWall() {
        // Entity.move of 1.14.4 and 1.16.5: horizontalCollision = !Mth.equal(...) per axis, 1.0E-5F.
        for (int protocol : new int[] {Protocols.V1_14, 578, 754, Protocols.V1_18_2, 769}) {
            ModernBlocks w = new ModernBlocks().of(new ModernClientSimulation.Arena(1, 0), protocol, 0);
            for (int trig = 0; trig < 3; trig++) {
                PlayerPhysics p = new PlayerPhysics();
                p.trig = trig;
                p.x = 12.0D;
                p.y = 1.0D;
                p.z = 12.0D;
                p.onGround = true;
                p.sprinting = true;
                p.moveSpeed = (float) (0.1D * 1.3D);
                p.yaw = 180.0F;
                for (int i = 0; i < 4; i++) {
                    double z = p.z;
                    p.tick(w, 1, 0, false, false);
                    assertTrue(p.z < z, Protocols.name(protocol));
                    assertFalse(p.collidedHorizontally, Protocols.name(protocol) + " trig " + trig + " tick " + i);
                }
            }
        }
    }

    @Test
    void refusedKnockbackAndSpeedAreSeen() {
        for (int protocol : new int[] {340, Protocols.V1_14, Protocols.V1_18_2, Protocols.V1_21, Protocols.V1_21_5}) {
            for (Cheat c : new Cheat[] {Cheat.KB_IGNORE, Cheat.KB_SCALE, Cheat.SPEED_TINY, Cheat.AIR_ACCEL}) {
                long failed = 0;
                long found = 0;
                long knockbacks = 0;
                for (long seed = 1; seed <= 4; seed++) {
                    Outcome o = run(protocol, seed, 2500, c, false);
                    failed += o.failed;
                    found += o.knockbackFound;
                    knockbacks += o.knockbacks;
                }
                System.out.printf("1.9+ %-14s %-10s: PredictionA failed %d, shares found for %d of %d knockbacks%n",
                        Protocols.name(protocol), c, failed, found, knockbacks);
                assertTrue(failed > 10, Protocols.name(protocol) + " " + c + " failed " + failed);
                if (c == Cheat.KB_SCALE) {
                    assertTrue(found > knockbacks / 8, Protocols.name(protocol) + " knockback shares " + found);
                }
            }
        }
    }

    @Test
    void legitClientOnLaddersSnowAndSoulSandIsExplained() {
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                Outcome sum = new Outcome();
                for (long seed = 1; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, 2500, Cheat.NONE, tickEnd, true);
                    assertEquals(0, o.failed, Protocols.name(protocol) + (tickEnd ? " tick end" : "") + " seed "
                            + seed + ": " + o.firstFail);
                    assertEquals(0, o.knockbackFound, Protocols.name(protocol) + " knockback share, seed " + seed);
                    sum.ticks += o.ticks;
                    sum.judged += o.judged;
                    sum.strict += o.strict;
                    sum.climbJudged += o.climbJudged;
                    sum.soulJudged += o.soulJudged;
                    sum.snowJudged += o.snowJudged;
                }
                System.out.printf("1.9+ surfaces %-14s%s: ticks %d, judged %d, strict %d, climbing %d, soul sand %d,"
                        + " snow %d%n", Protocols.name(protocol), tickEnd ? " tick end" : "", sum.ticks, sum.judged,
                        sum.strict, sum.climbJudged, sum.soulJudged, sum.snowJudged);
                assertTrue(sum.climbJudged > 200, Protocols.name(protocol) + " climbing judged " + sum.climbJudged);
                // The random walk crosses the soul sand less on 1.13+ since its stairs are walls there too (before
                // they were not known, and the simulated client walked through them).
                assertTrue(sum.soulJudged > 60, Protocols.name(protocol) + " soul sand judged " + sum.soulJudged);
                assertTrue(sum.snowJudged > 30, Protocols.name(protocol) + " snow judged " + sum.snowJudged);
            }
        }
    }

    /** The player's box, grown by 0.05, reaches a cell with a fence, wall, pane or iron bars. */
    static boolean touchesThin(ModernBlocks w, PlayerPhysics c) {
        double m = PlayerPhysics.HALF_WIDTH + 0.05;
        for (int x = PlayerPhysics.floor(c.x - m); x <= PlayerPhysics.floor(c.x + m); x++) {
            for (int z = PlayerPhysics.floor(c.z - m); z <= PlayerPhysics.floor(c.z + m); z++) {
                for (int y = PlayerPhysics.floor(c.y) - 1; y <= PlayerPhysics.floor(c.y + 1.8); y++) {
                    int id = w.state(x, y, z) >>> 4;
                    if (id == 85 || id == 113 || (id >= 188 && id <= 192) || id == 139 || id == 101 || id == 102
                            || id == 160) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** The player's box, grown by 0.05, reaches a cell with stairs, a chest, door, trapdoor or farmland. */
    static boolean touchesShaped(ModernBlocks w, PlayerPhysics c) {
        double m = PlayerPhysics.HALF_WIDTH + 0.05;
        for (int x = PlayerPhysics.floor(c.x - m); x <= PlayerPhysics.floor(c.x + m); x++) {
            for (int z = PlayerPhysics.floor(c.z - m); z <= PlayerPhysics.floor(c.z + m); z++) {
                for (int y = PlayerPhysics.floor(c.y) - 1; y <= PlayerPhysics.floor(c.y + 1.8); y++) {
                    int id = w.state(x, y, z) >>> 4;
                    if (id == 53 || id == 67 || id == 108 || id == 134 || id == 54 || id == 146 || id == 130
                            || id == 64 || id == 71 || id == 193 || id == 96 || id == 167 || id == 60) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static final int VIA = ModernBlocks.VIA_JOINS | ModernBlocks.VIA_VINES;

    @Test
    void legitClientAmongStairsChestsDoorsAndTrapdoorsIsExplained() {
        for (int protocol : RELEASES) {
            for (int via : new int[] {VIA, 0}) {
                Outcome sum = new Outcome();
                for (long seed = 1; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, 2500, Cheat.NONE, false, ModernClientSimulation.SHAPES, via);
                    assertEquals(0, o.failed, Protocols.name(protocol) + (via == 0 ? " joins unknown" : "")
                            + " seed " + seed + ": " + o.firstFail);
                    assertEquals(0, o.knockbackFound, Protocols.name(protocol) + " knockback share, seed " + seed);
                    sum.ticks += o.ticks;
                    sum.judged += o.judged;
                    sum.shapedJudged += o.shapedJudged;
                }
                System.out.printf("1.9+ shapes %-14s%s: ticks %d, judged %d, at stairs, chests, doors, trapdoors %d%n",
                        Protocols.name(protocol), via == 0 ? " (ViaVersion unknown)" : "", sum.ticks, sum.judged,
                        sum.shapedJudged);
                assertTrue(sum.shapedJudged > 300, Protocols.name(protocol) + " judged at shapes " + sum.shapedJudged);
            }
        }
    }

    @Test
    void walkingThroughChestsDoorsAndTrapdoorsIsSeen() {
        for (int protocol : new int[] {Protocols.V1_9, 340, Protocols.V1_13, Protocols.V1_16_2, Protocols.V1_21_5}) {
            long failed = 0;
            for (long seed = 1; seed <= 4; seed++) {
                failed += run(protocol, seed, 2500, Cheat.SHAPE_PHASE, false, ModernClientSimulation.SHAPES, VIA)
                        .failed;
            }
            System.out.printf("1.9+ %-14s SHAPE_PHASE: PredictionA failed %d%n", Protocols.name(protocol), failed);
            assertTrue(failed > 10, Protocols.name(protocol) + " SHAPE_PHASE failed " + failed);
        }
    }

    @Test
    void legitClientAmongFencesWallsAndPanesIsExplained() {
        for (int protocol : RELEASES) {
            for (int via : new int[] {VIA, 0}) {
                Outcome sum = new Outcome();
                for (long seed = 1; seed <= 8; seed++) {
                    Outcome o = run(protocol, seed, 2500, Cheat.NONE, false,
                            ModernClientSimulation.JOINS | ModernClientSimulation.SURFACES, via);
                    assertEquals(0, o.failed, Protocols.name(protocol) + (via == 0 ? " joins unknown" : "")
                            + " seed " + seed + ": " + o.firstFail);
                    assertEquals(0, o.knockbackFound, Protocols.name(protocol) + " knockback share, seed " + seed);
                    sum.ticks += o.ticks;
                    sum.judged += o.judged;
                    sum.thinJudged += o.thinJudged;
                }
                System.out.printf("1.9+ joins %-14s%s: ticks %d, judged %d, at fences, walls, panes %d%n",
                        Protocols.name(protocol), via == 0 ? " (ViaVersion unknown)" : "", sum.ticks, sum.judged,
                        sum.thinJudged);
                if (via != 0 || protocol < Protocols.V1_13) {
                    assertTrue(sum.thinJudged > 300, Protocols.name(protocol) + " judged at joins " + sum.thinJudged);
                }
            }
        }
    }

    @Test
    void walkingThroughFencesWallsAndPanesIsSeen() {
        for (int protocol : new int[] {Protocols.V1_9, 340, Protocols.V1_13, Protocols.V1_16_2, Protocols.V1_21_5}) {
            long failed = 0;
            for (long seed = 1; seed <= 4; seed++) {
                failed += run(protocol, seed, 2500, Cheat.THIN_PHASE, false, ModernClientSimulation.JOINS, VIA).failed;
            }
            System.out.printf("1.9+ %-14s THIN_PHASE: PredictionA failed %d%n", Protocols.name(protocol), failed);
            assertTrue(failed > 10, Protocols.name(protocol) + " THIN_PHASE failed " + failed);
        }
    }

    @Test
    void fastClimbAndSoulSandSpeedAreSeen() {
        for (int protocol : new int[] {340, Protocols.V1_14, 578, Protocols.V1_20_5, Protocols.V1_21_5}) {
            for (Cheat c : new Cheat[] {Cheat.FAST_CLIMB, Cheat.SOUL_SAND_SPEED}) {
                long failed = 0;
                for (long seed = 1; seed <= 4; seed++) {
                    failed += run(protocol, seed, 2500, c, false, true).failed;
                }
                System.out.printf("1.9+ %-14s %-15s: PredictionA failed %d%n", Protocols.name(protocol), c, failed);
                assertTrue(failed > 10, Protocols.name(protocol) + " " + c + " failed " + failed);
            }
        }
    }

    /** The JMH {@code ModernMovementBench} replays copied packets: they must be judged as the live ones. */
    @Test
    void copiedPacketsAreJudgedAlike() {
        for (int protocol : new int[] {340, Protocols.V1_21}) {
            for (Cheat cheat : new Cheat[] {Cheat.NONE, Cheat.SPEED_TINY}) {
                Outcome live = run(protocol, 3, 2500, cheat, false);
                List<MovementPredictor.Tick> ticks = new ArrayList<>();
                List<ModernBlocks> worlds = new ArrayList<>();
                ModernClientSimulation.run(protocol, 3, 2500, cheat, false, (i, t, w, c) -> {
                    ticks.add(ModernClientSimulation.copy(t));
                    worlds.add(w);
                });
                MovementPredictor predictor = new MovementPredictor();
                long judged = 0;
                long failed = 0;
                for (int i = 0; i < ticks.size(); i++) {
                    predictor.tick(worlds.get(i), ticks.get(i));
                    if (predictor.judged()) {
                        judged++;
                        if (predictor.offset() > predictor.tolerance()) {
                            failed++;
                        }
                    }
                }
                assertEquals(live.judged, judged, Protocols.name(protocol) + " " + cheat);
                assertEquals(live.failed, failed, Protocols.name(protocol) + " " + cheat);
            }
        }
    }

    @Test
    void blocksTheBranchesDoNotModelAreUnknown() {
        for (int id : new int[] {8, 9, 10, 11, 30}) {
            assertEquals(id << 4, ModernBlocks.map(id << 4, 340));
            assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(id << 4, Protocols.V1_13));
            assertEquals(id << 4, ModernBlocks.map(id << 4, Protocols.V1_14));
        }
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(51 << 4, 340));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(107 << 4, Protocols.V1_14));
        assertEquals(165 << 4, ModernBlocks.map(165 << 4, Protocols.V1_13));
        assertEquals(53 << 4 | 2, ModernBlocks.map(53 << 4 | 2, Protocols.V1_13));
        assertEquals(53 << 4 | 2, ModernBlocks.map(53 << 4 | 2, 340));
        assertEquals(44 << 4 | 8, ModernBlocks.map(44 << 4 | 8, Protocols.V1_21_5));
        assertEquals(1 << 4, ModernBlocks.map(1 << 4, Protocols.V1_21_5));
        assertEquals(0, ModernBlocks.map(0, Protocols.V1_21_5));
        assertEquals(79 << 4, ModernBlocks.map(79 << 4, Protocols.V1_21_5));
    }

    @Test
    void releaseFacts() {
        // LivingEntity.getFrictionInfluencedSpeed on plain ground: 0.21600002F / 0.6F^3 (1.14+).
        assertEquals(0.21600002F / (0.6F * 0.6F * 0.6F), Protocols.groundAcceleration(Protocols.V1_14, 0.6F));
        float f4 = 0.6F * 0.91F;
        assertEquals(0.16277136F / (f4 * f4 * f4), Protocols.groundAcceleration(340, 0.6F));
        assertEquals(0.025999999F, Protocols.airSpeed(Protocols.V1_21, true, false));
        assertEquals(0.02F, Protocols.airSpeed(340, true, false));
        assertEquals(0.02F + 0.006F, Protocols.airSpeed(Protocols.V1_18_2, false, true));
        // A jump from a rising motion keeps it from 1.21.2 (LivingEntity.jumpFromGround: max(power, y)).
        Arena flat = new Arena(0);
        for (int protocol : new int[] {Protocols.V1_21, Protocols.V1_21_2}) {
            PlayerPhysics p = new PlayerPhysics();
            p.x = 12.0;
            p.y = 1.0;
            p.z = 12.0;
            p.onGround = true;
            p.motionY = 0.5;
            p.tick(new ModernBlocks().of(flat, protocol), 0, 0, true, false);
            double expected = protocol >= Protocols.V1_21_2 ? (0.5 - 0.08) * 0.9800000190734863D
                    : ((double) 0.42F - 0.08) * 0.9800000190734863D;
            assertEquals(expected, p.motionY, 1.0E-9, Protocols.name(protocol));
        }
    }

    /**
     * Facing along an axis the sideways part of the input is about 1E-17: the 1.14+ collision clips a move under
     * 1.0E-7 to 0, which is no wall ({@code horizontalCollision} is {@code Mth.equal}). As a wall it stopped the sprint
     * of a client on flat ground (WTapC, live bot on 1.16.5).
     */
    @Test
    void walkingAlongAnAxisOnFlatGroundIsNoWall() {
        Arena flat = new Arena(0);
        for (int protocol : new int[] {Protocols.V1_14, Protocols.V1_16_2, 754, Protocols.V1_18_2, Protocols.V1_21_5}) {
            PlayerPhysics c = new PlayerPhysics();
            BlockStates world = new ModernBlocks().of(flat, protocol);
            c.x = 12.0D;
            c.y = 1.0D;
            c.z = 12.0D;
            c.onGround = true;
            c.yaw = 90.003F; // the sine table's step at 180 degrees: sin(PI) = 1.2E-16
            c.moveSpeed = 0.13F;
            c.sprinting = true;
            for (int i = 0; i < 15; i++) {
                c.tick(world, 1, 0, false, false);
                assertFalse(c.collidedHorizontally, Protocols.name(protocol) + " tick " + i + " x " + c.x + " z " + c.z);
            }
            assertTrue(c.x < 9.0D, Protocols.name(protocol) + " x " + c.x);
        }
    }
}
