package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The outlines of {@link RayShapes} per release of a ViaVersion client: its own block boxes, the joins it computes itself
 * (1.9-1.12.2) or ViaVersion sends (1.13+), and what depends on a neighbour. Boxes in sixteenths of a block.
 */
class RayShapesVersionTest {

    private static final int[] JOINS_ITSELF = {Protocols.V1_9, 210, 316, 340};
    private static final int[] JOINS_SENT = {Protocols.V1_13, 404, 498, 754, 763, 767, 774};
    private static final int ALL = RayShapes.LINKS_ALL;
    private static final int NONE = RayShapes.LINKS_NONE;

    private static final int AIR = 0;
    private static final int STONE = 1 << 4;
    private static final int FENCE = 85 << 4;
    private static final int PANE = 102 << 4;
    private static final int WALL = 139 << 4;
    private static final int GATE = 107 << 4;
    private static final int STAIRS = 53 << 4;
    private static final int DOOR = 64 << 4;

    private static void assertBoxes(int shape, int protocol, double... sixteenths) {
        double[] boxes = sixteenths.clone();
        for (int i = 0; i < boxes.length; i++) {
            boxes[i] /= 16.0D;
        }
        assertArrayEquals(boxes, shape == RayShapes.NONE ? new double[0] : RayShapes.boxes(shape), 0.0D,
                Protocols.name(protocol));
    }

    @Test
    void aCornerFenceIsOneHullUpTo1_12AndACrossFrom1_13() {
        for (int v : JOINS_ITSELF) {
            assertBoxes(RayShapes.connected(FENCE, FENCE, AIR, AIR, FENCE, v, ALL), v, 6, 0, 0, 16, 16, 10);
        }
        for (int v : JOINS_SENT) {
            assertBoxes(RayShapes.connected(FENCE, FENCE, AIR, AIR, FENCE, v, ALL), v,
                    6, 0, 6, 16, 16, 10, 6, 0, 0, 10, 16, 10);
        }
    }

    @Test
    void withoutSentJoinsA1_13ClientShowsLonePosts() {
        for (int v : JOINS_ITSELF) {
            // The option does not concern these: they join by themselves.
            assertBoxes(RayShapes.connected(FENCE, FENCE, FENCE, AIR, AIR, v, NONE), v, 6, 0, 0, 10, 16, 16);
        }
        for (int v : JOINS_SENT) {
            for (int links : new int[]{NONE, RayShapes.LINKS_DOORS}) {
                assertBoxes(RayShapes.connected(FENCE, FENCE, FENCE, AIR, AIR, v, links), v, 6, 0, 6, 10, 16, 10);
                assertBoxes(RayShapes.connected(PANE, AIR, AIR, PANE, PANE, v, links), v, 7, 0, 7, 9, 16, 9);
                assertBoxes(RayShapes.connected(WALL, WALL, WALL, AIR, AIR, v, links), v, 5, 0, 5, 11, 14, 11);
            }
        }
    }

