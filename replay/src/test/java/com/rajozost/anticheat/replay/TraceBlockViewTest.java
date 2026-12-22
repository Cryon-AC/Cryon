package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.UUID;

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

    @Test
    void aResetVoidsBlocksSoAirReadAfterwardsIsAir() throws Exception {
        // Through the trace format: a solid block, then the platform forgets (new world, full memory) and its fresh
        // full scan reads air there, so it writes nothing for that cell.
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (TraceWriter writer = new TraceWriter(bytes, "reset", UUID.randomUUID(), "")) {
            writer.traceScan(0L, true, -2, 62, -2, 2, 66, 2);
            writer.traceBlock(0L, 0, 64, 0, 1 << 4);
            writer.traceScan(5 * S, true, 0, 0, 0, 0, -2, 0);
            writer.traceScan(6 * S, false, -2, 62, -2, 2, 66, 2);
        }
        TraceWorld world = new TraceWorld();
        TraceBlockView view = new TraceBlockView(world);
        new TraceReader(new ByteArrayInputStream(bytes.toByteArray())).replay(new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                TraceBlockView.block(world, view, nanos, x, y, z, state);
            }

            @Override
            public void traceScan(long nanos, boolean reset, int x0, int y0, int z0, int x1, int y1, int z1) {
                if (nanos == 5 * S) {
                    view.at(4 * S);
                    assertEquals(1 << 4, view.certainState(0, 64, 0), "settled block before the reset");
                }
                TraceBlockView.scan(world, view, nanos, reset, x0, y0, z0, x1, y1, z1);
            }
        });
        view.at(6 * S + S / 2);
        assertEquals(-1, view.certainState(0, 64, 0), "air read 0.5 s ago is not settled");
        assertEquals(false, view.solid(0, 64, 0, 0L), "the block before the reset is gone");
        view.at(10 * S);
        assertEquals(0, view.certainState(0, 64, 0));
    }
}
