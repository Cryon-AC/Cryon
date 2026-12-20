package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.sim.MovementSimulation;
import com.rajozost.anticheat.core.sim.MovementSimulation.Cheat;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The movement checks end to end on a simulated 1.8.9 client ({@link MovementSimulation}): the packets go through
 * {@link PlayerContext} into PredictionA's queue and drain and the timer checks as on a server. A legit client fails nothing; each cheat is
 * flagged by the check meant for it.
 */
class MovementSimulationTest {

    private static final int TICKS = 6_000;

    @Test
    void legitFailsNothing() {
        for (long seed = 1; seed <= 16; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE);
            assertTrue(flags.isEmpty(), "legit seed " + seed + " flagged " + flags);
        }
    }

    @Test
    void walkingWithoutFightsIsNoMoveFix() {
        // Seed 133 switched W+strafe to W while turning toward the walk often enough for 9 of 16 fitting key changes.
        Map<CheckType, Integer> flags = run(133, Cheat.NONE);
        assertTrue(!flags.containsKey(CheckType.KILLAURA_H), "seed 133 flagged " + flags);
    }

    @Test
    void cheatsAreFlagged() {
        expect(Cheat.SPEED, CheckType.PREDICTION_A);
        expect(Cheat.FLY, CheckType.PREDICTION_A);
        expect(Cheat.STEP, CheckType.PREDICTION_A);
        expect(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
        expect(Cheat.INVMOVE, CheckType.INVENTORY_WALK_C);
        expect(Cheat.OMNI_SPRINT, CheckType.SPRINT_A);
        expect(Cheat.HIGHJUMP, CheckType.PREDICTION_A);
        expect(Cheat.SPIDER, CheckType.PREDICTION_A);
        expect(Cheat.JESUS, CheckType.PREDICTION_A);
        expect(Cheat.VELOCITY, CheckType.VELOCITY_D);
        expect(Cheat.TIMER, CheckType.TIMER_A);
        expect(Cheat.NOSLOW, CheckType.NOSLOW_B);
        expect(Cheat.TIMER_SLOW, CheckType.TIMER_C);
        expect(Cheat.NOWEB, CheckType.PREDICTION_A);
        expect(Cheat.GLIDE, CheckType.PREDICTION_A);
        expect(Cheat.AIRJUMP, CheckType.PREDICTION_A);
        expect(Cheat.PHASE, CheckType.PREDICTION_A);
        expect(Cheat.FASTLADDER, CheckType.PREDICTION_A);
        expect(Cheat.NO_STOP, CheckType.WTAP_C);
    }

    /**
     * Sprint while sneaking (red team 2026-12-20): the client keeps reporting the sprint while it sneaks and moves at
     * sprint speed with the sneak's 0.3 input. PredictionA tried the reported sprint, and SprintA skips sneaking ticks, so
     * every movement check passed it; SprintC proves no input at walk speed ends there.
     */
    @Test
    void sprintWhileSneakingIsSprintC() {
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> sim.sneakSprint = 1.0D);
            seen += flags.getOrDefault(CheckType.SPRINT_C, 0);
            assertTrue(!flags.containsKey(CheckType.PREDICTION_A), "seed " + seed + " " + flags);
        }
        assertTrue(seen > 0, "sprint while sneaking not flagged by SprintC");
    }

    /**
     * The same, with the sprint reported on and off every tick and the modifier kept (each change's S20 echo leaves
     * the modifier open to either value for a moment): PredictionA and SprintC still see it.
     */
    @Test
    void sprintToggledWhileSneakingIsCaught() {
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, false, sim -> sim.sneakSprintToggle = true);
            int seen = flags.getOrDefault(CheckType.SPRINT_C, 0) + flags.getOrDefault(CheckType.PREDICTION_A, 0);
            assertTrue(seen > 0, "seed " + seed + " toggled sprint while sneaking not flagged: " + flags);
        }
    }

    /**
     * Phase after a stop against a wall: pressed into it the client leaves its positions out (under 0.03), and the
     * first position after them went through the wall. Before 2026-12-20 a tick a block clipped while the start was
     * only known to within the slack was not judged at all, so the clip passed; now no start within the slack goes
     * farther along the ground than the longest move any input wanted.
     */
    @Test
    void phaseAfterAStopIsFlagged() {
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            seen += run(seed, Cheat.NONE, false, sim -> {
                sim.burstWall = true;
                sim.burst = 1.2;
            }).getOrDefault(CheckType.PREDICTION_A, 0);
        }
        assertTrue(seen > 0, "phase after a stop not flagged");
    }

    /**
     * A lobby with a double-jump plugin (flight allowed on the ground, every double jump cancelled and launched): the
     * checks on PredictionA's prediction judge there as everywhere (before 2026-12-17 VelocityD, SprintA/B and
     * GroundSpoofA/B skipped every tick the server allowed flight and 5 s after).
     */
    @Test
    void doubleJumpHub() {
        for (long seed = 1; seed <= 8; seed++) {
            Map<CheckType, Integer> flags = run(seed, Cheat.NONE, true);
            assertTrue(flags.isEmpty(), "legit hub seed " + seed + " flagged " + flags);
        }
        expectHub(Cheat.NOFALL, CheckType.GROUNDSPOOF_A);
        expectHub(Cheat.VELOCITY, CheckType.VELOCITY_D);
        expectHub(Cheat.OMNI_SPRINT, CheckType.SPRINT_A);
        expectHub(Cheat.HUNGRY_SPRINT, CheckType.SPRINT_A);
        expectHub(Cheat.SPEED, CheckType.PREDICTION_A);
    }

    private static void expectHub(Cheat cheat, CheckType type) {
        int seen = 0;
        for (long seed = 12; seed <= 14; seed += 2) {
            seen += run(seed, cheat, true).getOrDefault(type, 0);
        }
        assertTrue(seen > 0, cheat + " in the hub not flagged by " + type);
    }

    private static void expect(Cheat cheat, CheckType type) {
        // Three walks: a cheat for one place (the ladder, the pool) needs the walk to get there.
        int seen = 0;
        for (long seed = 11; seed <= 13; seed++) {
            Map<CheckType, Integer> flags = run(seed, cheat);
            seen += flags.getOrDefault(type, 0);
            if (cheat == Cheat.TIMER || cheat == Cheat.TIMER_SLOW) {
                // A timer moves like a legit client, tick for tick: the movement checks have nothing to see.
                assertTrue(!flags.containsKey(CheckType.PREDICTION_A) && !flags.containsKey(CheckType.VELOCITY_D),
                        cheat + " seed " + seed + " " + flags);
            }
        }
        assertTrue(seen > 0, cheat + " not flagged by " + type);
    }

    static Map<CheckType, Integer> run(long seed, Cheat cheat) {
        return run(seed, cheat, false);
    }

    static Map<CheckType, Integer> run(long seed, Cheat cheat, boolean hub) {
        return run(seed, cheat, hub, sim -> { });
    }

    static Map<CheckType, Integer> run(long seed, Cheat cheat, boolean hub,
                                       java.util.function.Consumer<MovementSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Map<CheckType, Integer> flags = new EnumMap<>(CheckType.class);
        List<String> details = new ArrayList<>();
        ViolationSink sink = v -> {
            flags.merge(v.check, 1, Integer::sum);
            if (details.size() < 4) {
                details.add(v.check + " " + v.detail);
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        // Odd seeds: the boots known, as on a server (no Depth Strider); even ones: not known, as in a trace.
        TraceWorld world = new TraceWorld();
        world.depthStrider = seed % 2 == 1 ? 0 : -1;
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addTickListener(new TimerChecks(() -> cfg, sink));
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        MovementSimulation sim = new MovementSimulation(seed, TICKS, cheat, hub, new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                world.block(x, y, z, state);
            }
        }));
        tweak.accept(sim);
        sim.run();
        System.out.println(String.format((hub ? "HUB " + sim.doubleJumps + " jumps " + sim.flyingTicks + " flying "
                + sim.allowedSprintTicks + " allowed sprint " : "") + "SIM %-12s seed %3d water %4d ladder %4d block %4d tp %2d judged %6d strict %6d failed %4d kb %4d/%3d noslow %4d ladder judged %4d max %.6f flags %s %s", cheat, seed,
                sim.waterTicks, sim.ladderTicks, sim.usingTicks, sim.teleports, prediction.judged(), prediction.strict(), prediction.failures(), prediction.knockbackJudged(),
                prediction.knockbackFailures(), prediction.noSlowJudged(), prediction.ladderJudged(), prediction.ladderMaxPassed(),
                flags, details));
        return flags;
    }
}
