package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Test-mode replay #6 of a Lunar player (2026-11-29): walking on flat ground, PredictionA failed by 0.00002-0.0001 on
 * x only, tick after tick. Lunar's sine table is the newer OptiFine Fast Math one; below 0.005 the client zeroes
 * motionX each tick, so x is the input's {@code -sin(yaw)} share alone and the table shows directly. The replay starts
 * mid-air while sprinting, which no record says: its first ticks are left out.
 */
class LunarFastMathReplayTest {

    private static final String TRACE = "/lunar-fastmath/charli-lunar-6.actrace";
    private static final String TRACE_KNOCKBACK = "/lunar-fastmath/charli-lunar-14-velocityd.actrace";
    /** Ticks the replay needs to learn the sprint it started in. */
    private static final int START = 20;

    @Test
    void newerFastMathExplainsEveryTick() throws Exception {
        long[] failed = replay(TRACE, START);
        assertEquals(0, failed[0]);
    }

    /**
     * Test-mode replay #14 of the same player (2026-11-29): knockback on flat ground. With the vanilla table PredictionA
     * missed by 0.00002-0.00008 and VelocityD explained the miss as 99.99 % knockback, six failures, confirmed. The
     * replay starts mid-air while sprinting: PredictionA's first 33 ticks are left out, VelocityD's are not.
     */
    @Test
    void newerFastMathKeepsVelocityDQuiet() throws Exception {
        long[] failed = replay(TRACE_KNOCKBACK, 33);
        assertEquals(0, failed[0]);
        assertEquals(0, failed[1]);
    }

    /** Replays a trace; returns PredictionA failures after {@code start} ticks and VelocityD failures in all. */
    private static long[] replay(String trace, int start) throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        long[] tick = {0};
        long[] failed = {0, 0};
        int[] entities = {0};
        PredictionChecks prediction = new PredictionChecks(() -> cfg, v -> {
            if (v.check == CheckType.VELOCITY_D) {
                failed[1]++;
            } else if (tick[0] > start) {
                failed[0]++;
            }
        });
        TraceWorld world = new TraceWorld();
        try (InputStream in = new BufferedInputStream(LunarFastMathReplayTest.class.getResourceAsStream(trace))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener((p, nanos) -> {
                tick[0]++;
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
        }
        assertEquals(PlayerPhysics.TRIG_MODERN, prediction.trig());
        return failed;
    }
}
