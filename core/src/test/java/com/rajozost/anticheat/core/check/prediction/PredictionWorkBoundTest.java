package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import java.util.function.IntToDoubleFunction;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * A predicted tick reads a limited number of blocks wherever the client says it is: the prediction follows it only
 * through moves a player can make ({@code MovementPredictor.MAX_FOLLOW}). A longer move is flagged, every time.
 */
class PredictionWorkBoundTest {

    /** Most blocks one drain may read. Walking takes 2,100, the dearest moves here under 4,000. */
    private static final long MOST_READS = 20_000L;
    /** Ticks standing still first: the prediction is settled and judges strictly. */
    private static final int STILL = 40;
    private static final int MOVES = 40;

    private static final class World implements PredictionWorld {
        private long reads;

        @Override
        public int state(int x, int y, int z) {
            // Here and not after the drain: without a limit it would not come back.
            assertTrue(++reads <= MOST_READS, () -> "one drain read more than " + MOST_READS + " blocks");
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private final World world = new World();
    private int flags;
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            flags++;
        }
    });
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private long nanos = 1_000_000_000L;

    PredictionWorkBoundTest() {
        player.addTickListener(checks);
        player.addMotionListener(checks);
        player.addItemUseListener(checks);
        player.addHealthListener(checks);
        player.addTickListener((p, n) -> {
            world.reads = 0L;
            checks.drain(world);
        });
        player.serverJoinGame(0L, 1);
    }

    private void report(double x, double y, double z) {
        player.clientFlying(nanos, true, x, y, z, true, 0.0F, 0.0F, true);
        nanos += 50_000_000L;
    }

    /** Stands still, then reports the positions of move 1, 2, ...; the last {@code LOOKAHEAD} are not judged yet. */
    private void run(boolean sneaking, IntToDoubleFunction x, IntToDoubleFunction y, IntToDoubleFunction z) {
        if (sneaking) {
            player.clientEntityAction(nanos, 0);
        }
        for (int i = 0; i < STILL; i++) {
            report(0.5D, 0.0D, 0.5D);
        }
        assertEquals(0, flags, "standing still");
        for (int i = 1; i <= MOVES; i++) {
            report(x.applyAsDouble(i), y.applyAsDouble(i), z.applyAsDouble(i));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void oneFarMove(boolean sneaking) {
        run(sneaking, i -> 2.0E7D, i -> 0.0D, i -> 2.0E7D);
        assertEquals(1, flags, "the move, and none of the ticks standing there");
    }

    @Test
    void oneFarMoveUp() {
        run(false, i -> 0.5D, i -> 9.0E5D, i -> 0.5D);
        assertTrue(flags >= 1, "flags " + flags);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFarMoveEveryTickIsFlaggedEveryTime(boolean sneaking) {
        run(sneaking, i -> 0.5D + 100.0D * i, i -> 0.0D, i -> 0.5D + 100.0D * i);
        assertEquals(MOVES - PredictionChecks.LOOKAHEAD, flags);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void movesThatGrowEveryTickAreFlaggedEveryTime(boolean sneaking) {
        // From moves that are followed (5 blocks) to ones that are not.
        run(sneaking, i -> 0.5D + 3.5D * i * i, i -> 0.0D, i -> 0.5D + 3.5D * i * i);
        assertEquals(MOVES - PredictionChecks.LOOKAHEAD, flags);
    }
}
