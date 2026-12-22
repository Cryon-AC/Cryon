package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movement checks with a version branch (GroundSpoofA/B, JumpA, SprintA-C, PhaseA-D, SpeedA-C, FlyA/B, StepA/B) on
 * 1.9+ clients end to end:
 * a client of each release ({@link ModernMovementSimulation}: its sprint, sneak, jump and sending rules, skipped idle
 * ticks, ping and jitter, knockback and hunger) through {@link PlayerContext} into each check's queue and drain.
 * A legit client of every release fails none of them (PredictionA and VelocityD have their own tests); each cheat is
 * flagged on every release.
 */
class ModernMovementChecksTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, 404, 498, 754, Protocols.V1_18, Protocols.V1_18_2, 763,
        Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11};
    static final int TICKS = 6000;
    /** ViaVersion on the server with its sword blocks (SwordBlocking), as the simulated clients block. */
    static final int VIA = SwordBlocking.SHIELD_PATCH | SwordBlocking.SWORD_ITEM;

    static final class Outcome {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();
        ModernMovementSimulation sim;
        PredictionChecks prediction;
        SpeedChecks speed;
        FlyChecks fly;
        NoSlowChecks noSlow;

        int flags(CheckType type) {
            return flags.getOrDefault(type, 0);
        }
    }

    /** The checks this engine judges 1.9+ clients with besides PredictionA and VelocityD (their own tests). */
    static final EnumSet<CheckType> MOVEMENT = EnumSet.of(CheckType.GROUNDSPOOF_A, CheckType.GROUNDSPOOF_B,
            CheckType.JUMP_A, CheckType.SPRINT_A, CheckType.SPRINT_B, CheckType.SPRINT_C, CheckType.FASTLADDER_A,
            CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C, CheckType.PHASE_D, CheckType.SPEED_A,
            CheckType.SPEED_B, CheckType.SPEED_C, CheckType.FLY_A, CheckType.FLY_B, CheckType.STEP_A,
            CheckType.STEP_B, CheckType.NOSLOW_A, CheckType.NOSLOW_B);

    /** The arena's blocks as BukkitMotionView judges them: only air is clear, every other cell may stop or hold. */
    private static MotionView motionView(ModernMovementSimulation sim) {
        return new MotionView() {
            private boolean air(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                for (int x = floor(minX); x <= floor(maxX); x++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        for (int y = floor(minY); y <= floor(maxY); y++) {
                            if (sim.arena.state(x, y, z) != 0) {
                                return false;
                            }
                        }
                    }
                }
                return true;
            }

            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return air(a, b, c, d, e, f);
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return true; // no liquid, soul sand or cobweb in the arena
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return sim.arena.state(floor(x), floor(y) - 1, floor(z)) >>> 4 != 79;
            }

            @Override
            public boolean stuck(double x, double y, double z, long acked) {
                int by = floor(y + 0.5D);
                for (int i = 0; i < 4; i++) {
                    int bx = floor(x + ((i & 1) == 0 ? -0.21D : 0.21D));
                    int bz = floor(z + ((i & 2) == 0 ? -0.21D : 0.21D));
                    if (sim.arena.state(bx, by, bz) != 0 || sim.arena.state(bx, by + 1, bz) != 0) {
                        return true;
                    }
                }
                return false;
            }

            @Override
            public boolean unsupported(double a, double c, double d, double f, double minFeet, double maxFeet,
                                       long acked) {
                return air(a, floor(minFeet) - 1, c, d, maxFeet, f);
            }
        };
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    static Outcome run(int protocol, long seed, Cheat cheat, boolean tickEnd,
                       Consumer<ModernMovementSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Outcome out = new Outcome();
        ViolationSink sink = v -> {
            out.flags.merge(v.check, 1, Integer::sum);
            if (out.details.size() < 4) {
                out.details.add(v.check + " " + v.detail);
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink, VIA);
        NoSlowChecks noSlow = new NoSlowChecks(() -> cfg, sink, VIA);
        PhaseChecks phase = new PhaseChecks(() -> cfg, sink);
        prediction.setMoveOwner(phase);
        SpeedChecks speed = new SpeedChecks(() -> cfg, sink);
        FlyChecks fly = new FlyChecks(() -> cfg, sink);
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ctx.addListeners(speed);
        ctx.addListeners(fly);
        ctx.addListeners(noSlow);
        ctx.addTickListener(phase);
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, TICKS, cheat, tickEnd, ctx);
        tweak.accept(sim);
        // As WallService: Phase first (full cubes through WallA's view, every shape through the world), then PredictionA.
        BlockView view = (x, y, z, acked) -> BlockShapes.fullCube(sim.arena.state(x, y, z) >>> 4);
        MotionView motion = motionView(sim);
        ctx.addTickListener((p, nanos) -> {
            speed.drain(motion);
            fly.drain(motion);
            noSlow.drain(motion);
            phase.drain(view, sim.arena, false);
            prediction.drain(sim.arena);
        });
        sim.run();
        out.sim = sim;
        out.prediction = prediction;
        out.speed = speed;
        out.fly = fly;
        out.noSlow = noSlow;
        if (sim.itemUse) {
            System.out.println(String.format("MODERN use %s %d seed %d uses %d using %d stops %d starts %d | sure %d raced "
                            + "%d switched %d NoSlowA judged %d max %.4f NoSlowB judged %d max %.4f %s %s", cheat, protocol,
                    seed, sim.uses, sim.usingTicks, sim.flagStops, sim.flagStarts, noSlow.usingTicks(),
                    noSlow.racedUses(), noSlow.switchedTicks(), noSlow.judged(), noSlow.maxExcess(),
                    prediction.noSlowJudged(), prediction.noSlowMax(), out.flags, out.details));
        }
        System.out.println(String.format("MODERN %-13s %3d%s seed %d ticks %d packets %d idle %d sprint %d crouched "
                        + "sprint %d wall stops %d minor keeps %d jumps %d kb %d hungry %d cheat %d judged %d strict %d "
                        + "ground %d sprintC %d short jumps %d longest run %d speed %d/%d/%d fly %d step %d flags %s %s",
                cheat, protocol, tickEnd ? "+end" : "", seed, sim.ticks,
                sim.packets, sim.idle, sim.sprintTicks, sim.crouchedSprintTicks, sim.wallStops, sim.minorWallKeeps,
                sim.jumps, sim.knockbacks, sim.hungryTicks, sim.cheatTicks, prediction.judged(), prediction.strict(),
                prediction.groundJudged(), prediction.sprintCJudged(), prediction.shortJumps(),
                prediction.longestJumpStreak(), speed.judged(), speed.directed(), speed.walked(), fly.judged(),
                fly.stepJudged(), out.flags, out.details));
        return out;
    }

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
                    assertTrue(o.speed.judged() > TICKS / 10, protocol + " speed judged " + o.speed.judged());
                    assertTrue(o.fly.judged() > TICKS / 10, protocol + " fly judged " + o.fly.judged());
                    if (o.flags.keySet().stream().anyMatch(MOVEMENT::contains)) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    /** Bows, food and sword blocks by the keys and by the server's flag byte (ViaVersion's hand state). */
    @Test
    void legitItemUseOfEveryReleaseFailsNothing() {
        List<String> failures = new ArrayList<>();
        for (int protocol : RELEASES) {
            for (boolean tickEnd : new boolean[] {false, true}) {
                if (tickEnd && !Protocols.sendsTickEnd(protocol)) {
                    continue;
                }
                for (long seed = 1; seed <= 4; seed++) {
                    Outcome o = run(protocol, seed, Cheat.NONE, tickEnd, sim -> sim.itemUse = true);
                    assertTrue(o.noSlow.judged() > TICKS / 50, protocol + " NoSlowA judged " + o.noSlow.judged());
                    assertTrue(o.prediction.noSlowJudged() > TICKS / 50,
                            protocol + " NoSlowB judged " + o.prediction.noSlowJudged());
                    if (o.flags.keySet().stream().anyMatch(MOVEMENT::contains)
                            || o.noSlow.failures() + o.prediction.noSlowFailures() > 0) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " NoSlow fails "
                                + o.noSlow.failures() + "/" + o.prediction.noSlowFailures() + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
    }

    @Test
    void noSlowIsNoSlowA() {
        expect(Cheat.NO_SLOW, CheckType.NOSLOW_A, sim -> sim.itemUse = true);
    }

    @Test
    void noSlowIsNoSlowB() {
        expect(Cheat.NO_SLOW, CheckType.NOSLOW_B, sim -> sim.itemUse = true);
    }

    @Test
    void noFallIsGroundSpoofA() {
        expect(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
    }

    @Test
    void noGroundIsGroundSpoofB() {
        expect(Cheat.NO_GROUND, CheckType.GROUNDSPOOF_B);
    }

    @Test
    void omniSprintIsSprintA() {
        expect(Cheat.OMNI_SPRINT, CheckType.SPRINT_A);
    }

    @Test
    void wallSprintIsSprintB() {
        expect(Cheat.WALL_SPRINT, CheckType.SPRINT_B);
    }

    @Test
    void sneakSprintIsSprintC() {
        expect(Cheat.SNEAK_SPRINT, CheckType.SPRINT_C);
    }

    @Test
    void phaseIsPhaseA() {
        expect(Cheat.PHASE, CheckType.PHASE_A);
    }

    @Test
    void speedIsSpeedA() {
        expect(Cheat.SPEED, CheckType.SPEED_A);
    }

    @Test
    void strafeIsSpeedB() {
        expect(Cheat.STRAFE, CheckType.SPEED_B, sim -> sim.holdJump = true);
    }

    @Test
    void silentSprintIsSpeedC() {
        expect(Cheat.SILENT_SPRINT, CheckType.SPEED_C);
    }

    @Test
    void hoverIsFlyA() {
        expect(Cheat.HOVER, CheckType.FLY_A);
    }

    @Test
    void hoverOnGroundIsFlyB() {
        expect(Cheat.AIR_GROUND, CheckType.FLY_B);
    }

    @Test
    void stepIsStepA() {
        expect(Cheat.STEP, CheckType.STEP_A);
    }

    @Test
    void fastFallIsStepB() {
        expect(Cheat.FAST_FALL, CheckType.STEP_B);
    }

    @Test
    void noJumpDelayIsJumpA() {
        expect(Cheat.NO_JUMP_DELAY, CheckType.JUMP_A, sim -> sim.ceilingAll = true);
    }

    private static void expect(Cheat cheat, CheckType type) {
        expect(cheat, type, sim -> { });
    }

    private static void expect(Cheat cheat, CheckType type, Consumer<ModernMovementSimulation> tweak) {
        List<String> missed = new ArrayList<>();
        for (int protocol : RELEASES) {
            int flags = 0;
            // Two seeds, more only where the client found no chance to cheat in them (few edges for FAST_FALL).
            long cheated = 0;
            for (long seed = 1; seed <= 2 || cheated == 0 && seed <= 8; seed++) {
                Outcome o = run(protocol, seed, cheat, false, tweak);
                flags += o.flags(type);
                cheated += o.sim.cheatTicks;
            }
            if (flags == 0) {
                missed.add(Integer.toString(protocol));
            }
        }
        assertTrue(missed.isEmpty(), cheat + " not flagged as " + type + " on " + missed);
    }
}