    @Test
    void aLonePaneIsAPostFrom1_9() {
        assertBoxes(RayShapes.connected(PANE, AIR, AIR, AIR, AIR, Protocols.V1_8, ALL), Protocols.V1_8,
                0, 0, 0, 16, 16, 16);
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertBoxes(RayShapes.connected(PANE, AIR, AIR, AIR, AIR, v, ALL), v, 7, 0, 7, 9, 16, 9);
            assertBoxes(RayShapes.connected(PANE, AIR, AIR, STONE, PANE, v, ALL), v, 0, 0, 7, 16, 16, 9);
        }
    }

    @Test
    void anUnknownNeighbourJoinsNothing() {
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertBoxes(RayShapes.connected(FENCE, -1, AIR, AIR, FENCE, v, ALL), v, 6, 0, 6, 16, 16, 10);
            assertBoxes(RayShapes.connected(PANE, AIR, AIR, AIR, -1, v, ALL), v, 7, 0, 7, 9, 16, 9);
        }
    }

    @Test
    void aCobblestoneWallKeepsItsPostOnlyWhereItCertainlyHasOne() {
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            // A post may be missing in a straight piece and up to 14/16 high: only the middle run counts.
            assertBoxes(RayShapes.connected(WALL, WALL, WALL, AIR, AIR, v, ALL), v, 5, 0, 0, 11, 14, 16);
        }
        // The end of a wall has its post, full height.
        assertBoxes(RayShapes.connected(WALL, WALL, AIR, AIR, AIR, 340, ALL), 340, 4, 0, 0, 12, 16, 12);
        assertBoxes(RayShapes.connected(WALL, WALL, AIR, AIR, AIR, 774, ALL), 774,
                5, 0, 0, 11, 14, 11, 4, 0, 4, 12, 16, 12);
    }

    @Test
    void aGateIsLowerOnlyBesideACobblestoneWall() {
        assertBoxes(RayShapes.gate(GATE, WALL, AIR, Protocols.V1_8), Protocols.V1_8, 0, 0, 6, 16, 16, 10);
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertBoxes(RayShapes.gate(GATE, FENCE, AIR, v), v, 0, 0, 6, 16, 16, 10);
            assertBoxes(RayShapes.gate(GATE, WALL, AIR, v), v, 0, 0, 6, 16, 13, 10);
            assertBoxes(RayShapes.gate(GATE, AIR, -1, v), v, 0, 0, 6, 16, 13, 10);
        }
    }

    @Test
    void aStairsStepIsWholeUnlessTheBlockAheadMayMakeItACorner() {
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertBoxes(RayShapes.stairs(STAIRS, STONE, v), v, 0, 0, 0, 16, 8, 16, 8, 8, 0, 16, 16, 16);
            // Same direction ahead: no corner. A perpendicular one of the other half: none either.
            assertBoxes(RayShapes.stairs(STAIRS, STAIRS, v), v, 0, 0, 0, 16, 8, 16, 8, 8, 0, 16, 16, 16);
            assertBoxes(RayShapes.stairs(STAIRS, STAIRS | 6, v), v, 0, 0, 0, 16, 8, 16, 8, 8, 0, 16, 16, 16);
            assertBoxes(RayShapes.stairs(STAIRS, STAIRS | 2, v), v, 0, 0, 0, 16, 8, 16);
            assertBoxes(RayShapes.stairs(STAIRS, -1, v), v, 0, 0, 0, 16, 8, 16);
        }
        assertEquals(1, RayShapes.stairAhead(STAIRS, false));
        assertEquals(0, RayShapes.stairAhead(STAIRS, true));
        assertEquals(-1, RayShapes.stairAhead(STAIRS | 3, true));
    }

    @Test
    void doorsOfA1_13ClientNeedViaVersionToLinkTheHalves() {
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertBoxes(RayShapes.door(DOOR, DOOR | 8, v, ALL), v, 0, 0, 0, 3, 16, 16);
            assertBoxes(RayShapes.door(DOOR | 4, DOOR | 8, v, ALL), v, 0, 0, 0, 16, 16, 3);
        }
        for (int v : JOINS_SENT) {
            assertBoxes(RayShapes.door(DOOR | 4, DOOR | 8, v, RayShapes.LINKS_DOORS), v, 0, 0, 0, 16, 16, 3);
            // A closed lower half has all it needs; an open one lacks the hinge and an upper one the facing.
            assertBoxes(RayShapes.door(DOOR, DOOR | 8, v, NONE), v, 0, 0, 0, 3, 16, 16);
            assertEquals(RayShapes.NONE, RayShapes.door(DOOR | 4, DOOR | 8, v, NONE));
            assertEquals(RayShapes.NONE, RayShapes.door(DOOR | 8, DOOR, v, NONE));
        }
    }

    @Test
    void flowersAreOffsetFrom1_9AndTallGrassOutlinesDiffer() {
        assertEquals(6, RayShapes.boxes(RayShapes.shape(37 << 4, Protocols.V1_8)).length);
        for (int v : new int[]{Protocols.V1_9, 340, 404, 774}) {
            assertEquals(RayShapes.NONE, RayShapes.shape(37 << 4, v), Protocols.name(v));
        }
        // The cactus fills its block for the ray up to 1.12.2 and is 14/16 wide from 1.13.
        assertBoxes(RayShapes.shape(81 << 4, 340), 340, 0, 0, 0, 16, 16, 16);
        assertBoxes(RayShapes.shape(81 << 4, 404), 404, 1, 0, 1, 15, 16, 15);
    }

    @Test
    void anvilsHaveTheirRealFormFrom1_13AndBedsTheirLegsFrom1_14() {
        assertBoxes(RayShapes.shape(145 << 4, 340), 340, 2, 0, 0, 14, 16, 16);
        assertBoxes(RayShapes.shape(145 << 4, 404), 404, 2, 0, 2, 14, 4, 14, 4, 4, 3, 12, 5, 13, 6, 5, 4, 10, 10, 12,
                3, 10, 0, 13, 16, 16);
        assertBoxes(RayShapes.shape(26 << 4, 404), 404, 0, 0, 0, 16, 9, 16);
        assertBoxes(RayShapes.shape(26 << 4, 498), 498, 0, 3, 0, 16, 9, 16);
    }

    @Test
    void vinesOnSeveralSidesAreTheHullUpTo1_12() {
        assertBoxes(RayShapes.shape(106 << 4 | 9, 340), 340, 0, 0, 0, 16, 16, 16);
        assertBoxes(RayShapes.shape(106 << 4 | 9, 404), 404, 0, 0, 15, 16, 16, 16, 15, 0, 0, 16, 16, 16);
    }
}
