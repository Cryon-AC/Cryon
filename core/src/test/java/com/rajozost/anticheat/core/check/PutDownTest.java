package com.rajozost.anticheat.core.check;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

class PutDownTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
    private final PutDown clicks = new PutDown();
    private long now = 1_000L * MS;

    private double click(int slot, long later) {
        return clicks.click(player, 0, slot, true, now += later);
    }

    @Test
    void threeClicksAtOnceAreAModules() {
        assertEquals(0D, click(20, 500L * MS));
        assertEquals(PutDown.AT_ONCE, click(6, 0L));
        assertEquals(PutDown.AT_ONCE, click(20, MS));
        assertEquals(PutDown.APART, click(6, 80L * MS));
    }

    @Test
    void onlyOneAfterTheOtherOnTwoSlotsCount() {
        click(20, 0L);
        assertEquals(0D, click(20, MS), "a double click");
        assertEquals(0D, clicks.click(player, 3, 6, true, now), "another window");
        assertEquals(0D, click(6, 0L));
        assertEquals(0D, clicks.click(player, 0, 21, false, now));
        assertEquals(0D, click(6, 0L));
        assertEquals(0D, clicks.click(player, 0, -999, true, now), "dropped");
        assertEquals(0D, click(6, 0L));
    }

    /** What the line held back comes at once, with the ticks and the answers that were between the clicks. */
    @Test
    void whatTheLineHeldBackIsNoModules() {
        click(20, 0L);
        clicks.tick();
        assertEquals(PutDown.APART, click(6, 0L));
        player.serverTransaction(now, 0, (short) -5, false);
        player.clientTransaction(now, 0, (short) -5, true);
        assertEquals(PutDown.APART, click(20, 0L));
        assertEquals(PutDown.AT_ONCE, click(6, 0L));
    }

    /** At four frames a second both clicks of a hand fall into one; its answers come five at once as well. */
    @Test
    void aClientWithLongFramesSaysNothing() {
        clicks.answered(now);
        clicks.answered(now += MS);
        click(20, 200L * MS);
        assertEquals(0D, click(6, 0L));
        assertEquals(PutDown.APART, click(20, 80L * MS));
        clicks.answered(now += 50L * MS);
        click(20, 0L);
        assertEquals(PutDown.AT_ONCE, click(6, 0L));
    }
}
