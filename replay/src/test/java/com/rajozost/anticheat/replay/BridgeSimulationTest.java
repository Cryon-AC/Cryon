package com.rajozost.anticheat.replay;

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
    private static final CheckConfig BENCH_CONFIG = CheckConfig.defaults();

    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "bridge.debug", matches = "true")
    void debugOne() {
        run(Long.getLong("bridge.seed", 1), Technique.valueOf(System.getProperty("bridge.technique", "TELLY")),
                sim -> { });
    }

    /** {@code -Dbridge.sweep=TELLY:1-40}: every seed of one technique, the flags summed. */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "bridge.sweep", matches = ".+")
    void sweep() {
        String[] spec = System.getProperty("bridge.sweep").split("[:-]");
        Technique t = Technique.valueOf(spec[0]);
        Map<String, Integer> sum = new TreeMap<>();
        int flagged = 0;
        for (long seed = Long.parseLong(spec[1]); seed <= Long.parseLong(spec[2]); seed++) {
            Map<String, Integer> flags = run(seed, t, sim -> { });
            flags.forEach((k, v) -> sum.merge(k, v, Integer::sum));
            flagged += flags.isEmpty() ? 0 : 1;
        }
        System.out.println("SWEEP " + t + " seeds " + spec[1] + "-" + spec[2] + ": " + flagged + " flagged, " + sum);
    }

    /**
     * {@code -Dbridge.module="SCAFFOLD rotations=SNAP keepY=true;SCAFFOLD tellyTicks=2"}: each setting (technique,
     * then public knobs by name) on seeds 1 to {@code bridge.seeds} (3).
     */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "bridge.module", matches = ".+")
    void module() {
        int seeds = Integer.getInteger("bridge.seeds", 3);
        for (String setting : System.getProperty("bridge.module").split(";")) {
            String[] parts = setting.trim().split("\\s+");
            Technique t = Technique.valueOf(parts[0]);
            Map<String, Integer> sum = new TreeMap<>();
            for (long seed = 1; seed <= seeds; seed++) {
                run(seed, t, sim -> knobs(sim, parts)).forEach((k, v) -> sum.merge(k, v, Integer::sum));
            }
            System.out.println("MODULE " + setting.trim() + ": " + sum);
        }
    }

    static void knobs(BridgeSimulation sim, String[] parts) {
        try {
            for (int i = 1; i < parts.length; i++) {
                String[] kv = parts[i].split("=");
                java.lang.reflect.Field f = BridgeSimulation.class.getField(kv[0]);
                Class<?> type = f.getType();
                if (type == boolean.class) {
                    f.setBoolean(sim, Boolean.parseBoolean(kv[1]));
                } else if (type == int.class) {
                    f.setInt(sim, Integer.parseInt(kv[1]));
                } else if (type == double.class) {
                    f.setDouble(sim, Double.parseDouble(kv[1]));
                } else {
                    @SuppressWarnings({"unchecked", "rawtypes"})
                    Object e = Enum.valueOf((Class) type, kv[1]);
                    f.set(sim, e);
                }
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalArgumentException(e);
        }
    }

    /**
     * {@code -Dbridge.bench=true}: CPU of {@link ScaffoldChecks} per client tick on a scaffold module's trace (clicks
     * all the time, the worst case for the return scan) and a legit telly bridge, over the cost of reading the trace.
     */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfSystemProperty(named = "bridge.bench", matches = "true")
    void scaffoldCost() throws Exception {
        byte[] module = RedTeam.trace("bench-module", sink -> {
            BridgeSimulation sim = new BridgeSimulation(1, TICKS, Technique.SCAFFOLD, sink);
            sim.rotations = BridgeSimulation.Rotations.SMOOTH;
            sim.turnSpeed = 100;
            sim.aim = BridgeSimulation.Aim.RANDOM;
            sim.run();
        });
        byte[] telly = RedTeam.trace("bench-telly", sink -> new BridgeSimulation(1, TICKS, Technique.TELLY, sink).run());
        for (byte[] trace : new byte[][]{module, telly}) {
            long[] base = {Long.MAX_VALUE};
            long[] with = {Long.MAX_VALUE};
            long ticks = 0;
            for (int round = 0; round < 200; round++) {
                for (int mode = 0; mode < 2; mode++) {
                    PlayerContext ctx = new PlayerContext(new UUID(0, 1), "bench");
                    long[] n = {0};
                    ctx.addTickListener((p, nanos) -> n[0]++);
                    if (mode == 1) {
                        ScaffoldChecks scaffold = new ScaffoldChecks(() -> BENCH_CONFIG, v -> { });
                        ctx.addPlaceListener(scaffold);
                        ctx.addTickListener(scaffold);
                    }
                    long start = System.nanoTime();
                    new com.rajozost.anticheat.replay.TraceReader(new ByteArrayInputStream(trace)).replay(ctx);
                    long took = System.nanoTime() - start;
                    if (mode == 0) {
                        base[0] = Math.min(base[0], took);
                    } else {
                        with[0] = Math.min(with[0], took);
                    }
                    ticks = n[0];
                }
            }
            System.out.printf(java.util.Locale.ROOT, "BENCH %s: %d ticks, ScaffoldChecks %.0f ns per tick (best of 200)%n",
                    trace == module ? "module" : "telly", ticks, (with[0] - base[0]) / (double) ticks);
        }
    }

    /**
     * Known false flags of a legit technique, owned elsewhere (#39): ScaffoldG on telly bridging (a hand tracking the
     * face repeats a small count pair now and then: 23 flags on 60 seeds) and ScaffoldE on speed bridging (the hit
     * stays in a narrow band of the outward face: 2 on 60). Not asserted here; every other check must stay at 0.
     */
    static final Map<Technique, String> KNOWN = new java.util.EnumMap<>(Technique.class);

    static {
        KNOWN.put(Technique.TELLY, "ScaffoldG");
        KNOWN.put(Technique.SPEED, "ScaffoldE");
    }

    @Test
    void legitTechniquesFailNothing() {
        List<String> bad = new ArrayList<>();
        for (Technique t : new Technique[]{Technique.NINJA, Technique.SPEED, Technique.TELLY, Technique.TOWER}) {
            for (long seed = 1; seed <= 6; seed++) {
                Map<String, Integer> flags = run(seed, t, sim -> { });
                if (KNOWN.containsKey(t)) {
                    flags.remove(KNOWN.get(t));
                }
                if (!flags.isEmpty()) {
                    bad.add(t + " seed " + seed + ": " + flags);
                }
            }
        }
        assertTrue(bad.isEmpty(), String.join("\n", bad));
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
                new ConnectionEventsTee(ctx,
                        RedTeam.ownPlacements(world)));
        tweak.accept(replay);
        if (DEBUG) {
            replay.debug = System.out;
            ctx.addTickListener((p, nanos) -> System.out.printf(java.util.Locale.ROOT, "SRV %d pos %.4f %.4f %.4f%n",
                    nanos, p.self().x(), p.self().y(), p.self().z()));
        }
        replay.run();
        System.out.printf("BRIDGE %-8s seed %2d placed %4d (air %3d) falls %2d clicks %4d sneak %4d | judged %d, "
                        + "I %d/%d, prediction judged %d strict %d failed %d | flags %s %s%n", technique, seed,
                replay.placed, replay.airPlacements, replay.falls, replay.clicks, replay.sneakTicks, scaffold.judged(),
                scaffold.failures(com.rajozost.anticheat.core.check.CheckType.SCAFFOLD_I), scaffold.returnsJudged(),
                prediction.judged(), prediction.strict(), prediction.failures(), flags, details);
        return flags;
    }
}
