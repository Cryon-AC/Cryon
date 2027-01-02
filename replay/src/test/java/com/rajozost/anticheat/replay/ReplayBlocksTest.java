package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * PredictionA and Phase over the blocks a 1.8 client has by the plugin's own model ({@code client-blocks}, the default),
 * on every trace of the corpus and the archive that carries blocks: never more failures than in the trace's plain world,
 * which has every change at once for everybody.
 */
class ReplayBlocksTest {

    /** The server stood still for 0.6 s: the trace does not have what the player built meanwhile. */
    private static final String PAUSED = "legit-staircase-stack-1.actrace";

    private static final class Run {
        final PredictionChecks prediction;
        final PhaseChecks phase;
        final List<String> details = new ArrayList<>();
        int placements;
        int intoItself;

        Run() {
            CheckConfig cfg = CheckConfig.defaults();
            prediction = new PredictionChecks(() -> cfg, v -> details.add(v.detail));
            phase = new PhaseChecks(() -> cfg, v -> details.add(v.check.id() + " " + v.detail));
        }

        long phaseFailures() {
            return phase.failures(CheckType.PHASE_A) + phase.failures(CheckType.PHASE_B)
                    + phase.failures(CheckType.PHASE_C) + phase.failures(CheckType.PHASE_D);
        }
    }

    @Test
    void theClientsOwnBlocksExplainWhatTheTracesDo() throws IOException {
        List<String> wrong = new ArrayList<>();
        int traces = 0;
        long judged = 0;
        long judgedPlain = 0;
        int placements = 0;
        int intoItself = 0;
        for (String dir : new String[] {"corpus", "archive"}) {
            for (String line : new String(resource("/" + dir + "/" + dir + ".tsv"), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] f = line.split("\t");
                byte[] trace = resource("/" + dir + "/" + f[0]);
                BlockScript script = BlockScript.read(trace);
                if (!script.playable()) {
                    continue;
                }
                Run plain = run(trace, null);
                Run own = run(trace, script);
                traces++;
                judged += own.prediction.judged();
                judgedPlain += plain.prediction.judged();
                placements += own.placements;
                intoItself += own.intoItself;
                System.out.printf("OWNB %-52.52s %-7s changed %4d judged %5d of %5d failed %3d (plain %3d) phase %d%n", f[0],
                        f[1], script.changes(), own.prediction.judged(), plain.prediction.judged(),
                        own.prediction.failures(), plain.prediction.failures(), own.phaseFailures());
                boolean phased = own.phaseFailures() > 0 && !f[0].equals(PAUSED);
                if (own.prediction.failures() > plain.prediction.failures() || phased) {
                    wrong.add(f[0] + " " + own.details);
                }
            }
        }
        assertEquals(new ArrayList<>(), wrong);
        assertEquals(0, intoItself, "blocks the server placed where the player's own body is in the way");
        assertTrue(placements >= 90, "blocks placed: " + placements);
        assertTrue(traces >= 40, "traces with blocks: " + traces);
        assertTrue(judged >= 0.9D * judgedPlain, "ticks judged: " + judged + " of " + judgedPlain);
    }

    @Test
    void aNoJumpDelayIsStillSeen() throws IOException {
        byte[] trace = resource("/corpus/nojumpdelay-ceiling-01.actrace");
        assertTrue(run(trace, BlockScript.read(trace)).prediction.violations() > 0);
    }

