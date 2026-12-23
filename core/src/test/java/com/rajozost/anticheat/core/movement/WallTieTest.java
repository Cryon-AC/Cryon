package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

/** Inputs that end alike against a wall and leave different motions: each is followed as it was played. */
class WallTieTest {

    /** A floor, and the corner of the walls from x 0 down and from z 2 up. */
    private static final BlockStates CORNER = new BlockStates() {
        @Override
        public int state(int x, int y, int z) {
            return y == 0 || x < 0 || z > 1 ? 1 << 4 : 0;
        }

        @Override
        public int protocol() {
            return Protocols.V1_21_11;
        }
    };
    /** Half the width (0.6F) of a player: where the wall stops it. */
    private static final double FACE = 0.30000001192092896D;
    private static final int WALKED = 6;

    private PlayerPhysics client;
    private MovementPredictor predictor;
    private final MovementPredictor.Tick t = new MovementPredictor.Tick();
    private float yaw;

    /**
     * Along one wall into the other, 1.18.2+ keeps the motion of a move that wall shortens by less than 1.0E-5. Walking
     * with an item in use would be such a move with one sine table and not with the next, which ends as the client did
     * without one: stopped.
     */
    @Test
    void anItemThatWouldStopShortOfTheWallIsNotFollowedForOneThatWouldNot() {
        for (yaw = 60.0F; yaw < 88.0F; yaw += 0.3F) {
            client = new PlayerPhysics();
            predictor = new MovementPredictor();
            meetsTheWall();
        }
    }

    private void meetsTheWall() {
        double item = walk(50.0D, true);
        double plain = walk(50.0D, false);
        assertTrue(plain < item - 0.01D, "the item slows it");
        client.x = FACE + (50.0D - item) - 0.5E-5D;
        place(client.x);
        for (int i = 0; i < WALKED; i++) {
            tick(1, true);
        }
        assertTrue(predictor.strict());
        assertTrue(client.x > FACE);
        tick(1, true);
        assertEquals(FACE, client.x, 1.0E-12D);
        assertEquals(0.0D, client.motionX, 0.0D);
        assertEquals(0.0D, predictor.offset(), 1.0E-9D, "yaw " + yaw);
        tick(-1, true);
        assertTrue(predictor.judged());
        assertEquals(0.0D, predictor.offset(), 1.0E-9D, "yaw " + yaw);
    }

    /** Where a client that walks at the wall from {@code x} ends, its last tick with or without an item in use. */
    private double walk(double x, boolean item) {
        place(x);
        for (int i = 0; i < WALKED; i++) {
            step(1, false);
        }
        step(1, item);
        return client.x;
    }

    private void place(double x) {
        client.x = x;
        client.y = 1.0D;
        client.z = 2.0D - FACE;
        client.motionX = 0.0D;
        client.motionY = 0.0D;
        client.motionZ = 0.0D;
        client.onGround = true;
        client.placed();
    }

    private void step(int forward, boolean item) {
        client.yaw = yaw;
        client.moveSpeed = 0.1F;
        client.tick(CORNER, forward, 0, false, item);
    }

    private void tick(int forward, boolean itemMaybe) {
        step(forward, false);
        t.protocol = Protocols.V1_21_11;
        t.exact = true;
        t.itemUse = itemMaybe ? 2 : 0;
        t.yaw = client.yaw;
        t.x = client.x;
        t.y = client.y;
        t.z = client.z;
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(CORNER, t);
    }
}
