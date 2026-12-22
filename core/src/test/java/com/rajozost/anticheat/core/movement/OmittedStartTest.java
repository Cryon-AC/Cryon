package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * A 1.8.9 client that taps its keys beside edges, so it often jumps or walks on from a position it left out (within 0.03
 * of the last one sent): a ceiling's or a slab's edge inside that distance decides whether the head hits, or the step is
 * taken.
 */
class OmittedStartTest {

    private static final int SIZE = 24;

    /** Stripes along x, two blocks wide and two apart, of {@code state} at height {@code y} over a stone floor. */
    private static BlockStates stripes(int y, int state) {
        return (bx, by, bz) -> {
            if (by == 0 || bx < 0 || bz < 0 || bx >= SIZE || bz >= SIZE) {
                return by < 8 ? 1 << 4 : 0;
            }
            return by == y && (bx & 2) == 0 ? state : 0;
        };
    }

    private static long[] run(BlockStates w, long seed, int ticks) {
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 11.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        int hold = 0;
        float yaw = 0;
        long judged = 0;
        long failed = 0;
        long omitted = 0;
        for (int i = 0; i < ticks; i++) {
            if (--hold < 0) {
                boolean move = r.nextInt(3) == 0;
                forward = move ? r.nextInt(3) - 1 : 0;
                strafe = move ? r.nextInt(3) - 1 : 0;
                hold = move ? r.nextInt(4) : r.nextInt(8);
            }
            yaw += (float) (r.nextGaussian() * 15.0);
            client.yaw = yaw;
            client.airSprinting = false;
            client.sprinting = false;
            client.moveSpeed = 0.1F;
            client.jumpTicks = 0;
            client.tick(w, forward, strafe, r.nextInt(6) == 0, false);
            sinceSent++;
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            t.exact = Double.isNaN(sentX) || dx * dx + dy * dy + dz * dz > 9.0E-4D || sinceSent >= 20;
            if (t.exact) {
                sentX = client.x;
                sentY = client.y;
                sentZ = client.z;
                sinceSent = 0;
            } else {
                omitted++;
            }
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = yaw;
            t.onGround = client.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(w, t);
            if (predictor.judged()) {
                judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    failed++;
                    System.out.println(String.format("seed %d tick %d off %.5f (tolerance %.5f): sent %.4f %.4f %.4f, "
                                    + "predicted %.4f %.4f %.4f", seed, i, predictor.offset(), predictor.tolerance(), t.x,
                            t.y, t.z, predictor.predictedX(), predictor.predictedY(), predictor.predictedZ()));
                }
            }
        }
        return new long[] {judged, failed, omitted};
    }

    private static void legit(String name, int seeds, BlockStates w) {
        long judged = 0;
        long failed = 0;
        long omitted = 0;
        for (long seed = 1; seed <= seeds; seed++) {
            long[] o = run(w, seed, 5000);
            judged += o[0];
            failed += o[1];
            omitted += o[2];
        }
        System.out.println(name + " judged " + judged + " failed " + failed + " omitted " + omitted);
        assertTrue(judged > 10_000, name + " judged " + judged);
        assertEquals(0, failed, name);
    }

    /** A corridor three wide with such a ceiling, so the client also presses against walls. */
    private static BlockStates corridor(int y, int state) {
        return (bx, by, bz) -> {
            if (by == 0 || bx < 10 || bx > 12 || bz < 0 || bz >= SIZE) {
                return by < 8 ? 1 << 4 : 0;
            }
            return by == y && (bz & 2) == 0 ? state : 0;
        };
    }

    /** Seed 29 jumps at 14.303, clear of the ceiling, where the closest tick stands at 14.298: until 2026-12-22 a failure. */
    @Test
    void corridorCeilingEdge() {
        legit("corridor ceiling", 40, corridor(3, 1 << 4));
        legit("corridor trapdoor", 10, corridor(2, 96 << 4 | 8));
    }

    @Test
    void corridorStepEdge() {
        legit("corridor slab", 10, corridor(1, 44 << 4));
        legit("corridor block", 10, corridor(1, 1 << 4));
    }

    @Test
    void ceilingEdge() {
        legit("ceiling", 10, stripes(3, 1 << 4));
    }

    @Test
    void trapdoorCeilingEdge() {
        legit("trapdoor", 10, stripes(2, 96 << 4 | 8));
    }

    @Test
    void slabEdge() {
        legit("slab", 10, stripes(1, 44 << 4));
    }

    @Test
    void blockEdge() {
        legit("block", 10, stripes(1, 1 << 4));
    }
}
