package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.PickLooks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;
import com.rajozost.anticheat.geometry.LookVector;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Test-mode replay #6 of a Lunar player (2026-11-29): walking on flat ground, PredictionA failed by 0.00002-0.0001 on
 * x only, tick after tick. Lunar's sine table is the newer OptiFine Fast Math one; below 0.005 the client zeroes
 * motionX each tick, so x is the input's {@code -sin(yaw)} share alone and the table shows directly. The replay starts
 * mid-air while sprinting, which no record says: its first ticks are left out.
 */
class LunarFastMathReplayTest {

    private static final String TRACE = "/lunar-fastmath/charli-lunar-6.actrace";
    private static final String TRACE_KNOCKBACK = "/lunar-fastmath/charli-lunar-14-velocityd.actrace";
    private static final String[] FIGHTS = {"/archive/velocity-LEGITCPS034_Charli-20261022-162548.actrace",
            "/archive/velocity-Test6033_Charli-20261022-162233.actrace",
            "/archive/velocity-test1_Charli-20261022-154108.actrace",
            "/archive/velocity-test3022_Charli-20261022-155511.actrace"};
    /** Ticks the replay needs to learn the sprint it started in. */
    private static final int START = 20;

    @Test
    void newerFastMathExplainsEveryTick() throws Exception {
        long[] failed = replay(TRACE, START);
        assertEquals(0, failed[0]);
    }

    /**
     * Test-mode replay #14 of the same player (2026-11-29): knockback on flat ground. With the vanilla table PredictionA
     * missed by 0.00002-0.00008 on every tick of the knockback. The replay starts mid-air while sprinting: its
     * first 33 ticks are left out.
     */
    @Test
    void newerFastMathExplainsKnockback() throws Exception {
        long[] failed = replay(TRACE_KNOCKBACK, 33);
        assertEquals(0, failed[0]);
    }

    /**
     * The same player's fights: the ray of every hit, with the newer Fast Math table and the current yaw (Lunar's mouse
     * delay fix), meets the target within 3.0 blocks. Counted in look vectors, one hit was 0.0001 beyond.
     */
    @Test
    void newerFastMathExplainsEveryHit() throws Exception {
        int own = 1 << LookVector.TRIG_VARIANTS + PickLooks.TRIG_MODERN;
        int[] hits = {0};
        for (String fight : FIGHTS) {
            try (InputStream in = new BufferedInputStream(LunarFastMathReplayTest.class.getResourceAsStream(fight))) {
                TraceReader reader = new TraceReader(in);
                PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
                ctx.addAttackListener((p, a) -> {
                    if (a.status == AttackResult.Status.OK) {
                        hits[0]++;
                        assertTrue((a.reachInterpretations & own) != 0, () -> fight + ": " + a);
                    }
                });
                reader.replay(ctx);
            }
        }
        assertTrue(hits[0] > 3000, "hits " + hits[0]);
    }

    /** Replays a trace; returns PredictionA failures after {@code start} ticks. */
    private static long[] replay(String trace, int start) throws Exception {
        CheckConfig cfg = CheckConfig.defaults();
        long[] tick = {0};
        long[] failed = {0};
        int[] entities = {0};
        PredictionChecks prediction = new PredictionChecks(() -> cfg, v -> {
            if (tick[0] > start) {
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
            ctx.addListeners(prediction);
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