    /**
     * A server that caught up ran a few ticks before it got to the click: its answer to it is not the block there was
     * before, and the client keeps the one it placed.
     */
    @Test
    void aClickTheServerGetsToLateKeepsItsBlock() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter w = new TraceWriter(bytes, "builder", new UUID(0L, 1L), "")) {
            for (int tick = 0; tick < 40; tick++) {
                long at = 1_000_000_000L + tick * 50_000_000L;
                w.serverTransaction(at, 0, (short) -(tick + 1), false);
                if (tick == 1) {
                    w.traceScan(at + 1_000_000L, true, -8, 57, -8, 8, 73, 8);
                    w.traceBlock(at + 1_000_000L, 0, 64, 0, 16);
                } else if (tick == 35) {
                    w.traceBlock(at + 1_000_000L, 1, 64, 0, 48);
                }
                w.clientTransaction(at + 10_000_000L, 0, (short) -(tick + 1), true);
                if (tick == 30) {
                    w.clientBlockPlace(at + 20_000_000L, 5);
                    w.placeTarget(at + 20_000_000L, 0, 64, 0, 16, 8, 8);
                }
                w.clientFlying(at + 20_000_000L, true, 0.5D, 65.0D, 0.5D, true, 0F, 0F, true);
            }
        }
        byte[] trace = bytes.toByteArray();
        PlayerContext ctx = new PlayerContext(new UUID(0L, 1L), "builder");
        TraceWorld told = new TraceWorld();
        ReplayBlocks own = new ReplayBlocks(BlockScript.read(trace), told, ctx);
        List<Integer> next = new ArrayList<>();
        ConnectionEventsTee feed = new ConnectionEventsTee(new ConnectionEventsTee(own.before, ctx),
                new ConnectionEventsTee(told.new Records(() -> ctx.latency().sentSequence()), own.after));
        new TraceReader(new ByteArrayInputStream(trace)).replay(new ConnectionEventsTee(feed, new NoOpConnectionEvents() {
            private long flying;

            @Override
            public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
                own.tick(nanos);
                if (flying != 0L) {
                    own.at(ctx.latency().ackedSequence(), flying);
                    next.add(own.state(1, 64, 0));
                }
            }

            @Override
            public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                     float yaw, float pitch, boolean onGround) {
                flying = nanos;
            }
        }));
        assertEquals(0, (int) next.get(29), "before the click");
        assertEquals(Collections.nCopies(6, 48), next.subList(32, 38), "from the server's answer on: " + next);
    }

    private static byte[] resource(String path) throws IOException {
        try (InputStream in = ReplayBlocksTest.class.getResourceAsStream(path)) {
            return CorpusBench.readAll(in);
        }
    }

    /** Drains once per server tick, as the plugin does; {@code script} null: in the trace's plain world. */
    private static Run run(byte[] trace, BlockScript script) throws IOException {
        Run run = new Run();
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        TraceWorld told = new TraceWorld();
        ReplayBlocks own = script == null ? null : new ReplayBlocks(script, told, ctx);
        TraceBlockView view = new TraceBlockView(told, own);
        int[] entities = {0};
        ctx.addTickListener((p, nanos) -> {
            if (p.newEntities() != entities[0]) {
                entities[0] = p.newEntities();
                told.newWorldWithoutChunks();
            }
            if (p.self().hasPosition() && p.self().positionExact()) {
                told.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
            }
        });
        ctx.addListeners(run.prediction);
        ctx.addListeners(run.phase);
        NoOpConnectionEvents drains = new NoOpConnectionEvents() {
            @Override
            public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
                view.at(nanos);
                if (own != null) {
                    own.tick(nanos);
                    run.phase.drain(view, own, false);
                    run.prediction.drain(own);
                } else {
                    run.phase.drain(view, new PhaseTraceTest.SettledWorld(told, view), false);
                    run.prediction.drain(told);
                }
            }
        };
        NoOpConnectionEvents blocks = told.new Records(() -> ctx.latency().sentSequence()) {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                super.traceBlock(nanos, x, y, z, state);
                view.written(nanos, x, y, z);
            }

            @Override
            public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int efficiency) {
                if (own == null) {
                    view.written(nanos, x, y, z);
                }
            }
        };
        ConnectionEventsTee feed = new ConnectionEventsTee(ctx, new ConnectionEventsTee(blocks, own == null ? drains
                : new ConnectionEventsTee(own.after, drains)));
        reader.replay(own == null ? feed : new ConnectionEventsTee(own.before, feed));
        if (own != null) {
            run.placements = own.placements;
            run.intoItself = own.intoItself;
        }
        return run;
    }
}
