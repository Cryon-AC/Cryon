package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.io.BufferedInputStream;
import java.io.InputStream;

/**
 * Opt-in: replays one trace through PredictionA and prints item-use events, slot changes and every failure with its
 * tick. {@code -Dprediction.debug=<corpus file or absolute path>}.
 */
class PredictionDebugTest {

    @Test
    void debug() throws Exception {
        String file = System.getProperty("prediction.debug");
        if (file == null) {
            return;
        }
        CheckConfig cfg = CheckConfig.defaults();
        long[] tick = new long[1];
        PredictionChecks prediction = new PredictionChecks(() -> cfg, v -> System.out.println("DBG FAIL at tick "
                + (tick[0] - 3) + " " + v.detail));
        TraceWorld world = new TraceWorld();
        try (InputStream in = new BufferedInputStream(file.startsWith("/") ? new java.io.FileInputStream(file)
                : PredictionDebugTest.class.getResourceAsStream("/corpus/" + file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener((p, nanos) -> {
                tick[0]++;
                if (p.self().hasPosition() && p.self().positionExact()) {
                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                }
            });
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
            ctx.addAttackListener(prediction);
            ctx.addFlagListener(prediction);
            ctx.addItemUseListener(new PlayerContext.ItemUseListener() {
                @Override
                public void onItemUse(PlayerContext player, int kind) {
                    System.out.println("DBG use kind " + kind + " at tick " + tick[0]);
                }

                @Override
                public void onItemUseEnd(PlayerContext player, boolean fromServer) {
                    System.out.println("DBG end server=" + fromServer + " at tick " + tick[0] + " seq "
                            + player.latency().sentSequence() + " acked " + player.latency().ackedSequence());
                }
            });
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

                @Override
                public void clientHeldItemChange(long nanos, int slot) {
                    System.out.println("DBG slot " + slot + " at tick " + tick[0]);
                }
            }));
        }
        System.out.println("DBG jumps " + prediction.groundJumps() + " within 3 " + prediction.shortJumps()
                + " longest streak " + prediction.longestJumpStreak() + " judged " + prediction.judged());
    }
}
