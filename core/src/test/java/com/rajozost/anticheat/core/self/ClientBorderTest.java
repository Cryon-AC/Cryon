package com.rajozost.anticheat.core.self;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ClientBorderTest {

    private static final long MS = 1_000_000L;
    private static final int SIZE = ClientBorder.DEFAULT_SIZE;

    private final ClientBorder border = new ClientBorder();
    private final double[] bounds = new double[8];
    private long now = 1_000 * MS;

    /** One client tick at {@code x, z}, the client having answered up to {@code acked}: its {@link ClientBorder#at}. */
    private int tick(long acked, double x, double z) {
        now += 50 * MS;
        border.tick(now, acked, true, x, z, false);
        return border.at(now, bounds);
    }

    private void initialize(double cx, double cz, double diameter, long seq) {
        border.join(seq - 1);
        border.border(ClientBorder.INITIALIZE, cx, cz, diameter, diameter, 0L, SIZE, seq, now);
    }

    private static double[] exact(double minX, double maxX, double minZ, double maxZ) {
        return new double[] {minX, minX, maxX, maxX, minZ, minZ, maxZ, maxZ};
    }

    @Test
    void notKnownUntilTheClientHandledAnInitialize() {
        assertEquals(ClientBorder.NOT_KNOWN, tick(1, 0, 0));
        initialize(0.5, 0.5, 100, 5);
        assertEquals(ClientBorder.NOT_KNOWN, tick(5, 0, 0));
        assertEquals(ClientBorder.INSIDE, tick(6, 0, 0));
        assertArrayEquals(exact(-49.5, 50.5, -49.5, 50.5), bounds);
        // WorldBorder.contains(BlockPos): the block column lies inside.
        assertEquals(1, ClientBorder.contains(bounds, 50, 0));
        assertEquals(0, ClientBorder.contains(bounds, 51, 0));
        assertEquals(0, ClientBorder.contains(bounds, -51, 0));
        assertEquals(1, ClientBorder.contains(bounds, -50, 0));
        // A join (or a session that missed one): not known again.
        border.join(7);
        assertEquals(ClientBorder.NOT_KNOWN, tick(9, 0, 0));
    }

    @Test
    void theInsideFlagHasOneBlockOfHysteresis() {
        initialize(0.5, 0.5, 100, 5);
        assertEquals(ClientBorder.INSIDE, tick(6, 0, 0));
        // Counted inside until a block beyond the border (maxX 50.5).
        assertEquals(ClientBorder.INSIDE, tick(6, 51.4, 0));
        assertEquals(ClientBorder.OUTSIDE, tick(6, 51.6, 0));
        // Then outside until a block inside it.
        assertEquals(ClientBorder.OUTSIDE, tick(6, 50.0, 0));
        assertEquals(ClientBorder.OUTSIDE, tick(6, 49.6, 0));
        assertEquals(ClientBorder.INSIDE, tick(6, 49.4, 0));
        // Within the unsent movement (0.03) of an edge: either, and the flag is not known after.
        assertEquals(ClientBorder.EITHER, tick(6, 51.49, 0));
        assertEquals(ClientBorder.EITHER, tick(6, 50.0, 0));
        assertEquals(ClientBorder.INSIDE, tick(6, 40.0, 0));
    }

    @Test
    void aSizeOrCenterTheClientMayHaveHandledIsEither() {
        initialize(0.5, 0.5, 100, 5);
        tick(6, 0, 0);
        border.border(ClientBorder.SET_SIZE, 0, 0, 0, 60, 0L, 0, 8, now);
        border.border(ClientBorder.SET_CENTER, 10.5, 0.5, 0, 0, 0L, 0, 8, now);
        assertEquals(ClientBorder.INSIDE, tick(7, 0, 0));
        assertArrayEquals(exact(-49.5, 50.5, -49.5, 50.5), bounds);
        assertEquals(ClientBorder.INSIDE, tick(8, 0, 0));
        // Old, new size, new size and center: the hull.
        assertArrayEquals(new double[] {-49.5, -19.5, 30.5, 50.5, -49.5, -29.5, 30.5, 50.5}, bounds);
        assertEquals(1, ClientBorder.contains(bounds, 30, 0));
        assertEquals(-1, ClientBorder.contains(bounds, 45, 0));
        assertEquals(0, ClientBorder.contains(bounds, 51, 0));
        assertEquals(ClientBorder.INSIDE, tick(9, 0, 0));
        assertArrayEquals(exact(-19.5, 40.5, -29.5, 30.5), bounds);
    }

    @Test
    void aLerpIsARangeFromTheWriteTimeAndTheTicksAfterTheAnswer() {
        initialize(0.5, 0.5, 100, 5);
        tick(6, 0, 0);
        long write = now + 10 * MS;
        border.border(ClientBorder.LERP_SIZE, 0, 0, 100, 50, 10_000L, 0, 8, write);
        // Maybe handled: still or just started.
        assertEquals(ClientBorder.INSIDE, tick(8, 0, 0));
        double started = ClientBorder.diameter(100, 50, 10_000L, (now - write) / MS + 1);
        assertEquals(0.5 + started / 2, bounds[2], 1e-9);
        assertEquals(50.5, bounds[3], 1e-9);
        // Handled: up to ten ticks of the answer's frame may run at once.
        for (int k = 0; k <= 11; k++) {
            tick(9, 0, 0);
        }
        long high = (now - write) / MS + 1;
        assertEquals(0.5 + ClientBorder.diameter(100, 50, 10_000L, high) / 2, bounds[2], 1e-9);
        assertEquals(50.5, bounds[3], 1e-9);
        for (int k = 0; k < 20; k++) {
            tick(9, 0, 0);
        }
        high = (now - write) / MS + 1;
        long low = (31 - 11) * 50L - 1;
        assertEquals(0.5 + ClientBorder.diameter(100, 50, 10_000L, high) / 2, bounds[2], 1e-9);
        assertEquals(0.5 + ClientBorder.diameter(100, 50, 10_000L, low) / 2, bounds[3], 1e-9);
        // Long done: exact.
        for (int k = 0; k < 220; k++) {
            tick(9, 0, 0);
        }
        assertArrayEquals(exact(-24.5, 25.5, -24.5, 25.5), bounds);
    }

    @Test
    void aRespawnMayBeANewWorldWithTheDefaultBorderUntilTheInitialize() {
        initialize(0.5, 0.5, 100, 5);
        tick(6, 70, 0);
        assertEquals(ClientBorder.OUTSIDE, tick(6, 70, 0));
        border.respawn(8);
        // Maybe the new player entity (counted inside), maybe the old one.
        assertEquals(ClientBorder.EITHER, tick(8, 70, 0));
        // The new entity: counted inside; the border either the old one or a new world's default.
        assertEquals(ClientBorder.INSIDE, tick(9, 0, 0));
        assertEquals(-ClientBorder.DEFAULT_SIZE, bounds[0], 0.0);
        assertEquals(50.5, bounds[2], 0.0);
        assertEquals(-1, ClientBorder.contains(bounds, 60, 0));
        border.border(ClientBorder.INITIALIZE, 0.5, 0.5, 100, 100, 0L, SIZE, 10, now);
        assertEquals(ClientBorder.INSIDE, tick(11, 0, 0));
        assertArrayEquals(exact(-49.5, 50.5, -49.5, 50.5), bounds);
    }

    @Test
    void aClientWithoutABorderAndOldTicks() {
        initialize(0.5, 0.5, 100, 5);
        now += 50 * MS;
        border.tick(now, 6, true, 0, 0, true);
        assertEquals(ClientBorder.OUTSIDE, border.at(now, bounds));
    }

    /** The main thread hung: it asks for ticks of seconds ago. */
    @Test
    void aBorderThatStandsStillIsKnownForEveryTickOfALongHang() {
        initialize(0.5, 0.5, 100, 5);
        tick(6, 0, 0);
        long first = now;
        for (int k = 0; k < 20 * ClientBorder.RING; k++) {
            tick(6 + k, 0, 0);
        }
        long last = now;
        border.border(ClientBorder.SET_SIZE, 0, 0, 60, 60, 0L, SIZE, 1000, now);
        assertEquals(ClientBorder.INSIDE, tick(1001, 0, 0));
        assertArrayEquals(exact(-29.5, 30.5, -29.5, 30.5), bounds);
        for (long at = first; at <= last; at += 50 * MS) {
            assertEquals(ClientBorder.INSIDE, border.at(at, bounds));
            assertArrayEquals(exact(-49.5, 50.5, -49.5, 50.5), bounds);
        }
        assertEquals(ClientBorder.NOT_KNOWN, border.at(first - 1, bounds));
        assertEquals(ClientBorder.NOT_KNOWN, border.at(last + 1, bounds));
        assertEquals(ClientBorder.NOT_KNOWN, border.at(now + 1, bounds));
    }

    @Test
    void ofABorderThatMovesTheOldestTicksAreForgotten() {
        initialize(0.5, 0.5, 100, 5);
        border.border(ClientBorder.LERP_SIZE, 0, 0, 100, 50, 60_000L, SIZE, 5, now);
        tick(6, 0, 0);
        long old = now;
        for (int k = 0; k < ClientBorder.RING; k++) {
            tick(6, 0, 0);
        }
        assertEquals(ClientBorder.NOT_KNOWN, border.at(old, bounds));
        assertEquals(ClientBorder.INSIDE, border.at(old + 50 * MS, bounds));
    }

    @Test
    void tooManyPacketsAtOnceAreNotKnownUntilHandledThenExact() {
        initialize(0.5, 0.5, 100, 5);
        tick(6, 0, 0);
        for (int i = 0; i <= ClientBorder.MAX_PENDING; i++) {
            border.border(ClientBorder.SET_CENTER, i, 0.5, 0, 0, 0L, 0, 10 + i, now);
        }
        assertEquals(ClientBorder.NOT_KNOWN, tick(11, 0, 0));
        assertEquals(ClientBorder.INSIDE, tick(11 + ClientBorder.MAX_PENDING, 0, 0));
        assertEquals(ClientBorder.INSIDE, tick(11 + ClientBorder.MAX_PENDING, 0, 0));
        assertEquals(ClientBorder.INSIDE, tick(12 + ClientBorder.MAX_PENDING, 0, 0));
        assertArrayEquals(exact(ClientBorder.MAX_PENDING - 50, ClientBorder.MAX_PENDING + 50, -49.5, 50.5), bounds);
    }
}
