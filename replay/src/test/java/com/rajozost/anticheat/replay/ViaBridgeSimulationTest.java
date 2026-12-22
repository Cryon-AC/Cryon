package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.sim.BridgeSimulation;
import com.rajozost.anticheat.core.sim.BridgeSimulation.Technique;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Scaffold, Tower and FastPlace on simulated 1.9+ clients ({@link BridgeSimulation#version}): every legit technique of
 * every release fails nothing, a scaffold module is caught on every release, and without the version branches (the
 * same stream judged as 1.8.9) a 1.14+ sneak bridge fails, which is why they exist.
 */
class ViaBridgeSimulationTest {

    static final int TICKS = 4_000;
    /** Releases with their own block-pick facts: head yaw, look formula, sneak eye, move threshold, tick end. */
    static final int[] VERSIONS = {107, 210, 315, 340, 404, 498, 754, 756, 758, 763, 767, 769, 774};
    private static final Technique[] LEGIT = {Technique.NINJA, Technique.SPEED, Technique.TELLY, Technique.TOWER};
    private static final String[] SCOPE = {"Scaffold", "Tower", "FastPlace"};

    @Test
    void legitTechniquesFailNothingOnEveryRelease() {
        List<String> bad = new ArrayList<>();
        int skipped = 0;
        for (int v : VERSIONS) {
            for (boolean tickEnd : Protocols.sendsTickEnd(v) ? new boolean[]{false, true} : new boolean[]{false}) {
                for (Technique t : LEGIT) {
                    for (long seed = 1; seed <= 3; seed++) {
                        Run r = run(seed, t, v, tickEnd, true, sim -> { });
                        skipped += r.skipped;
                        if (!r.flags.isEmpty()) {
                            bad.add(name(v, tickEnd) + " " + t + " seed " + seed + ": " + r.flags + " " + r.details);
                        }
                    }
                }
            }
        }
        System.out.println("VIA-BRIDGE legit: ticks without a flying packet " + skipped);
        assertTrue(skipped > 0, "the 1.9+ clients skipped no idle tick");
        assertTrue(bad.isEmpty(), String.join("\n", bad));
    }

    @Test
    void scaffoldModuleIsCaughtOnEveryRelease() {
        List<String> missed = new ArrayList<>();
        for (int v : VERSIONS) {
            Map<String, Integer> sum = new TreeMap<>();
            for (long seed = 1; seed <= 2; seed++) {
                run(seed, Technique.SCAFFOLD, v, false, true, sim -> { }).flags
                        .forEach((k, n) -> sum.merge(k, n, Integer::sum));
            }
            System.out.println("VIA-BRIDGE module " + name(v, false) + ": " + sum);
            if (sum.isEmpty()) {
                missed.add(name(v, false));
            }
        }
        assertTrue(missed.isEmpty(), "scaffold module not caught on " + missed);
    }

    /** The reason for the branches: a 1.14+ sneak bridge judged with 1.8.9's eye and pick. */
    @Test
    void sneakBridgeOf114FailsAsA18Client() {
        int failed = 0;
        for (long seed = 1; seed <= 3; seed++) {
            Run as18 = run(seed, Technique.NINJA, 498, false, false, sim -> { });
            failed += as18.flags.getOrDefault("ScaffoldB", 0) + as18.flags.getOrDefault("ScaffoldC", 0);
        }
        System.out.println("VIA-BRIDGE 1.14.4 ninja bridge judged as 1.8.9: ScaffoldB/C confirmed " + failed);
        assertTrue(failed > 0, "a 1.14 sneak bridge passed as 1.8.9: the version branch is not needed");
    }

    static String name(int v, boolean tickEnd) {
        return Protocols.name(v) + (tickEnd ? " (tick end)" : "");
    }

    static final class Run {
        final Map<String, Integer> flags = new TreeMap<>();
        final List<String> details = new ArrayList<>();
        int skipped;
    }

    /**
     * Confirmed violations of Scaffold, Tower and FastPlace on one simulated client; {@code versioned} false drops the
     * client's version (the stream is judged as a 1.8.9 client's).
     */
    static Run run(long seed, Technique technique, int protocol, boolean tickEnd, boolean versioned,
                   Consumer<BridgeSimulation> tweak) {
        CheckConfig cfg = CheckConfig.defaults();
        Run run = new Run();
        ViolationSink sink = v -> {
            for (String family : SCOPE) {
                if (v.check.family().equals(family)) {
                    if (run.details.size() < 4) {
                        run.details.add(v.check.id() + " " + v.detail);
                    }
                    run.flags.merge(v.check.id(), 1, Integer::sum);
                }
            }
        };
        ScaffoldChecks scaffold = new ScaffoldChecks(() -> cfg, sink);
        TowerChecks tower = new TowerChecks(() -> cfg, sink);
        FastPlaceChecks fastPlace = new FastPlaceChecks(() -> cfg, sink);
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addPlaceListener(scaffold);
        ctx.addTickListener(scaffold);
        // The main thread's drain, between two client ticks (WallService): nobody swims here.
        ctx.addTickListener((p, nanos) -> scaffold.drain(ModernClientReplay.DRY));
        ctx.addPlaceListener(tower);
        ctx.addTickListener(tower);
        ctx.addMotionListener(tower);
        ctx.addPlaceListener(fastPlace);
        ctx.addTickListener(fastPlace);
        ctx.addItemUseListener(fastPlace);
        ConnectionEvents target = versioned ? ctx : withoutVersion(ctx);
        BridgeSimulation sim = new BridgeSimulation(seed, TICKS, technique, target).version(protocol, tickEnd);
        tweak.accept(sim);
        sim.run();
        run.skipped = sim.skippedTicks;
        System.out.printf(Locale.ROOT, "VIA-BRIDGE %-14s %-8s seed %d%s placed %4d skipped %4d judged %d | %s%n",
                name(protocol, tickEnd), technique, seed, versioned ? "" : " as 1.8", sim.placed, sim.skippedTicks,
                scaffold.judged(), run.flags);
        return run;
    }

    /** {@code target} without the client's version and tick end: the stream as a 1.8.9 client's. */
    static ConnectionEvents withoutVersion(ConnectionEvents target) {
        return (ConnectionEvents) Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    String m = method.getName();
                    if (m.equals("clientVersion") || m.equals("clientTickEnd")) {
                        return null;
                    }
                    try {
                        return method.invoke(target, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    static boolean judges(CheckType type) {
        return ScaffoldChecks.judges(type) || TowerChecks.judges(type) || FastPlaceChecks.judges(type);
    }
}
