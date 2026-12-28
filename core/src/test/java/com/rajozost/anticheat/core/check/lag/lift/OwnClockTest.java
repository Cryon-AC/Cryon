package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The clock of a 1.12 client's ticks, which sends none while it stands still, and whose packets are held now and then. */
class OwnClockTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
    private final OwnClock clock = new OwnClock();
    private boolean ran;
    private double x;
    /** The client's own ticks so far. */
    private long tick;

    OwnClockTest() {
        player.clientVersion(0L, 340);
        player.addTickListener((p, nanos) -> ran = clock.onTick(p, nanos));
    }

    /** A tick that moved the player, {@code lateMs} after it was due. */
    private void move(double blocks, long lateMs) {
        x += blocks;
        player.clientFlying((++tick * 50 + lateMs) * MS, true, x, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
    }

    private void walk(int ticks) {
        for (int i = 0; i < ticks; i++) {
            move(0.2D, 0L);
        }
    }

    /** The keys are let go: the player slides out, and then its client says nothing. */
    private void stop(int ticks) {
        move(0.11D, 0L);
        move(0.05D, 0L);
        tick += ticks;
    }

    @Test
    void theClockGoesOnWhileThePlayerStandsStill() {
        walk(60);
        for (int pause : new int[]{3, 7, 12, 18}) {
            stop(pause);
            move(0.1D, 0L);
            assertTrue(ran, pause + " ticks");
            assertEquals(0.0D, clock.late(), 0.01D, pause + " ticks");
            walk(30);
        }
    }

    /** A FakeLag holds three ticks of a player on the move, and lets go of them together. */
    @Test
    void ticksThatWaitAreLate() {
        walk(60);
        move(0.2D, 100L);
        assertEquals(100.0D, clock.late(), 0.01D);
        move(0.2D, 50L);
        assertEquals(50.0D, clock.late(), 0.01D);
        move(0.2D, 0L);
        assertEquals(0.0D, clock.late(), 0.01D);
    }

    /** The gap was a hold and no pause: the ticks counted for it are taken back once those it held are here. */
    @Test
    void ticksThatNeverWereAreTakenBack() {
        walk(60);
        stop(6);
        move(0.02D, 150L);
        assertFalse(clock.sure());
        move(0.02D, 100L);
        move(0.02D, 50L);
        walk(40);
        assertEquals(0.0D, clock.late(), 0.01D);
        assertTrue(clock.sure());
    }

    /** More ticks behind than a frame makes up for: some are lost. */
    @Test
    void aLongFreezeStartsItOver() {
        walk(60);
        move(0.2D, 700L);
        assertFalse(ran);
        assertEquals(0.0D, clock.late(), 0.01D);
    }
}
