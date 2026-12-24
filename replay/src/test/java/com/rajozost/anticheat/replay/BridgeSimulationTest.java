package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.sim.BridgeSimulation;
import com.rajozost.anticheat.core.sim.BridgeSimulation.Technique;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The building checks end to end on a simulated 1.8.9 client bridging and towering ({@link BridgeSimulation}): every
 * legit technique fails nothing in the building scope (the replay as {@link SimulatorTest} runs it, and PredictionA
 * with the trace's blocks as {@link RedTeam} runs it).
 */
class BridgeSimulationTest {

    static final int TICKS = 6_000;

    @Test
    void legitTechniquesFailNothing() {
        List<String> bad = new ArrayList<>();
        for (Technique t : new Technique[]{Technique.NINJA, Technique.SPEED, Technique.TELLY, Technique.TOWER}) {
            for (long seed = 1; seed <= 6; seed++) {
                Map<String, Integer> flags = run(seed, t);
                if (!flags.isEmpty()) {
                    bad.add(t + " seed " + seed + ": " + flags);
                }
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    /** A motion tower: the jump from the block just placed, before the server confirmed it. */
    @Test
    void motionTowerIsPredictionA() {
        for (long seed = 1; seed <= 3; seed++) {
            Map<String, Integer> flags = run(seed, Technique.TOWER, sim -> sim.towerMotion = true);
            assertTrue(flags.getOrDefault("PredictionA", 0) > 100, "seed " + seed + ": " + flags);
        }
    }

    static Map<String, Integer> run(long seed, Technique technique) {
        return run(seed, technique, sim -> { });
    }

    /** Violations in {@link RedTeam#BUILD_SCOPE} of the technique's trace, PredictionA included. */
    static Map<String, Integer> run(long seed, Technique technique, Consumer<BridgeSimulation> cheat) {
        CheckConfig cfg = CheckConfig.defaults();
        BridgeSimulation[] sim = new BridgeSimulation[1];
        byte[] trace = RedTeam.trace("bridge", sink -> {
            sim[0] = new BridgeSimulation(seed, TICKS, technique, sink);
            cheat.accept(sim[0]);
            sim[0].run();
        });
        Map<String, Integer> flags = new TreeMap<>();
        try {
            SimulatorTest.Result r = SimulatorTest.replay("bridge", "legit", "-", "-", RedTeam.BUILD_SCOPE, cfg,
                    () -> new ByteArrayInputStream(trace));
            flags.putAll(r.counts);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        // The same checks wired by hand for their details, and PredictionA with the trace's blocks.
        List<String> details = new ArrayList<>();
        ViolationSink sink = v -> {
            for (String family : RedTeam.BUILD_SCOPE) {
                if (v.check.family().equals(family)) {
                    if (details.size() < 6) {
                        details.add(v.check.id() + " " + v.detail);
                    }
                    if (v.check.family().equals("Prediction") || PredictionChecks.judges(v.check)) {
                        flags.merge(v.check.id(), 1, Integer::sum);
                    }
                    return;
                }
            }
        };
        PredictionChecks prediction = new PredictionChecks(() -> cfg, sink);
        ScaffoldChecks scaffold = new ScaffoldChecks(() -> cfg, sink);
        FastPlaceChecks fastPlace = new FastPlaceChecks(() -> cfg, sink);
        TraceWorld world = new TraceWorld();
        world.depthStrider = 0;
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addListeners(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        ctx.addListeners(scaffold);
        ctx.addListeners(fastPlace);
        BridgeSimulation replay = new BridgeSimulation(seed, TICKS, technique,
                new ConnectionEventsTee(ctx,
                        RedTeam.ownPlacements(world)));
        cheat.accept(replay);
        replay.run();
        System.out.printf("BRIDGE %-8s seed %2d placed %4d (air %3d) falls %2d clicks %4d sneak %4d | judged %d, "
                        + "I %d/%d, prediction judged %d strict %d failed %d | flags %s %s%n", technique, seed,
                replay.placed, replay.airPlacements, replay.falls, replay.clicks, replay.sneakTicks, scaffold.judged(),
                scaffold.failures(com.rajozost.anticheat.core.check.CheckType.SCAFFOLD_I), scaffold.returnsJudged(),
                prediction.judged(), prediction.strict(), prediction.failures(), flags, details);
        return flags;
    }
}
