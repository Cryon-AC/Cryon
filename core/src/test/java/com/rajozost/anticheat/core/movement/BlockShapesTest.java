package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Collision boxes checked against the 1.8.9 client's block classes: which neighbours fences, walls and panes join
 * (Material.isOpaque + isFullCube vs. isFullBlock), the float arithmetic of cactus, cake and fence gates, and the shapes
 * of cocoa pods and piston heads.
 */
class BlockShapesTest {

    private static PlayerPhysicsTest.World air() {
        PlayerPhysicsTest.World w = new PlayerPhysicsTest.World();
        // Lift everything above the stone floor.
        return w;
    }

    private static BoxList collect(BlockStates w, int x, int y, int z) {
        BoxList out = new BoxList();
        BlockShapes.collect(w, x, y, z, x - 2, y - 2, z - 2, x + 3, y + 3, z + 3, out);
        return out;
    }

    /** True if the fence at (0, 100, 0) reaches out to its east side (x up to 1). */
    private static boolean fenceJoinsEast(int neighbourId) {
        PlayerPhysicsTest.World w = air().put(0, 100, 0, 85, 0).put(1, 100, 0, neighbourId, 0);
        BoxList b = collect(w, 0, 100, 0);
        assertFalse(b.uncertain());
        for (int i = 0; i < b.size(); i++) {
            if (b.maxX(i) == 1.0) {
                return true;
            }
        }
        return false;
    }

    @Test
    void fencesJoinOpaqueFullCubesByMaterial() {
        // BlockFence.canConnectTo: material opaque and isFullCube, not gourd, not barrier.
        assertTrue(fenceJoinsEast(1));
        assertTrue(fenceJoinsEast(88), "soul sand: sand material, does not override isFullCube");
        assertTrue(fenceJoinsEast(165), "slime: clay material, BlockBreakable only overrides isOpaqueCube");
        assertTrue(fenceJoinsEast(174), "packed ice is not translucent");
        assertTrue(fenceJoinsEast(52), "spawner: rock, only isOpaqueCube is false");
        assertTrue(fenceJoinsEast(120), "end portal frame: rock, isFullCube not overridden");
        assertFalse(fenceJoinsEast(20), "glass is translucent");
        assertFalse(fenceJoinsEast(79), "ice is translucent");
        assertFalse(fenceJoinsEast(89), "glowstone is glass material");
        assertFalse(fenceJoinsEast(86), "pumpkin is a gourd");
        assertFalse(fenceJoinsEast(166), "barrier never");
        assertFalse(fenceJoinsEast(60), "farmland is not a full cube");
        assertFalse(fenceJoinsEast(29), "piston base overrides isFullCube");
    }

    /** True if the pane at (0, 100, 0) has an arm to the east only (x from 0.5 to 1). */
    private static boolean paneJoinsEast(int neighbourId) {
        PlayerPhysicsTest.World w = air().put(0, 100, 0, 102, 0).put(1, 100, 0, neighbourId, 0);
        BoxList b = collect(w, 0, 100, 0);
        assertFalse(b.uncertain());
        for (int i = 0; i < b.size(); i++) {
            if (b.minX(i) == 0.5 && b.maxX(i) == 1.0) {
                return true;
            }
        }
        return false;
    }

    @Test
    void panesJoinFullBlocks() {
        // BlockPane.canPaneConnectToBlock: isFullBlock() (isOpaqueCube when constructed), glass, panes.
        assertTrue(paneJoinsEast(1));
        assertTrue(paneJoinsEast(18), "leaves: !fancyGraphics is true while Block's constructor runs");
        assertTrue(paneJoinsEast(89), "glowstone does not override isOpaqueCube");
        assertTrue(paneJoinsEast(46), "TNT");
        assertTrue(paneJoinsEast(86), "pumpkin");
        assertTrue(paneJoinsEast(88), "soul sand");
        assertTrue(paneJoinsEast(20), "glass by name");
        assertFalse(paneJoinsEast(79), "ice is BlockBreakable");
        assertFalse(paneJoinsEast(165), "slime is BlockBreakable");
        assertFalse(paneJoinsEast(52), "spawner");
        assertFalse(paneJoinsEast(166), "barrier");
        assertFalse(paneJoinsEast(60), "farmland");
    }

    @Test
    void cactusCakeAndGatesUseFloatArithmeticOnThePosition() {
        int far = 3_000_001; // floats are 0.25 apart here
        PlayerPhysicsTest.World w = air().put(far, 100, far, 81, 0);
        BoxList b = collect(w, far, 100, far);
        assertEquals(1, b.size());
        assertEquals((double) ((float) far + 0.0625F), b.minX(0), 0.0);
        assertEquals((double) ((float) (far + 1) - 0.0625F), b.maxX(0), 0.0);
        assertEquals(100.0, b.minY(0), 0.0);
        assertEquals(100.9375, b.maxY(0), 0.0);

        w = air().put(far, 100, 0, 107, 1); // gate facing west: thin along x
        b = collect(w, far, 100, 0);
        assertEquals(1, b.size());
        assertEquals((double) ((float) far + 0.375F), b.minX(0), 0.0);
        assertEquals((double) ((float) far + 0.625F), b.maxX(0), 0.0);
        assertEquals(101.5, b.maxY(0), 0.0);

        w = air().put(5, 100, 5, 92, 3); // cake with 3 bites
        b = collect(w, 5, 100, 5);
        assertEquals(5 + 7.0 / 16.0, b.minX(0), 0.0);
        assertEquals(100.5, b.maxY(0), 0.0);
    }

    @Test
    void cocoaGrowsWithAge() {
        // Age 2 (meta 8), facing south (meta & 3 == 0): j 8, k 9, f 4.
        BoxList b = collect(air().put(0, 100, 0, 127, 8), 0, 100, 0);
        assertFalse(b.uncertain());
        assertEquals(1, b.size());
        assertEquals(0.25, b.minX(0), 0.0);
        assertEquals(100 + 3.0 / 16.0, b.minY(0), 0.0);
        assertEquals(7.0 / 16.0, b.minZ(0), 0.0);
        assertEquals(0.75, b.maxX(0), 0.0);
        assertEquals(100.75, b.maxY(0), 0.0);
        assertEquals(0.9375, b.maxZ(0), 0.0);
    }

    @Test
    void pistonHeadIsPlatePlusArm() {
        // Facing up (meta 1): plate on top, arm below it.
        BoxList b = collect(air().put(0, 100, 0, 34, 1), 0, 100, 0);
        assertFalse(b.uncertain());
        assertEquals(2, b.size());
        assertEquals(100.75, b.minY(0), 0.0);
        assertEquals(0.375, b.minX(1), 0.0);
        assertEquals(100.75, b.maxY(1), 0.0);
        // A head without a facing (meta 6) uses whatever bounds the class last held: not known.
        assertTrue(collect(air().put(0, 100, 0, 34, 6), 0, 100, 0).uncertain());
    }
}
