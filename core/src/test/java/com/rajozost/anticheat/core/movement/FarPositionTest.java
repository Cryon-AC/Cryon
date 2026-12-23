package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * A client may send any position in the world: one thousands of blocks away reads no more blocks than the ways the
 * predictor looks along allow, whatever it knows of the start, and fails a client that walks.
 */
class FarPositionTest {

    private static final int[] PROTOCOLS = {5, 47, 340, 767};
    /** Up to CrasherD's bounds: a position beyond them never reaches the checks. */
    private static final double[] FAR = {20.0, 300.0, 5_000.0, 9.0E5, 2.9E7};
    private static final double MAX_Y = 9.0E5;
    /** Block reads of one tick; about 7,000 at most. */
    private static final int MAX_READS = 20_000;

    private int reads;

    private final BlockStates floor = (x, y, z) -> {
        if (++reads > MAX_READS) {
            throw new IllegalStateException("more than " + MAX_READS + " block reads in one tick");
        }
        return y <= 0 ? 1 << 4 : 0;
    };

    @Test
    void aPositionFarAwayFailsAWalk() {
        assertEquals(PROTOCOLS.length * FAR.length * 40, runs(1.0), "far positions failed");
    }

    @Test
    void aPositionFarAwayAfterLeftOutOnesReadsNoMoreBlocks() {
        runs(0.25);
    }

    private int runs(double walking) {
        int failed = 0;
        for (int protocol : PROTOCOLS) {
            for (double far : FAR) {
                for (int seed = 0; seed < 40; seed++) {
                    failed += run(protocol, seed, far, walking) ? 1 : 0;
                }
            }
        }
        return failed;
    }

    /** Some 35 ticks of a client that walks in {@code walking} of them, one {@code far} away, and 10 from there. */
    private boolean run(int protocol, int seed, double far, double walking) {
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.protocol = protocol;
        client.x = 11.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        t.protocol = protocol;
        double[] off = new double[3];
        boolean caught = false;
        int jump = 30 + r.nextInt(10);
        for (int i = 0; i < jump + 10; i++) {
            client.moveSpeed = 0.1F;
            client.jumpTicks = 0;
            client.tick(floor, r.nextDouble() < walking ? 1 : 0, 0, false, false);
            if (i == jump) {
                int axes = 1 + r.nextInt(7);
                for (int a = 0; a < 3; a++) {
                    double way = a == 1 ? Math.min(far, MAX_Y) : r.nextBoolean() ? far : -far;
                    off[a] = (axes & 1 << a) != 0 ? way : 0.0;
                }
            }
            double x = client.x + off[0];
            double y = client.y + off[1];
            double z = client.z + off[2];
            t.exact = i == 0 || Math.abs(x - t.x) + Math.abs(y - t.y) + Math.abs(z - t.z) > 0.03;
            if (t.exact) {
                t.x = x;
                t.y = y;
                t.z = z;
            }
            t.onGround = client.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            reads = 0;
            predictor.tick(floor, t);
            caught |= i == jump && predictor.judged() && predictor.offset() > predictor.tolerance();
        }
        return caught;
    }

    /**
     * A client that stands beside steps, walls and ice (its positions left out) and then moves farther than it can, over
     * and over: the starts tried around its slack are played from a budget, whatever it does.
     */
    @Test
    void stepsBesideBlocksOverAndOverStayCheap() {
        int[] ids = {0, 0, 44, 1, 79, 0, 53, 85, 0, 30};
        BlockStates rough = (x, y, z) -> {
            reads++;
            return y <= 0 ? 1 << 4 : y == 1 ? ids[Math.floorMod(x * 7 + z * 3, ids.length)] << 4 : 0;
        };
        long worst = 0;
        for (int protocol : PROTOCOLS) {
            for (int seed = 0; seed < 4; seed++) {
                Random r = new Random(seed);
                MovementPredictor predictor = new MovementPredictor();
                MovementPredictor.Tick t = new MovementPredictor.Tick();
                t.protocol = protocol;
                double x = 11.5 + 0.2 * r.nextGaussian();
                double z = 12.5 + 0.2 * r.nextGaussian();
                long all = 0;
                int ticks = 500;
                for (int i = 0; i < ticks; i++) {
                    t.exact = i % 3 == 0;
                    if (t.exact) {
                        x += (r.nextBoolean() ? 1 : -1) * (0.15 + 0.2 * r.nextDouble());
                        z += (r.nextBoolean() ? 1 : -1) * (0.15 + 0.2 * r.nextDouble());
                        t.x = x;
                        t.y = 1.0;
                        t.z = z;
                    }
                    t.itemUse = 2;
                    t.speedEither = true;
                    t.onGround = true;
                    t.walkSpeed = 0.1F;
                    t.sprintSpeed = (float) (0.1D * 1.3D);
                    reads = 0;
                    predictor.tick(rough, t);
                    all += reads;
                }
                worst = Math.max(worst, all / ticks);
            }
        }
        assertTrue(worst < 12_000, worst + " block reads a tick");
    }
}
