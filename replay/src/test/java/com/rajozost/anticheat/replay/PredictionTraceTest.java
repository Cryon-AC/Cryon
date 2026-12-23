package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.movement.InputRule;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measures PredictionA on real traces: how many ticks it judges, how far the legit ones are from the prediction and
 * what it fails. Traces without blocks run in a world inferred from where the player stood (see {@link TraceWorld}), so
 * their failures near walls are the world's, not the client's. PredictionA only prints there. Its
 * input rules and GroundSpoof (on-ground against the prediction) are asserted on every trace: no failure on a legit
 * one, and a flag on every trace that expects PredictionA. Extra traces:
 * the system property {@code prediction.traces} names a folder of {@code .actrace} files.
 */
class PredictionTraceTest {

    @Test
    void measure() throws IOException {
        List<String[]> traces = new ArrayList<>();
        try (BufferedReader manifest = new BufferedReader(new InputStreamReader(
                PredictionTraceTest.class.getResourceAsStream("/corpus/corpus.tsv"), StandardCharsets.UTF_8))) {
            String line;
            while ((line = manifest.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                traces.add(new String[]{"/corpus/" + f[0], f[1], f[2]});
            }
        }
        String extra = System.getProperty("prediction.traces");
        if (extra != null) {
            File[] files = new File(extra).listFiles();
            if (files != null) {
                for (File f : files) {
                    if (f.getName().endsWith(".actrace")) {
                        traces.add(new String[]{f.getAbsolutePath(), f.getName().contains("legit") ? "legit" : "?", "-"});
                    }
                }
            }
        }
        for (String[] t : traces) {
            if (t[0].startsWith("/corpus/")) {
                run(t[0], t[1], t[2]);
                continue;
            }
            try {
                run(t[0], t[1], t[2]);
            } catch (java.io.EOFException e) {
                // A cut-off recording in the opt-in folder (server crash): report and go on.
                System.out.println("PRED skipped, cut off: " + t[0]);
            }
        }
    }

    private static void run(String path, String label, String expected) throws IOException {
        CheckConfig cfg = CheckConfig.defaults();
        List<String> details = new ArrayList<>();
        PredictionChecks prediction = new PredictionChecks(() -> cfg, (Violation v) -> {
            if (details.size() < 6) {
                details.add(v.detail);
            }
        });
        TraceWorld world = new TraceWorld();
        try (InputStream in = new BufferedInputStream(path.startsWith("/corpus/")
                ? PredictionTraceTest.class.getResourceAsStream(path) : new FileInputStream(path))) {
            replay(in, prediction, world, null, null);
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        System.out.println(String.format("PRED %-52s %-6s %s judged %6d strict %6d failed %4d max-pass %.2e "
                        + "max-fail %.4f sims/tick %.1f%s", name, label, world.recorded() ? "blocks" : "infer ",
                prediction.judged(), prediction.strict(), prediction.failures(), prediction.maxPassed(),
                prediction.maxOffset(), prediction.simulationsPerTick(), prediction.trig() == 0 ? "" : prediction.trig() == 1 ? " fastmath" : " fastmath-new"));
        for (String d : details) {
            System.out.println("PRED     " + d);
        }
        System.out.println(String.format("GSPF %-52s %-6s judged %6d GroundSpoofA %d/%d GroundSpoofB %d/%d", name,
                label, prediction.groundJudged(), prediction.groundFailures(CheckType.GROUNDSPOOF_A),
                prediction.groundViolations(CheckType.GROUNDSPOOF_A), prediction.groundFailures(CheckType.GROUNDSPOOF_B),
                prediction.groundViolations(CheckType.GROUNDSPOOF_B)));
        System.out.println(String.format("JUMP %-52s %-6s jumps %4d within 3 %4d waited %4d longest %3d",
                name, label, prediction.groundJumps(), prediction.shortJumps(), prediction.waitedJumps(),
                prediction.longestJumpStreak()));
        System.out.println(String.format("MFIX %-52s %-6s key changes %5d fit %5d most of 16 %2d failed %3d flags %3d",
                name, label, prediction.moveFix().changes(), prediction.moveFix().fits(),
                prediction.moveFix().maxWindow(), prediction.moveFixFailures(), prediction.moveFixViolations()));
        System.out.println(String.format("CRTE %-52s %-6s %s hops %5d missed %4d criticals %5d failed %3d flags %3d",
                name, label, world.recorded() ? "blocks" : "infer ", prediction.criticalsHop().hops(),
                prediction.criticalsHop().missedHops(), prediction.criticalsHop().criticals(),
                prediction.criticalsHop().failures(), prediction.criticalsHop().violations()));
        for (InputRule rule : InputRule.values()) {
            System.out.println(String.format("RULE %-52s %-6s %s %-13s judged %5d broken %4d", name, label,
                    world.recorded() ? "blocks" : "infer ", rule.cheat, prediction.judged(rule),
                    prediction.broken(rule)));
        }
        if (label.equals("legit")) {
            // Exact on any world: an input the client's own code does not allow in the tick.
            for (InputRule rule : InputRule.values()) {
                assertEquals(0, prediction.broken(rule), rule.cheat + " on legit " + name);
            }
            // A critical after a hop the prediction proves illegal: on any world (a miss must be strict).
            assertEquals(0, prediction.criticalsHop().failures(), "CriticalsE failed legit " + name);
            assertEquals(0, prediction.moveFixFailures(), "KillAuraH failed legit " + name);
            // Exact on every world: a position the prediction reached has the prediction's on-ground.
            assertEquals(0, prediction.groundFailures(CheckType.GROUNDSPOOF_A), "GroundSpoofA failed legit " + name);
            assertEquals(0, prediction.groundFailures(CheckType.GROUNDSPOOF_B), "GroundSpoofB failed legit " + name);
            if (world.recorded()) {
                // With the real blocks a legit trace has nothing to blame a miss on.
                assertEquals(0, prediction.failures(), "PredictionA failed legit " + name);
            }
        }
        if (expected.contains("PredictionA")) {
            assertTrue(prediction.violations() > 0, "PredictionA not raised on " + name);
        }
    }

    /** Replays a trace through PredictionA alone, in the blocks it recorded or else in the inferred ones. */
    static void replay(InputStream in, PredictionChecks prediction, TraceWorld world, AttackListener attacks,
                       PlayerContext.TickListener ticks) throws IOException {
        TraceReader reader = new TraceReader(in);
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        if (attacks != null) {
            ctx.addAttackListener(attacks);
        }
        if (ticks != null) {
            ctx.addTickListener(ticks);
        }
        int[] entities = {0};
        ctx.addTickListener((p, nanos) -> {
            if (p.newEntities() != entities[0]) {
                entities[0] = p.newEntities();
                world.newWorldWithoutChunks();
            }
            if (p.self().hasPosition() && p.self().positionExact()) {
                world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
            }
        });
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addAttackListener(prediction);
        ctx.addFlagListener(prediction);
        ctx.addHealthListener(prediction);
        ctx.addTickListener((p, nanos) -> prediction.drain(world));
        reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                world.block(x, y, z, state);
            }

            @Override
            public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                world.chunk(kind, chunkX, chunkZ, ctx.latency().sentSequence());
            }
        }));
    }
}
