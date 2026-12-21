package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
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

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PhaseA-D on every real trace with blocks (corpus and archive): full cubes through WallA's view
 * ({@link TraceBlockView}), every collision shape through PredictionA's world ({@link TraceWorld}). No trace in either
 * phased, so none may fail a single move. Extra traces: {@code -Dphase.traces=<folder>} (searched recursively; a file
 * named {@code *legit*} must not fail either, the others are only printed).
 */
class PhaseTraceTest {

    @Test
    void noTraceFails() throws IOException {
        List<String[]> traces = new ArrayList<>();
        manifest("/corpus/", traces);
        manifest("/archive/", traces);
        String extra = System.getProperty("phase.traces");
        if (extra != null) {
            collect(new File(extra), traces);
        }
        List<String> failed = new ArrayList<>();
        long judged = 0;
        int withBlocks = 0;
        for (String[] t : traces) {
            Result r;
            try {
                r = run(t[0]);
            } catch (java.io.EOFException e) {
                System.out.println("PHAS skipped, cut off: " + t[0]);
                continue;
            }
            if (!r.blocks) {
                continue;
            }
            withBlocks++;
            judged += r.judged;
            System.out.println(String.format("PHAS %-60s %-7s judged %6d A %d B %d C %d D %d %s", name(t[0]), t[1],
                    r.judged, r.fail[0], r.fail[1], r.fail[2], r.fail[3], r.details));
            if (t[2] != null && r.failures() > 0) {
                failed.add(name(t[0]) + " " + r.details);
            }
        }
        System.out.println("PHAS " + withBlocks + " traces with blocks, " + judged + " moves judged");
        assertTrue(failed.isEmpty(), "Phase failed real traces: " + failed);
    }

    private static void manifest(String dir, List<String[]> out) throws IOException {
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                PhaseTraceTest.class.getResourceAsStream(dir + dir.substring(1, dir.length() - 1) + ".tsv"),
                StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                // Every corpus and archive trace counts: none of them phased.
                out.add(new String[]{dir + f[0], f[1], "strict"});
            }
        }
    }

    private static void collect(File f, List<String[]> out) {
        File[] files = f.listFiles();
        if (files == null) {
            return;
        }
        for (File c : files) {
            if (c.isDirectory()) {
                collect(c, out);
            } else if (c.getName().endsWith(".actrace")) {
                boolean legit = c.getName().contains("legit");
                out.add(new String[]{c.getAbsolutePath(), legit ? "legit" : "?", legit ? "strict" : null});
            }
        }
    }

    private static String name(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /**
     * The trace's blocks as the plugin's world gives them to PhaseC/D: a cell written within {@code BlockSync}'s
     * window (a chunk just sent, a block just changed or dug) is unknown, as the trace cannot tell when the client got
     * it; the plugin knows that from the answered transactions.
     */
    static final class SettledWorld implements com.rajozost.anticheat.core.movement.PredictionWorld {
        private final TraceWorld world;
        private final TraceBlockView view;

        SettledWorld(TraceWorld world, TraceBlockView view) {
            this.world = world;
            this.view = view;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return world.alone(minX, minY, minZ, maxX, maxY, maxZ);
        }

        @Override
        public int state(int x, int y, int z) {
            int s = world.state(x, y, z);
            return s > 0 && !view.settled(x, y, z) ? UNKNOWN : s;
        }
    }

    static final class Result {
        boolean blocks;
        long judged;
        final long[] fail = new long[4];
        final List<String> details = new ArrayList<>();

        long failures() {
            return fail[0] + fail[1] + fail[2] + fail[3];
        }
    }

    static Result run(String path) throws IOException {
        CheckConfig cfg = CheckConfig.defaults();
        Result r = new Result();
        PhaseChecks phase = new PhaseChecks(() -> cfg, v -> {
            if (r.details.size() < 4) {
                r.details.add(v.check.id() + " " + v.detail);
            }
        });
        TraceWorld world = new TraceWorld();
        TraceBlockView view = new TraceBlockView(world);
        SettledWorld settled = new SettledWorld(world, view);
        try (InputStream in = new BufferedInputStream(path.startsWith("/")
                && PhaseTraceTest.class.getResource(path) != null
                ? PhaseTraceTest.class.getResourceAsStream(path) : new FileInputStream(path))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener((p, nanos) -> {
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
            });
            ctx.addTickListener(phase);
            ctx.addTickListener((p, nanos) -> {
                view.at(nanos);
                // Traces without blocks have no walls to judge: only an inferred floor.
                phase.drain(view, world.recorded() ? settled : null, !world.recorded());
            });
            reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    world.block(x, y, z, state);
                    view.written(nanos, x, y, z);
                }

                @Override
                public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
                    // The client's own dig: the plugin's BlockSync holds the cell unsettled (the client may have
                    // broken it before the server's answer).
                    view.written(nanos, x, y, z);
                }
            }));
        }
        r.blocks = world.recorded();
        r.judged = phase.judged();
        r.fail[0] = phase.failures(CheckType.PHASE_A);
        r.fail[1] = phase.failures(CheckType.PHASE_B);
        r.fail[2] = phase.failures(CheckType.PHASE_C);
        r.fail[3] = phase.failures(CheckType.PHASE_D);
        return r;
    }
}
