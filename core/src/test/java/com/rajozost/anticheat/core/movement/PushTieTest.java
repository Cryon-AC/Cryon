package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A 1.8 client pushes itself out of a full cube towards the nearest open side. Between two that are as near, the last
 * bit of its position decides, which it does not have to share with the one it sent.
 */
class PushTieTest {

    private static final int STONE = 1 << 4;

    private int misses;
    private int judged;

    @Test
    void theFirstOfTwoSidesAsNearIsPushedTo() {
        PlayerPhysics p = new PlayerPhysics();
        p.x = 0.5D;
        p.y = 1.0D;
        p.z = 0.5D;
        p.tick(cube(0, 0), 0, 0, false, false);
        assertEquals(0.5D + (double) 0.1F, p.x);
        assertEquals(0.5D, p.z);
        assertEquals(4, p.around.ties);
    }

    @Test
    void aClientPushedToEitherSideIsFollowed() {
        for (int corner = 0; corner < 4; corner++) {
            double x = (corner & 1) == 0 ? 0.075D : 0.925D;
            double z = (corner & 2) == 0 ? 0.075D : 0.925D;
            BlockStates cube = cube((corner & 1) == 0 ? -1 : 1, (corner & 2) == 0 ? -1 : 1);
            for (int way = 0; way < 2; way++) {
                walk(x, z, way == 0 ? 0.1D : 0.0D, way == 0 ? 0.0D : 0.1D, cube);
                assertEquals(0, misses, "corner " + corner + " way " + way);
                assertTrue(judged > 30, "judged " + judged);
            }
        }
    }

    @Test
    void aClientThatIsPushedFartherFails() {
        walk(0.925D, 0.925D, 0.12D, 0.0D, cube(1, 1));
        assertEquals(1, misses);
    }

    /** A floor, and one block on it. */
    private static BlockStates cube(int cx, int cz) {
        return (x, y, z) -> y == 0 || x == cx && y == 1 && z == cz ? STONE : 0;
    }

    /** Stands, and is pushed by this much (away from the cube) when it appears. */
    private void walk(double x, double z, double pushX, double pushZ, BlockStates cube) {
        misses = 0;
        judged = 0;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        t.onGround = true;
        t.y = 1.0D;
        for (int i = 0; i < 41; i++) {
            boolean pushed = i == 40;
            t.exact = i % 20 == 0;
            t.x = x + (pushed ? (x < 0.5D ? pushX : -pushX) : 0.0D);
            t.z = z + (pushed ? (z < 0.5D ? pushZ : -pushZ) : 0.0D);
            predictor.tick(pushed ? cube : (bx, by, bz) -> by == 0 ? STONE : 0, t);
            judged += predictor.judged() ? 1 : 0;
            misses += predictor.judged() && predictor.offset() > predictor.tolerance() ? 1 : 0;
        }
    }
}
