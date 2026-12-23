package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** What the client met in its last move decides its next one, although the block is gone by then or not known. */
class GoneBlocksTest {

    private static final int STONE = 1 << 4;
    private static final int WEB = 30 << 4;
    private static final int LADDER = 65 << 4 | 5;
    private static final int LILY_PAD = 111 << 4;

    private final PlayerPhysics client = new PlayerPhysics();
    private final MovementPredictor predictor = new MovementPredictor();
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();

    @Test
    void aJumpInACobwebDugBeforeTheMove() {
        boolean[] dug = {false};
        BlockStates world = (x, y, z) -> y == 0 ? STONE : y == 1 && !dug[0] ? WEB : 0;
        stand(1.0D);
        for (int i = 0; i < 12; i++) {
            dug[0] = i >= 10;
            tick(world, world, 1, i == 10);
        }
    }

    @Test
    void aClimbOnALadderDugBeforeTheMove() {
        boolean[] dug = {false};
        BlockStates world = (x, y, z) -> y == 0 || x == -1 ? STONE : x == 0 && !dug[0] ? LADDER : 0;
        stand(1.0D);
        client.yaw = 90.0F;
        t.yaw = 90.0F;
        for (int i = 0; i < 30; i++) {
            dug[0] = i >= 25;
            tick(world, world, 1, false);
        }
        assertTrue(client.y > 2.0D);
    }

    /** On a lily pad against a wall: a low block before it that a step would pass, and one the checks do not know. */
    @Test
    void aBlockNotKnownStopsAStepOffALilyPad() {
        BlockStates known = (x, y, z) -> y == 0 ? STONE : y != 1 ? 0 : z < 2 ? LILY_PAD : x == 0 ? 44 << 4 : STONE;
        BlockStates seen = (x, y, z) -> y == 1 && z >= 2 && x == -1 ? BlockStates.UNKNOWN : known.state(x, y, z);
        stand(1.015625D);
        client.x = 0.1D;
        t.x = 0.1D;
        for (int i = 0; i < 14; i++) {
            tick(known, seen, 1, false);
        }
        assertTrue(client.z > 1.6D && client.z < 1.71D, "at the wall: " + client.z);
    }

    private void stand(double y) {
        client.x = 0.5D;
        client.y = y;
        client.z = 0.5D;
        client.onGround = true;
    }

    private void tick(BlockStates world, BlockStates seen, int forward, boolean jump) {
        client.moveSpeed = 0.1F;
        client.tick(world, forward, 0, jump, false);
        t.exact = true;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(seen, t);
        assertEquals(0.0D, predictor.judged() ? Math.max(0.0D, predictor.offset() - predictor.tolerance()) : 0.0D,
                "at " + t.x + " " + t.y + " " + t.z);
    }
}
