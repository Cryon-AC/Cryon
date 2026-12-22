package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static com.rajozost.anticheat.core.movement.ModernJoinsTest.Cells;
import static com.rajozost.anticheat.core.movement.ModernJoinsTest.VIA;
import static com.rajozost.anticheat.core.movement.ModernJoinsTest.boxes;
import static com.rajozost.anticheat.core.movement.ModernJoinsTest.shape;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * Stairs, chests, doors, trapdoors and farmland of 1.9+ clients ({@link BlockShapes} through {@link ModernBlocks}): each
 * release's shape, and uncertain where the 1.13+ shape depends on ViaVersion's joins and they are not known.
 */
class ModernShapesTest {

    static final int[] RELEASES = {Protocols.V1_9, Protocols.V1_10, Protocols.V1_11, 340, Protocols.V1_13,
        Protocols.V1_14, Protocols.V1_16_2, Protocols.V1_20_5, Protocols.V1_21_11};
    static final int UNCERTAIN_ANY = -1;
    static final String UNCERTAIN = "uncertain";

    /** Oak stairs: facing 0 east, 1 west, 2 south, 3 north; 4 upside down. */
    static int stairs(int meta) {
        return 53 << 4 | meta;
    }

    @Test
    void straightStairsAreTheSameEverywhere() {
        // Bottom stairs facing east alone: the slab and the east half.
        Cells c = new Cells().put(0, 0, 0, stairs(0));
        String straight = boxes("0.0 0.0 0.0 1.0 0.5 1.0", "0.5 0.5 0.0 1.0 1.0 1.0");
        for (int p : RELEASES) {
            assertEquals(straight, shape(c, p, VIA), Protocols.name(p));
            assertEquals(straight, shape(c, p, 0), Protocols.name(p) + " joins unknown");
        }
        // A stair behind it facing the same way keeps it straight too.
        c.put(1, 0, 0, stairs(0));
        assertEquals(straight, shape(c, Protocols.V1_21_11, 0));
    }

