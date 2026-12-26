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

/**
 * After ticks beside blocks that were not known PredictionA knows a 1.8.9 player exactly again from a teleport on, or from
 * the position it repeats while it stands. A tick whose blocks are not told yet waits.
 */
class RegainedStateTest {

    private static final long MS = 1_000_000L;

    /** Stone below y=0. */
    private static final class World implements PredictionWorld {
        boolean blind;
        boolean late;

        @Override
        public int state(int x, int y, int z) {
            return blind ? UNKNOWN : y < 0 ? 1 << 4 : 0;
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public boolean noted(long ackedSequence, long tickNanos) {
            return !late;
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
    /** Where the client's last tick left it. */
    private double sent = 0.5D;

    @BeforeEach
    void join() {
        player.addListeners(prediction);
        player.addTickListener((p, n) -> prediction.drain(world));
        player.clientVersion(nanos, Protocols.V1_8);
        player.serverJoinGame(nanos, 1);
        player.serverGameMode(nanos, ConnectionEvents.GAME_MODE_SURVIVAL);
        teleport(0.5D);
        stand(60, 0.5D);
        world.blind = true;
        stand(10, 0.5D);
        world.blind = false;
    }

    private void teleport(double x) {
        player.serverPlayerPosLook(nanos, x, 0.0D, 0.5D, 0.0F, 0.0F, 0);
        player.clientFlying(nanos + MS, true, x, 0.0D, 0.5D, true, 0.0F, 0.0F, false);
    }

    /** Stands at x for {@code ticks}, which the client repeats every 20th. */
    private void stand(int ticks, double x) {
        for (int i = 1; i <= ticks; i++) {
            nanos += 50 * MS;
            player.serverTransaction(nanos - 40 * MS, 0, transaction, false);
            player.clientTransaction(nanos, 0, transaction, true);
            transaction--;
            player.clientFlying(nanos, i % 20 == 0 || sent != x, x, 0.0D, 0.5D, false, 0.0F, 0.0F, true);
            sent = x;
        }
    }

    @Test
    void aTeleportClearsWhatWasNotKnown() {
        teleport(5.5D);
        // The ticks that waited behind the last ones, before the teleport.
        long before = prediction.strict();
        stand(1 + TickQueue.LOOKAHEAD, 5.5D);
        assertEquals(before + 1L, prediction.strict(), "its first tick");
        stand(10, 5.5D);
        // The second starts from each state the first may have left, off the ground as the answer said.
        assertEquals(before + 10L, prediction.strict());
        assertEquals(0L, prediction.failures());
    }

    @Test
    void aRepeatedPositionShowsItStood() {
        stand(20, 0.5D);
        long before = prediction.strict();
        stand(10, 0.5D);
        assertEquals(before + 10L - TickQueue.LOOKAHEAD, prediction.strict());
        assertEquals(0L, prediction.failures());
    }

    @Test
    void aTickWaitsForItsBlocks() {
        world.late = true;
        long judged = prediction.ticksJudged();
        stand(5, 0.5D);
        assertEquals(judged, prediction.ticksJudged());
        world.late = false;
        stand(1, 0.5D);
        assertEquals(judged + 6L, prediction.ticksJudged());
    }

    @Test
    void aTickDoesNotWaitForever() {
        world.late = true;
        long judged = prediction.ticksJudged();
        stand(TickQueue.MAX_QUEUED, 0.5D);
        assertEquals(judged + TickQueue.MAX_QUEUED / 2 + TickQueue.LOOKAHEAD + 1L, prediction.ticksJudged());
    }

    @Test
    void aKnockbackReplacesWhatWasNotKnown() {
        long judged = prediction.judged();
        assertEquals(0L, knocked(1.0D, 1.0D));
        // From the second tick of the four it stood on, the first whose blocks were known again.
        assertEquals(judged + 8L, prediction.judged());
    }

    @Test
    void aLowerKnockbackFailsInItsTick() {
        assertEquals(1L, knocked(1.0D, 0.99D));
    }

    @Test
    void aShorterKnockbackFailsInTheNextTick() {
        assertEquals(1L, knocked(0.99D, 1.0D));
    }

    /** A hit on the player, who has pressed no key and keeps as much of it; returns how many of its first ticks fail. */
    private long knocked(double sideways, double up) {
        stand(4, 0.5D);
        long before = prediction.failures();
        int vx = 3200;
        int vy = 2880;
        player.serverEntityVelocity(nanos, 1, vx, vy, 0);
        double mx = vx / 8000.0D * sideways;
        double my = vy / 8000.0D * up;
        double x = 0.5D;
        double y = 0.0D;
        float friction = 0.6F * 0.91F;
        for (int i = 0; i < 3 + TickQueue.LOOKAHEAD; i++) {
            nanos += 50 * MS;
            player.serverTransaction(nanos - 40 * MS, 0, transaction, false);
            player.clientTransaction(nanos, 0, transaction, true);
            transaction--;
            x += mx;
            y += my;
            player.clientFlying(nanos, true, x, y, 0.5D, false, 0.0F, 0.0F, false);
            mx *= friction;
            my = (my - 0.08D) * 0.9800000190734863D;
            friction = 0.91F;
        }
        return Math.min(1L, prediction.failures() - before);
    }
}
