package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation;
import com.rajozost.anticheat.core.sim.ModernMovementSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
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
 * PredictionA's movement checks with a version branch (GroundSpoofA/B, JumpA, SprintA-C) on 1.9+ clients end to end:
 * a client of each release ({@link ModernMovementSimulation}: its sprint, sneak, jump and sending rules, skipped idle
 * ticks, ping and jitter, knockback and hunger) through {@link PlayerContext} into PredictionChecks' queue and drain.
 * A legit client of every release fails none of them (PredictionA and VelocityD have their own tests); each cheat is
 * flagged on every release.
 */
class ModernMovementChecksTest {

    static final int[] RELEASES = {Protocols.V1_9, 340, 404, 498, 754, Protocols.V1_18, Protocols.V1_18_2, 763,
        Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_4, Protocols.V1_21_5, Protocols.V1_21_11};
    static final int TICKS = 6000;

    static final class Outcome {
        final Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        final List<String> details = new ArrayList<>();
        ModernMovementSimulation sim;
        PredictionChecks prediction;

        int flags(CheckType type) {
            return flags.getOrDefault(type, 0);
        }
    }

    /** The checks this engine judges 1.9+ clients with besides PredictionA and VelocityD (their own tests). */
    static final EnumSet<CheckType> MOVEMENT = EnumSet.of(CheckType.GROUNDSPOOF_A, CheckType.GROUNDSPOOF_B,
            CheckType.JUMP_A, CheckType.SPRINT_A, CheckType.SPRINT_B, CheckType.SPRINT_C, CheckType.FASTLADDER_A,
            CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C, CheckType.PHASE_D);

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
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        PhaseChecks phase = new PhaseChecks(() -> cfg, sink);
        prediction.setMoveOwner(phase);
        PlayerContext ctx = new PlayerContext(new UUID(protocol, seed), "sim");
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
        ctx.addTickListener((p, nanos) -> {
            phase.drain(view, sim.arena, false);
            prediction.drain(sim.arena);
        });
        sim.run();
        out.sim = sim;
        out.prediction = prediction;
        System.out.println(String.format("MODERN %-13s %3d%s seed %d ticks %d packets %d idle %d sprint %d crouched "
                        + "sprint %d wall stops %d minor keeps %d jumps %d kb %d hungry %d cheat %d judged %d strict %d "
                        + "ground %d sprintC %d short jumps %d longest run %d flags %s %s", cheat, protocol, tickEnd ? "+end" : "", seed, sim.ticks,
                sim.packets, sim.idle, sim.sprintTicks, sim.crouchedSprintTicks, sim.wallStops, sim.minorWallKeeps,
                sim.jumps, sim.knockbacks, sim.hungryTicks, sim.cheatTicks, prediction.judged(), prediction.strict(),
                prediction.groundJudged(), prediction.sprintCJudged(), prediction.shortJumps(),
                prediction.longestJumpStreak(), out.flags, out.details));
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
                    if (o.flags.keySet().stream().anyMatch(MOVEMENT::contains)) {
                        failures.add(protocol + (tickEnd ? "+end" : "") + " seed " + seed + " " + o.flags + " "
                                + o.details);
                    }
                }
            }
        }
        assertTrue(failures.isEmpty(), String.join("\n", failures));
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
            for (long seed = 1; seed <= 2; seed++) {
                flags += run(protocol, seed, cheat, false, tweak).flags(type);
            }
            if (flags == 0) {
                missed.add(Integer.toString(protocol));
            }
        }
        assertTrue(missed.isEmpty(), cheat + " not flagged as " + type + " on " + missed);
    }
}
