package com.rajozost.anticheat.core.check.killaura;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WallGeometryTest {

    private final Set<Long> solid = new HashSet<>();
    private final BlockView view = (x, y, z, acked) -> solid.contains(key(x, y, z));

    private static long key(int x, int y, int z) {
        return ((long) x & 0x1FFFFF) << 42 | ((long) y & 0x1FFFFF) << 21 | ((long) z & 0x1FFFFF);
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    solid.add(key(x, y, z));
                }
            }
        }
    }

    /** Eye points of a player standing at (x, y, z), with a little position slack. */
    private static double[] eye(double x, double y, double z) {
        double e = 1.62D;
        return new double[]{x - 0.001, y + e - 0.001, z - 0.001, x + 0.001, y + e + 0.001, z + 0.001};
    }

    /** A player's box standing at (x, y, z), grown by the collision border. */
    private static double[] player(double x, double y, double z) {
        return new double[]{x - 0.4, y - 0.1, z - 0.4, x + 0.4, y + 1.9, z + 0.4};
    }

    private String plane(double[] eye, double[] target) {
        long p = WallGeometry.blockingPlane(eye, target, view, 0L);
        return p == WallGeometry.NONE ? "none" : WallGeometry.describe(p);
    }

    @Test
    void fullWallBetweenBlocks() {
        fill(2, 62, -3, 2, 68, 3);
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void wallOnTheOtherSideBlocks() {
        fill(-2, 62, -3, -2, 68, 3);
        assertEquals("x=-1 (-)", plane(eye(0.5, 64, 0.5), player(-2.5, 64, 0.5)));
    }

    @Test
    void aFoundPlaneHoldsUntilOneOfItsBlocksGoes() {
        fill(-2, 62, -3, -2, 68, 3);
        double[] eye = eye(0.5, 64, 0.5);
        double[] target = player(-2.5, 64, 0.5);
        long p = WallGeometry.blockingPlane(eye, target, view, 0L);
        assertTrue(WallGeometry.holds(eye, target, p, view, 0L));
        solid.remove(key(-2, 65, 0));
        assertFalse(WallGeometry.holds(eye, target, p, view, 0L));
    }

    @Test
    void oneMissingBlockOnTheLineOfSightOpensTheWall() {
        fill(2, 62, -3, 2, 68, 3);
        solid.remove(key(2, 65, 0));
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void blocksAwayFromTheLineOfSightDoNotMatter() {
        fill(2, 64, 0, 2, 65, 0);
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void wallBehindTheTargetDoesNotBlock() {
        fill(5, 62, -3, 5, 68, 3);
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 0.5)));
    }

    @Test
    void floorBetweenBlocks() {
        fill(-3, 67, -3, 3, 67, 3);
        assertEquals("y=68 (-)", plane(eye(0.5, 69, 0.5), player(0.5, 64, 0.5)));
    }

    @Test
    void eyeInsideTheWallBlockIsNotProven() {
        // The player's eye is in the wall's own layer (standing against it with the position uncertain).
        fill(2, 62, -3, 2, 68, 3);
        double[] eye = {1.95, 65.6, 0.4, 2.05, 65.7, 0.6};
        assertEquals("none", plane(eye, player(3.5, 64, 0.5)));
    }

    @Test
    void diagonalWallIsNotProven() {
        // A staircase of single blocks across the line of sight: it blocks, but no one layer of it covers every line,
        // so nothing is proven (a missed detection, never a false flag).
        for (int i = -3; i <= 7; i++) {
            fill(i, 62, 4 - i, i, 68, 4 - i);
        }
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(3.5, 64, 3.5)));
    }

    @Test
    void targetReachingInFrontOfTheWallIsNotProven() {
        fill(2, 62, -3, 2, 68, 3);
        // Right behind a one block thick wall: the grown box starts at x 2.9, beyond the plane x = 2.
        assertEquals("x=2 (+)", plane(eye(0.5, 64, 0.5), player(3.3, 64, 0.5)));
        // A box that reaches in front of the plane is not behind the wall.
        assertEquals("none", plane(eye(0.5, 64, 0.5), player(2.3, 64, 0.5)));
    }

    @Test
    void hugeCrossingAreasAreNotProven() {
        fill(1, 0, -40, 1, 127, 40);
        double[] wide = {2.0, 40.0, -30.0, 30.0, 90.0, 30.0};
        assertEquals("none", plane(eye(0.5, 64, 0.5), wide));
    }

    @Test
    void maxDistanceIsBetweenTheFarthestCorners() {
        double[] a = {0, 0, 0, 1, 1, 1};
        double[] b = {3, 0, 0, 4, 1, 1};
        assertEquals(Math.sqrt(16 + 1 + 1), WallGeometry.maxDistance(a, b), 1e-12);
        assertEquals(Math.sqrt(16 + 1 + 1), WallGeometry.maxDistance(b, a), 1e-12);
    }
}
