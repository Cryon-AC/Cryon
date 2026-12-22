package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** {@link TraceBlockView#certainState}: air is known only inside a named scan box, and only once settled. */
class TraceBlockViewTest {

    private static final long S = 1_000_000_000L;

    @Test
    void airIsCertainOnlyInsideAScanBoxOnceSettled() {
        TraceWorld world = new TraceWorld();
        TraceBlockView view = new TraceBlockView(world);
        world.scan(-4, 60, -4, 4, 68, 4);
        view.scan(0L, -4, 60, -4, 4, 68, 4);
        world.block(0, 63, 0, 1 << 4);
        view.written(0L, 0, 63, 0);

        view.at(1 * S);
        assertEquals(-1, view.certainState(1, 64, 0), "air read 1 s ago is not settled");
        assertEquals(-1, view.certainState(0, 63, 0), "a block written 1 s ago is not settled");

        view.at(4 * S);
        assertEquals(0, view.certainState(1, 64, 0));
        assertEquals(1 << 4, view.certainState(0, 63, 0));
        assertEquals(-1, view.certainState(9, 64, 0), "outside every scan box: unknown");

        // The block is dug: the trace writes air there, unsettled again for a while.
        world.block(0, 63, 0, 0);
        view.written(4 * S, 0, 63, 0);
        view.at(5 * S);
        assertEquals(-1, view.certainState(0, 63, 0));
        view.at(8 * S);
        assertEquals(0, view.certainState(0, 63, 0));
    }

    @Test
    void aBoxSeenLaterStartsItsOwnWindow() {
        TraceWorld world = new TraceWorld();
        TraceBlockView view = new TraceBlockView(world);
        world.scan(0, 60, 0, 2, 62, 2);
        view.scan(0L, 0, 60, 0, 2, 62, 2);
        world.scan(3, 60, 0, 5, 62, 2);
        view.scan(5 * S, 3, 60, 0, 5, 62, 2);
        view.at(6 * S);
        assertEquals(0, view.certainState(1, 61, 1));
        assertEquals(-1, view.certainState(4, 61, 1));
        assertEquals(true, view.scans());
    }
}
