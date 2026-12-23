package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test-mode replay #12 from mc-test (2026-11-29, build 489): KillAura and AimAssist on the {@code /ac probe lasthit}
 * guard and its clone, entities only this client has. Their {@code C02}s were cancelled before the checks, so
 * PredictionA never tried the sprint-hit slowdown the client applied for them and failed 6 times. The trace predates
 * {@link ConnectionEvents#clientHiddenAttack}; the aura attacks with every swing, so re-writing it with one hidden
 * attack after each swing gives the stream the bridge records now.
 */
class HiddenAttackReplayTest {

    private static final String TRACE = "/hidden-attack/probe-lasthit-aura-12.actrace";

    @Test
    void hitsOnHiddenEntitiesSlowTheSprint() throws Exception {
        assertTrue(failures(original()) > 0, "the trace as recorded no longer fails: the test proves nothing");
        assertEquals(0, failures(withHiddenAttacks()));
    }

    private static byte[] original() throws Exception {
        try (InputStream in = HiddenAttackReplayTest.class.getResourceAsStream(TRACE)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) > 0; ) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    /** The trace re-written through {@link TraceWriter}, a hidden attack after each swing (a round trip too). */
    private static byte[] withHiddenAttacks() throws Exception {
        byte[] original = original();
        TraceReader reader = new TraceReader(new ByteArrayInputStream(original));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, reader.playerName(), reader.uuid(), "")) {
            reader.replay(new ConnectionEventsTee(writer, new NoOpConnectionEvents() {
                @Override
                public void clientSwing(long nanos) {
                    writer.clientHiddenAttack(nanos, -1);
                }
            }));
        }
        return bytes.toByteArray();
    }

    private static long failures(byte[] trace) throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        long[] failed = {0};
        PredictionChecks prediction = new PredictionChecks(() -> cfg, v -> failed[0]++);
        TraceWorld world = new TraceWorld();
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        ctx.addTickListener((p, nanos) -> {
            if (p.self().hasPosition() && p.self().positionExact()) {
                world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
            }
        });
        ctx.addTickListener(prediction);
        ctx.addMotionListener(prediction);
        ctx.addItemUseListener(prediction);
        ctx.addAttackListener(prediction);
        ctx.addFlagListener(prediction);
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
        return failed[0];
    }
}
