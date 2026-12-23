package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.version.Protocols;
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

    /** {@code w} for a client of {@code protocol}. */
    private static BlockStates of(int protocol, BlockStates w) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return w.state(x, y, z);
            }

            @Override
            public int protocol() {
                return protocol;
            }

            @Override
            public boolean legacy() {
                return Protocols.legacy(protocol);
            }
        };
    }

    private static long[] run(BlockStates w, long seed, int ticks, boolean sneaks) {
        Random r = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.x = 11.0;
        client.y = 1.0;
        client.z = 12.0;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        double sentX = Double.NaN;
        double sentY = 0;
        double sentZ = 0;
        int sinceSent = 0;
        int forward = 0;
        int strafe = 0;
        int hold = 0;
        boolean sneak = false;
        boolean sprint = false;
        t.protocol = w.protocol();
        float yaw = 0;
        long judged = 0;
        long failed = 0;
        long omitted = 0;
        for (int i = 0; i < ticks; i++) {
            if (--hold < 0) {
                boolean move = r.nextInt(3) == 0 || sneaks && r.nextBoolean();
                forward = move ? r.nextInt(3) - 1 : 0;
                strafe = move ? r.nextInt(3) - 1 : 0;
                hold = move ? r.nextInt(4) : r.nextInt(8);
                sneak = sneaks && r.nextInt(3) != 0;
                sprint = sneaks && !sneak && forward == 1;
            }
            yaw += (float) (r.nextGaussian() * 15.0);
            client.yaw = yaw;
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.moveSpeed = sprint ? (float) (0.1D * 1.3D) : 0.1F;
            client.crouched = client.sneaking;
            client.sneaking = sneak;
            t.sneaking = sneak;
            t.sprinting = sprint;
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
        legit(name, seeds, w, false);
    }

    private static void legit(String name, int seeds, BlockStates w, boolean sneaks) {
        long judged = 0;
        long failed = 0;
        long omitted = 0;
        for (long seed = 1; seed <= seeds; seed++) {
            long[] o = run(w, seed, 5000, sneaks);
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

    /** In water a wall also lifts the client, in a position it left out, into a ceiling or past its edge. */
    @Test
    void floodedCeilingEdge() {
        legit("flooded ceiling", 15, (x, y, z) -> {
            if (y == 0 || x < 10 || x > 11 || z < 0 || z >= SIZE) {
                return y < 8 ? 1 << 4 : 0;
            }
            return y == 3 && (z & 1) == 0 ? 1 << 4 : y <= 2 ? 9 << 4 : 0;
        }, true);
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

    /** A lily pad is 0.0156 high: a client that walks off one keeps its position to itself, and jumps from the floor. */
    @Test
    void lilyPadEdge() {
        legit("lily pad", 10, stripes(1, 111 << 4));
        legit("lily pad 1.7", 10, of(Protocols.V1_7_6, stripes(1, 111 << 4)));
    }

    @Test
    void sneakingAtEdges() {
        for (int protocol : new int[] {Protocols.V1_7_6, Protocols.V1_8, 340, 498, 754}) {
            legit("sneaking " + protocol, 10, of(protocol, stripes(1, 1 << 4)), true);
            legit("sneaking on slabs " + protocol, 10, of(protocol, stripes(1, 44 << 4)), true);
        }
    }

    /**
     * From 1.16.2 sneaking holds a jump back above an edge as well. A client that sprints along a wall, jumps and drifts
     * over its top is held at the wall's end; at the top of the jump that tick is too small to be sent, and the motion
     * goes on when it lets go of the key.
     */
    @Test
    void aJumpHeldAtAnEdgeKeepsItsMotion() {
        int held = 0;
        for (int protocol : new int[] {Protocols.V1_8, 340, 498, 754}) {
            BlockStates wall = of(protocol, (x, y, z) -> y == 0 || y == 1 && x < 3 && z < 12 ? 1 << 4 : 0);
            for (int from = 0; from < 100; from++) {
                for (int turn = 1; turn <= 8; turn++) {
                    held += alongTheWall(wall, 4.0D + 0.03D * from, turn, 12);
                }
            }
        }
        assertTrue(held > 20, held + " held");
    }

    /** 1 if a tick held at the wall's end was left out right before the sneak key was released. */
    private static int alongTheWall(BlockStates w, double z, int turn, int jump) {
        PlayerPhysics client = PlayerPhysicsTest.standing(3.31D, 1.0D, z);
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.protocol = w.protocol();
        // Speed II.
        t.walkSpeed = 0.14F;
        t.sprintSpeed = (float) (0.14D * 1.3D);
        double sentX = client.x;
        double sentY = client.y;
        double sentZ = client.z;
        boolean left = false;
        int held = 0;
        for (int i = 0; i < jump + 12; i++) {
            boolean sneak = i >= jump + 3 && !left;
            boolean sprint = i < jump + 3;
            t.yaw = i < jump ? 0.0F : (float) turn;
            client.yaw = t.yaw;
            client.airSprinting = client.sprinting;
            client.sprinting = t.sprinting = sprint;
            client.crouched = client.sneaking;
            client.sneaking = t.sneaking = sneak;
            client.moveSpeed = sprint ? t.sprintSpeed : t.walkSpeed;
            client.tick(w, i < jump + 3 ? 1 : 0, 0, i == jump, false);
            double dx = client.x - sentX;
            double dy = client.y - sentY;
            double dz = client.z - sentZ;
            t.exact = i == 0 || dx * dx + dy * dy + dz * dz > 9.0E-4D;
            if (t.exact) {
                t.x = sentX = client.x;
                t.y = sentY = client.y;
                t.z = sentZ = client.z;
            } else if (i > jump) {
                held += client.edged ? 1 : 0;
                left = true;
            }
            t.onGround = client.onGround;
            predictor.tick(w, t);
            assertTrue(!predictor.judged() || predictor.offset() <= predictor.tolerance(), "protocol " + w.protocol()
                    + " from " + z + " turned " + turn + " tick " + i + " off " + predictor.offset() + " tolerance "
                    + predictor.tolerance());
        }
        return held;
    }
}
