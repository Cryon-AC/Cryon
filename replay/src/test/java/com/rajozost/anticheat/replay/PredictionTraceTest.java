package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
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
 * their failures near walls are the world's, not the client's. PredictionA only prints. JumpA, which counts only jumps
 * the prediction proved, and JumpB are asserted: no failure on a legit trace, raised on every trace that expects it. GroundSpoof
 * (on-ground against the prediction), SprintA, SprintB and NoSlowB are asserted: no failure on a legit trace. Extra traces:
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
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener((p, nanos) -> {
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
            });
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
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
        System.out.println(String.format("VELD %-52s %-6s %s judged %5d failed %3d flags %3d", name, label,
                world.recorded() ? "blocks" : "infer ", prediction.knockbackJudged(), prediction.knockbackFailures(),
                prediction.knockbackViolations()));
        System.out.println(String.format("JUMP %-52s %-6s jumps %4d instant %4d longest %3d failed %3d flags %3d", name,
                label, prediction.groundJumps(), prediction.instantJumps(), prediction.longestJumpStreak(),
                prediction.jumpFailures(), prediction.jumpViolations()));
        System.out.println(String.format("JMPB %-52s %-6s within 3 %4d waited %4d longest %3d failed %3d flags %3d", name,
                label, prediction.shortJumps(), prediction.waitedJumps(), prediction.longestJumpBStreak(),
                prediction.jumpBFailures(), prediction.jumpBViolations()));
        System.out.println(String.format("MFIX %-52s %-6s key changes %5d fit %5d most of 16 %2d failed %3d flags %3d",
                name, label, prediction.moveFix().changes(), prediction.moveFix().fits(),
                prediction.moveFix().maxWindow(), prediction.moveFixFailures(), prediction.moveFixViolations()));
        System.out.println(String.format("SPRT %-52s %-6s %s failed %4d flags %3d; SprintB failed %4d flags %3d", name,
                label, world.recorded() ? "blocks" : "infer ", prediction.sprintFailures(),
                prediction.sprintViolations(), prediction.sprintBFailures(), prediction.sprintBViolations()));
        System.out.println(String.format("CRTE %-52s %-6s %s hops %5d missed %4d criticals %5d failed %3d flags %3d",
                name, label, world.recorded() ? "blocks" : "infer ", prediction.criticalsHop().hops(),
                prediction.criticalsHop().missedHops(), prediction.criticalsHop().criticals(),
                prediction.criticalsHop().failures(), prediction.criticalsHop().violations()));
        System.out.println(String.format("NSLB %-52s %-6s %s judged %5d failed %4d flags %3d most %.4f", name, label,
                world.recorded() ? "blocks" : "infer ", prediction.noSlowJudged(), prediction.noSlowFailures(),
                prediction.noSlowViolations(), prediction.noSlowMax()));
        System.out.println(String.format("INVC %-52s %-6s %s judged %5d failed %4d flags %3d", name, label,
                world.recorded() ? "blocks" : "infer ", prediction.invWalkJudged(), prediction.invWalkFailures(),
                prediction.invWalkViolations()));
        System.out.println(String.format("WTPC %-52s %-6s %s stops judged %4d failed %3d flags %3d", name, label,
                world.recorded() ? "blocks" : "infer ", prediction.stopsJudged(), prediction.stopFailures(),
                prediction.stopViolations()));
        if (label.equals("legit")) {
            // Exact: a sprint stop with the forward key down and no hit, wall, sneak, item, hunger or echo.
            assertEquals(0, prediction.stopFailures(), "WTapC failed legit " + name);
            // Exact: a tick with a window on screen the prediction reached only with keys or a jump.
            assertEquals(0, prediction.invWalkFailures(), "InventoryWalkC failed legit " + name);
            // A critical after a hop the prediction proves illegal: on any world (a miss must be strict).
            assertEquals(0, prediction.criticalsHop().failures(), "CriticalsE failed legit " + name);
            assertEquals(0, prediction.jumpFailures(), "JumpA failed legit " + name);
            assertEquals(0, prediction.jumpBFailures(), "JumpB failed legit " + name);
            // Exact: a tick surely in use that the prediction reached, but no input with the item's slowdown reaches.
            assertEquals(0, prediction.noSlowFailures(), "NoSlowB failed legit " + name);
            // Exact: a sprinting tick no forward input explains, or sprint with food 6 or less, on any world.
            assertEquals(0, prediction.sprintFailures(), "SprintA failed legit " + name);
            // Exact: a sprint right after a wall the prediction proved, or a sprint start while certainly blind.
            assertEquals(0, prediction.sprintBFailures(), "SprintB failed legit " + name);
            assertEquals(0, prediction.moveFixFailures(), "KillAuraH failed legit " + name);
            // Exact on every world: a position the prediction reached has the prediction's on-ground.
            assertEquals(0, prediction.groundFailures(CheckType.GROUNDSPOOF_A), "GroundSpoofA failed legit " + name);
            assertEquals(0, prediction.groundFailures(CheckType.GROUNDSPOOF_B), "GroundSpoofB failed legit " + name);
            if (world.recorded()) {
                // With the real blocks a legit trace has nothing to blame a miss on.
                assertEquals(0, prediction.failures(), "PredictionA failed legit " + name);
                assertEquals(0, prediction.knockbackFailures(), "VelocityD failed legit " + name);
            }
        }
        if (expected.contains("JumpA")) {
            assertTrue(prediction.jumpViolations() > 0, "JumpA not raised on " + name);
        }
        if (expected.contains("JumpB")) {
            assertTrue(prediction.jumpBViolations() > 0, "JumpB not raised on " + name);
        }
    }
}
