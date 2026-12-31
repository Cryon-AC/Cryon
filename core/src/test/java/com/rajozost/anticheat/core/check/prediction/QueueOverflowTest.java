package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Ticks that arrive while the main thread is behind by a full {@link TickQueue} and is judging one of them. */
class QueueOverflowTest {

    private static final long MS = 1_000_000L;
    private static final int BURST = 20;

    /** Stone below y=0. While a tick is played, {@link #BURST} more arrive, once. */
    private final class World implements PredictionWorld {
        boolean burst;

        @Override
        public int state(int x, int y, int z) {
            if (burst) {
                burst = false;
                long playing = prediction.ticksJudged();
                long waiting = prediction.ticksReceived() - playing;
                stand(BURST);
                assertTrue(waiting + BURST > TickQueue.MAX_QUEUED, "the queue ran full");
                assertEquals(playing, prediction.ticksJudged(), "the tick being played is still the same");
            }
            return y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public int depthStrider() {
            return 0;
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }
    }

    private final World world = new World();
    private final PredictionChecks prediction = new PredictionChecks(CheckConfig::defaults, v -> { });
    private final PlayerContext player = new PlayerContext(new UUID(0L, 1L), "p");
    private long nanos = 1_000 * MS;
    private short transaction = -1;
    private double x = 0.5D;

    @BeforeEach
    void join() {
        player.addListeners(prediction);
        player.clientVersion(nanos, Protocols.V1_8);
        player.serverJoinGame(nanos, 1);
        player.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        player.serverPlayerPosLook(nanos, x, 0.0D, 0.5D, 0.0F, 0.0F, 0);
        player.clientFlying(nanos + MS, true, x, 0.0D, 0.5D, true, 0.0F, 0.0F, false);
        stand(40);
        prediction.drain(world);
    }

    private void stand(int ticks) {
        for (int i = 0; i < ticks; i++) {
            nanos += 50 * MS;
            player.serverTransaction(nanos - 40 * MS, 0, transaction, false);
            player.clientTransaction(nanos, 0, transaction, true);
            transaction--;
            player.clientFlying(nanos, true, x, 0.0D, 0.5D, false, 0.0F, 0.0F, true);
        }
    }

    @Test
    void theTickBeingPlayedKeepsItsPlace() {
        stand(TickQueue.MAX_QUEUED);
        world.burst = true;
        prediction.drain(world);
        assertEquals(0L, prediction.failures());
    }

    @Test
    void aMoveAmongTheLostTicksIsNoFailure() {
        stand(TickQueue.MAX_QUEUED);
        x += 3.0D;
        stand(5);
        prediction.drain(world);
        stand(10);
        prediction.drain(world);
        assertEquals(0L, prediction.failures());
        assertEquals(TickQueue.LOOKAHEAD + 6L, prediction.ticksLost());
        long strict = prediction.strict();
        stand(10);
        prediction.drain(world);
        assertEquals(strict + 10L, prediction.strict(), "judged exactly again");
    }

    @Test
    void theTargetOfAFailureIsFromItsOwnTick() {
        double[] target = new double[7];
        x += 3.0D;
        stand(TickQueue.MAX_QUEUED);
        world.burst = true;
        prediction.drain(world);
        assertTrue(prediction.failures() > 0L);
        assertTrue(prediction.takeSetbackTarget(target) || !prediction.holdsSetback());
        assertTrue(target[0] < x - 2.0D, "not where the cheat went: " + target[0]);
    }

    /** The next target would reach a client that stands on the ground of the first: it jumps from there, in the air. */
    @Test
    void ticksFromBeforeASetbackDoNotLetItGo() {
        double[] target = new double[7];
        x += 3.0D;
        stand(SetbackTarget.SETBACK_HOLD_TICKS + TickQueue.LOOKAHEAD); // the server stood still
        prediction.drain(world);
        assertTrue(prediction.takeSetbackTarget(target));
        x += 3.0D;
        stand(10);
        prediction.drain(world);
        assertFalse(prediction.takeSetbackTarget(target), "the first is still on its way");
        stand(SetbackTarget.SETBACK_HOLD_TICKS);
        x += 3.0D;
        stand(10);
        prediction.drain(world);
        assertTrue(prediction.takeSetbackTarget(target), "no answer for 2 s");
    }
}
