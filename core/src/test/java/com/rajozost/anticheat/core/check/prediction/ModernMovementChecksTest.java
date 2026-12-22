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
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.sim.ModernClientSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwordBlocking;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movement checks with a version branch (GroundSpoofA/B, JumpA, SprintA-C, PhaseA-D, SpeedA-C, FlyA/B, StepA/B, WTapC),
 * PredictionA, Velocity and NoSlow on 1.9+ clients end to end: a client of each release ({@link ModernMovementSimulation}: its sprint, sneak, jump and sending rules, skipped idle
 * ticks, ping and jitter, knockback and hunger) through {@link PlayerContext} into each check's queue and drain.
 * A legit client of every release fails none of them; each cheat is flagged on every release.
 */
class ModernMovementChecksTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, 404, 498, 754, Protocols.V1_18, Protocols.V1_18_2, 763,
        Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11};
    /** One release per rule a surface depends on: soul sand and friction 1.15 and 1.20, the step 1.14 and 1.21. */
    static final int[] SURFACE_RELEASES = {Protocols.V1_9, 340, 404, 477, 578, 754, Protocols.V1_18_2, 763,
        Protocols.V1_21, Protocols.V1_21_5, Protocols.V1_21_11};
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

    /**
     * The arena's blocks as BukkitMotionView judges them: only air is clear, every other cell may stop or hold, and so
     * may a fence or wall in the layer below (1.5 high).
     */
    private static MotionView motionView(ModernMovementSimulation sim) {
        return new MotionView() {
            private boolean soulSand(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                for (int x = floor(minX); x <= floor(maxX); x++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        for (int y = floor(minY); y <= floor(maxY); y++) {
                            if (sim.arena.state(x, y, z) >>> 4 == 88) {
                                return true;
                            }
                        }
                    }
                }
                return false;
            }

            private boolean air(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
                for (int x = floor(minX); x <= floor(maxX); x++) {
                    for (int z = floor(minZ); z <= floor(maxZ); z++) {
                        int below = sim.arena.state(x, floor(minY) - 1, z) >>> 4;
                        if (below == 85 || below == 113 || below == 139 || below >= 188 && below <= 192) {
                            return false;
                        }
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
                return !soulSand(a, b, c, d, e, f); // no liquid or cobweb in the arena
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return sim.arena.state(floor(x), floor(y) - 1, floor(z)) >>> 4 != 79;
            }

            @Override
            public boolean soulSandUnder(double x, double y, double z, long acked) {
                double by = y - 0.5000001D;
                return soulSand(x - 0.33D, by, z - 0.33D, x + 0.33D, by, z + 0.33D);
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
        return run(protocol, seed, cheat, tickEnd, 0, 0, tweak);
    }

    static Outcome run(int protocol, long seed, Cheat cheat, boolean tickEnd, int features, int via,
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
        prediction.setVia(via);
        prediction.setMoveOwner(phase);
        SpeedChecks speed = new SpeedChecks(() -> cfg, sink);
        FlyChecks fly = new FlyChecks(() -> cfg, sink);
        VelocityChecks velocity = new VelocityChecks(() -> cfg, sink);
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
        ctx.addListeners(speed);
        ctx.addListeners(fly);
        ctx.addListeners(velocity);
        ctx.addListeners(noSlow);
        ctx.addTickListener(phase);
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ModernMovementSimulation sim = new ModernMovementSimulation(protocol, seed, TICKS, cheat, tickEnd,
                features, via, ctx);
        tweak.accept(sim);
        // As WallService: Phase first (full cubes through WallA's view, every shape through the world), then PredictionA.
        // Farmland, whose ray box is lower, is no wall in BukkitBlockView.
        BlockView view = (x, y, z, acked) -> {
            int id = sim.arena.state(x, y, z) >>> 4;
            return id != 60 && BlockShapes.fullCube(id);
        };
        MotionView motion = motionView(sim);
        ctx.addTickListener((p, nanos) -> {
            speed.drain(motion);
            fly.drain(motion);
            velocity.drain(motion);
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
        // 1.14-1.18.1 are judged on some four ticks of a run only, and fail a third of them: up to four runs.
        expect(Cheat.SNEAK_SPRINT, CheckType.SPRINT_C, 4, sim -> { });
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
    void noStopResetIsWTapC() {
        expect(Cheat.NO_STOP, CheckType.WTAP_C);
    }

    @Test
    void noJumpDelayIsJumpA() {
        expect(Cheat.NO_JUMP_DELAY, CheckType.JUMP_A, sim -> sim.ceilingAll = true);
    }

    private static void expect(Cheat cheat, CheckType type) {
        expect(cheat, type, sim -> { });
    }

    static void expect(Cheat cheat, CheckType type, Consumer<ModernMovementSimulation> tweak) {
        expect(cheat, type, 2, tweak);
    }

    /** Flagged on every release, in the first two runs or else in one of the first {@code seeds}. */
    private static void expect(Cheat cheat, CheckType type, int seeds, Consumer<ModernMovementSimulation> tweak) {
        List<String> missed = new ArrayList<>();
        for (int protocol : RELEASES) {
            int flags = 0;
            // Two seeds, more only where the client found no chance to cheat in them (few edges for FAST_FALL).
            long cheated = 0;
            for (long seed = 1; seed <= 2 || flags == 0 && seed <= seeds || cheated == 0 && seed <= 8; seed++) {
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