    @Test
    void stairCornersNeedViaVersionsJoinsFrom113() {
        // Facing east with a stair facing north behind it: an outer corner (1.12's getStairsShape, ViaVersion's
        // StairConnectionHandler); facing east with one facing north in front: an inner corner.
        Cells outer = new Cells().put(0, 0, 0, stairs(0)).put(1, 0, 0, stairs(3));
        Cells inner = new Cells().put(0, 0, 0, stairs(0)).put(-1, 0, 0, stairs(3));
        String outerShape = shape(outer, 340, VIA);
        String innerShape = shape(inner, 340, VIA);
        assertEquals(boxes("0.0 0.0 0.0 1.0 0.5 1.0", "0.5 0.5 0.0 1.0 1.0 0.5"), outerShape);
        assertEquals(3, innerShape.split("\\|").length, innerShape);
        for (int p : RELEASES) {
            assertEquals(outerShape, shape(outer, p, VIA), Protocols.name(p));
            assertEquals(innerShape, shape(inner, p, VIA), Protocols.name(p));
            String expected = p >= Protocols.V1_13 ? UNCERTAIN : outerShape;
            assertEquals(expected, shape(outer, p, 0), Protocols.name(p) + " joins unknown");
            assertEquals(p >= Protocols.V1_13 ? UNCERTAIN : innerShape, shape(inner, p, 0), Protocols.name(p));
        }
        // Data ViaVersion does not map: another block on 1.13+.
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(stairs(9), Protocols.V1_13));
        assertEquals(stairs(9), ModernBlocks.map(stairs(9), 340));
    }

    @Test
    void chestsHaveTheirOwnBoundsFrom19() {
        String single = boxes("0.0625 0.0 0.0625 0.9375 0.875 0.9375");
        Cells alone = new Cells().put(0, 0, 0, 54 << 4 | 2);
        // Facing south, joined to the east: across the join, as ViaVersion joins it.
        Cells across = new Cells().put(0, 0, 0, 54 << 4 | 3).put(1, 0, 0, 54 << 4 | 3);
        // Facing west, joined to the east: along the join, which ViaVersion turns the other way.
        Cells along = new Cells().put(0, 0, 0, 54 << 4 | 4).put(1, 0, 0, 54 << 4 | 4);
        // A trapped chest beside a chest does not join.
        Cells mixed = new Cells().put(0, 0, 0, 54 << 4 | 3).put(1, 0, 0, 146 << 4 | 3);
        String east = boxes("0.0625 0.0 0.0625 1.0 0.875 0.9375");
        for (int p : RELEASES) {
            assertEquals(single, shape(alone, p, 0), Protocols.name(p));
            assertEquals(single, shape(mixed, p, 0), Protocols.name(p));
            assertEquals(east, shape(across, p, VIA), Protocols.name(p));
            assertEquals(p >= Protocols.V1_13 ? UNCERTAIN : east, shape(across, p, 0), Protocols.name(p));
            assertEquals(p >= Protocols.V1_13 ? UNCERTAIN : east, shape(along, p, VIA), Protocols.name(p));
        }
        // 1.8 shares one bounds between all chests (BlockStates#sharedBounds); 1.9+ never asks for it.
        Cells ender = new Cells().put(0, 0, 0, 130 << 4 | 2);
        assertEquals(single, shape(ender, Protocols.V1_21_11, 0));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(54 << 4, Protocols.V1_13));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(130 << 4 | 1, Protocols.V1_14));
        assertEquals(54 << 4, ModernBlocks.map(54 << 4, 340));
    }

    @Test
    void doorsFollowBothHalvesOfOneDoor() {
        double f = 0.1875;
        // Facing east, open, hinge on the right (the upper half's data 9): the south side.
        Cells open = new Cells().put(0, 0, 0, 64 << 4 | 4).put(0, 1, 0, 64 << 4 | 9);
        String south = boxes("0.0 0.0 " + (1 - f) + " 1.0 1.0 1.0");
        // Facing north, closed: the south side too; the upper half's no-join state is east and closed (west side).
        Cells closed = new Cells().put(0, 0, 0, 64 << 4 | 3).put(0, 1, 0, 64 << 4 | 8);
        for (int p : RELEASES) {
            assertEquals(south, shape(open, p, VIA), Protocols.name(p));
            // The lower half without joins has the right hinge: open to the south as well.
            assertEquals(south, shape(open, p, 0), Protocols.name(p));
            assertEquals(south, shape(closed, p, 0), Protocols.name(p));
        }
        // The upper halves: on 1.13+ without joins only a door whose box is the west side is known.
        Cells upper = new Cells().put(0, 0, 0, 64 << 4 | 9).put(0, -1, 0, 64 << 4 | 4);
        Cells upperWest = new Cells().put(0, 0, 0, 64 << 4 | 8).put(0, -1, 0, 64 << 4);
        String west = boxes("0.0 0.0 0.0 " + f + " 1.0 1.0");
        for (int p : RELEASES) {
            assertEquals(south, shape(upper, p, VIA), Protocols.name(p));
            assertEquals(p >= Protocols.V1_13 ? UNCERTAIN : south, shape(upper, p, 0), Protocols.name(p));
            assertEquals(west, shape(upperWest, p, 0), Protocols.name(p));
        }
        // Open with the left hinge: the lower half's no-join state has the right one.
        Cells left = new Cells().put(0, 0, 0, 64 << 4 | 4).put(0, 1, 0, 64 << 4 | 8);
        assertEquals(UNCERTAIN, shape(left, Protocols.V1_13, 0));
        assertNotEquals(UNCERTAIN, shape(left, Protocols.V1_13, VIA));
        assertNotEquals(UNCERTAIN, shape(left, 340, 0));
        // Halves of two doors (an oak lower half under an iron upper half), or half a door: not followed.
        Cells mixed = new Cells().put(0, 0, 0, 64 << 4 | 4).put(0, 1, 0, 71 << 4 | 9);
        Cells half = new Cells().put(0, 0, 0, 64 << 4 | 4);
        for (int p : RELEASES) {
            assertEquals(UNCERTAIN, shape(mixed, p, VIA), Protocols.name(p));
            assertEquals(UNCERTAIN, shape(half, p, VIA), Protocols.name(p));
        }
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(64 << 4 | 12, Protocols.V1_13));
    }

    @Test
    void trapdoorsAreTheSameEverywhereExceptOpenOverALadder() {
        double f = 0.1875;
        for (int p : RELEASES) {
            assertEquals(boxes("0.0 0.0 0.0 1.0 " + f + " 1.0"), shape(new Cells().put(0, 0, 0, 96 << 4), p, 0));
            assertEquals(boxes("0.0 " + (1 - f) + " 0.0 1.0 1.0 1.0"),
                    shape(new Cells().put(0, 0, 0, 167 << 4 | 8), p, 0));
            // Open facing east (data 7): the west side.
            assertEquals(boxes("0.0 0.0 0.0 " + f + " 1.0 1.0"), shape(new Cells().put(0, 0, 0, 96 << 4 | 7), p, 0));
            // Open over a ladder it may be climbed as one (1.9+): not played.
            Cells ladder = new Cells().put(0, 0, 0, 96 << 4 | 7).put(0, -1, 0, 65 << 4 | 5);
            assertEquals(BlockStates.UNKNOWN, new ModernBlocks().of(ladder, p, VIA).state(0, 0, 0), Protocols.name(p));
            // Closed over a ladder it is not.
            Cells shut = new Cells().put(0, 0, 0, 96 << 4 | 3).put(0, -1, 0, 65 << 4 | 5);
            assertEquals(96 << 4 | 3, new ModernBlocks().of(shut, p, VIA).state(0, 0, 0), Protocols.name(p));
        }
    }

    @Test
    void farmlandIs15Of16HighFrom111() {
        Cells c = new Cells().put(0, 0, 0, 60 << 4 | 7);
        assertEquals(boxes("0.0 0.0 0.0 1.0 1.0 1.0"), shape(c, Protocols.V1_9, 0));
        assertEquals(UNCERTAIN, shape(c, Protocols.V1_10, 0));
        for (int p : new int[] {Protocols.V1_11, 340, Protocols.V1_13, Protocols.V1_21_11}) {
            assertEquals(boxes("0.0 0.0 0.0 1.0 0.9375 1.0"), shape(c, p, 0), Protocols.name(p));
        }
        assertEquals(true, BlockShapes.fullCube(60, Protocols.V1_9));
        assertEquals(false, BlockShapes.fullCube(60, Protocols.V1_10));
        assertEquals(true, BlockShapes.fullCube(1, Protocols.V1_21_11));
        assertEquals(BlockStates.UNKNOWN, ModernBlocks.map(60 << 4 | 8, Protocols.V1_13));
    }

    /**
     * The sides {@code BlockState.isFaceSturdy} gives for each data value (bits: 1 north, 2 east, 4 south, 8 west), read
     * from the 1.14.4, 1.16.5, 1.18.2, 1.20.4, 1.21.4 and 1.21.11 clients.
     */
    @Test
    void sturdySidesAreTheClients() {
        int[] releases = {498, 754, 758, 765, 769, 774};
        int[] all = {15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15, 15};
        int[] none = new int[16];
        int x = -1; // no such data
        for (int p : releases) {
            boolean from116 = p >= Protocols.V1_16;
            for (int id : new int[] {1, 20, 165, 174}) {
                assertSides(p, id, all);
            }
            for (int id : new int[] {8, 30, 44, 106, 171}) {
                assertSides(p, id, none);
            }
            assertSides(p, 53, new int[] {2, 8, 4, 1, 2, 8, 4, 1, x, x, x, x, x, x, x, x});
            assertSides(p, 65, new int[] {x, x, 4, 1, 2, 8, x, x, x, x, x, x, x, x, x, x});
            assertSides(p, 78, from116 ? new int[] {0, 0, 0, 0, 0, 0, 0, 15, 0, 0, 0, 0, 0, 0, 0, 15} : none);
            assertSides(p, 88, from116 ? all : none);
        }
    }

    private static void assertSides(int protocol, int id, int[] expected) {
        BoxList boxes = new BoxList();
        ModernBlocks view = new ModernBlocks();
        int[] sides = new int[16];
        for (int meta = 0; meta < 16; meta++) {
            if (expected[meta] < 0) {
                sides[meta] = expected[meta];
                continue;
            }
            BlockStates w = view.of(new Cells().put(0, 0, 0, id << 4 | meta), protocol, VIA);
            for (int d = 0; d < 4; d++) {
                boxes.clear();
                if (BlockShapes.sturdySide(w, 0, 0, 0, id, meta, d, boxes)) {
                    sides[meta] |= 1 << d;
                }
                assertFalse(boxes.uncertain(), Protocols.name(protocol) + " " + id + ":" + meta);
            }
        }
        assertArrayEquals(expected, sides, Protocols.name(protocol) + " " + id);
    }
}
