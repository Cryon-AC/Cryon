package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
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
    static final boolean DEBUG = Boolean.getBoolean("bridge.debug");

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "bridge.debug", matches = "true")
    void debugOne() {
        run(Long.getLong("bridge.seed", 1), Technique.valueOf(System.getProperty("bridge.technique", "TELLY")),
                sim -> { });
    }

    @Test
    void legitTechniquesFailNothing() {
        List<String> bad = new ArrayList<>();
        for (Technique t : new Technique[]{Technique.NINJA, Technique.SPEED, Technique.TELLY, Technique.TOWER}) {
            for (long seed = 1; seed <= 6; seed++) {
                Map<String, Integer> flags = run(seed, t, sim -> { });
                if (!flags.isEmpty()) {
                    bad.add(t + " seed " + seed + ": " + flags);
                }
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    private static ConnectionEvents noClicks(ConnectionEvents sink) {
        return (ConnectionEvents) java.lang.reflect.Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    String m = method.getName();
                    if (m.equals("clientBlockPlace") || m.equals("placeTarget") || m.equals("clientSwing")
                            || m.equals("traceItemUse")) {
                        return null;
                    }
                    try {
                        return method.invoke(sink, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    /** Violations in {@link RedTeam#BUILD_SCOPE} of the setting's trace, PredictionA included. */
    static Map<String, Integer> run(long seed, Technique technique, Consumer<BridgeSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        BridgeSimulation[] sim = new BridgeSimulation[1];
        byte[] trace = RedTeam.trace("bridge", sink -> {
            sim[0] = new BridgeSimulation(seed, TICKS, technique, sink);
            tweak.accept(sim[0]);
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
                    if (DEBUG) {
                        System.out.println("VIOLATION " + v.check.id() + " " + v.detail);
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
        TowerChecks tower = new TowerChecks(() -> cfg, sink);
        FastPlaceChecks fastPlace = new FastPlaceChecks(() -> cfg, sink);
        TraceWorld world = new TraceWorld();
        world.depthStrider = 0;
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        ctx.addPlaceListener(scaffold);
        ctx.addTickListener(scaffold);
        ctx.addPlaceListener(tower);
        ctx.addTickListener(tower);
        ctx.addMotionListener(tower);
        ctx.addPlaceListener(fastPlace);
        ctx.addTickListener(fastPlace);
        ctx.addItemUseListener(fastPlace);
        BridgeSimulation replay = new BridgeSimulation(seed, TICKS, technique,
                new ConnectionEventsTee(Boolean.getBoolean("bridge.noclicks") ? noClicks(ctx) : ctx, new NoOpConnectionEvents() {
                    @Override
                    public void traceBlock(long nanos, int x, int y, int z, int state) {
                        world.block(x, y, z, state);
                    }
                }));
        tweak.accept(replay);
        if (DEBUG) {
            replay.debug = System.out;
            ctx.addTickListener((p, nanos) -> System.out.printf(java.util.Locale.ROOT, "SRV %d pos %.4f %.4f %.4f%n",
                    nanos, p.self().x(), p.self().y(), p.self().z()));
        }
        replay.run();
        System.out.printf("BRIDGE %-8s seed %2d placed %4d (air %3d) falls %2d clicks %4d sneak %4d | judged %d, "
                        + "prediction judged %d strict %d failed %d | flags %s %s%n", technique, seed, replay.placed,
                replay.airPlacements, replay.falls, replay.clicks, replay.sneakTicks, scaffold.judged(),
                prediction.judged(), prediction.strict(), prediction.failures(), flags, details);
        return flags;
    }
}
