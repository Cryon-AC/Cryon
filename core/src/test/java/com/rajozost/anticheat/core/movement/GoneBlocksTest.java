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
    /** A tick that moves less than 0.03 is sent without its position. */
    private boolean leavesOut;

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

    /** The motion after the bump is the ceiling's, also for the rule that looks at the height alone. */
    @Test
    void aCeilingDugRightAfterTheBump() {
        for (int ceiling : new int[] {STONE, 44 << 4 | 8}) {
            for (int gone = 9; gone < 16; gone++) {
                GoneBlocksTest run = new GoneBlocksTest();
                int from = gone;
                int[] now = {0};
                BlockStates world = (x, y, z) -> y == 0 ? STONE : y == 3 && now[0] < from ? ceiling : 0;
                run.stand(1.0D);
                for (; now[0] < 24; now[0]++) {
                    run.tick(world, world, 0, now[0] == 8);
                }
            }
        }
    }

    /** A cobweb taken away in a tick without a position, which the checks know a tick later only: it jumps out of none. */
    @Test
    void aCobwebTakenInATickWithoutAPosition() {
        int jumped = 0;
        for (int gone = 10; gone < 22; gone++) {
            GoneBlocksTest run = new GoneBlocksTest();
            int from = gone;
            int[] now = {0};
            BlockStates world = (x, y, z) -> y == 0 ? STONE : y == 1 && now[0] < from ? WEB : 0;
            BlockStates seen = (x, y, z) -> y == 1 && now[0] == from ? WEB | BlockStates.OR_AIR : world.state(x, y, z);
            run.stand(1.0D);
            run.leavesOut = true;
            for (; now[0] < 30; now[0]++) {
                jumped += now[0] == gone + 1 && !run.t.exact ? 1 : 0;
                run.tick(world, seen, 1, now[0] == gone + 1);
            }
        }
        assertTrue(jumped > 0);
    }

    /**
     * A fall into a cobweb that is taken the tick after: the move out of it leaves no motion, also for the rule that
     * looks at the height alone ({@code stone dig+place+click+refuse+others+late+jitter | 13068}).
     */
    @Test
    void aCobwebTakenInAFall() {
        for (int gone = 1; gone < 14; gone++) {
            GoneBlocksTest run = new GoneBlocksTest();
            int from = gone;
            int[] now = {0};
            BlockStates world = (x, y, z) -> y == 0 ? STONE : y == 4 && now[0] < from ? WEB : 0;
            run.stand(1.0D);
            run.client.y = 7.0D;
            run.client.onGround = false;
            run.t.y = 7.0D;
            for (; now[0] < 24; now[0]++) {
                run.tick(world, world, 0, false);
            }
        }
    }

    /** A step up, from a place the client left out, beside a stair the checks do not know. */
    @Test
    void aStepFromAPlaceLeftOutBesideABlockNotKnown() {
        for (boolean told : new boolean[] {true, false}) {
            for (int far = 0; far < 60; far++) {
                GoneBlocksTest run = new GoneBlocksTest();
                BlockStates known = (x, y, z) -> y == 0 ? STONE : y == 1 && z == 2 ? 44 << 4 : 0;
                BlockStates seen = (x, y, z) -> !told && y == 1 && z == 2 ? BlockStates.UNKNOWN : known.state(x, y, z);
                run.stand(1.0D);
                run.client.z = 1.55D + 0.0025D * far;
                run.t.z = run.client.z;
                run.leavesOut = true;
                for (int i = 0; i < 24; i++) {
                    run.tick(known, seen, i >= 6 && i < 6 + 1 + far % 3 ? 1 : 0, false);
                }
            }
        }
    }

    /**
     * A fall onto the arm a pane has only while the iron bars next to it, which another player just took, are there:
     * they are too far from the box to be looked at themselves ({@code fences-panes-walls others | 7503}).
     */
    @Test
    void aLandingOnTheArmOfAPaneJoinedToABlockThatMayBeGone() {
        BlockStates bars = (x, y, z) -> y == 0 ? STONE : y != 1 ? 0 : x == 0 && z == 0 ? 160 << 4 | 14
                : x == 1 && z == 0 ? 102 << 4 : x == 0 && z == 1 ? 101 << 4 : 0;
        BlockStates seen = (x, y, z) -> bars.state(x, y, z) | (x == 0 && y == 1 && z == 1 ? BlockStates.OR_AIR : 0);
        client.x = 0.15D;
        client.y = 5.0D;
        client.z = 0.35D;
        for (int i = 0; i < 24; i++) {
            tick(bars, seen, 0, false);
        }
        assertEquals(2.0D, client.y);
    }

    /**
     * A landing against a trapdoor the checks do not know: the client's step goes where the fall began, and another key,
     * whose move meets no such block, ends nearer to that ({@code doors-trapdoors place | 13040}).
     */
    @Test
    void aStepAtABlockNotKnownWhereAnotherKeyEndsNearer() {
        int stepped = 0;
        for (int i = 0; i < 300; i++) {
            GoneBlocksTest run = new GoneBlocksTest();
            BlockStates known = (x, y, z) -> y == 0 ? STONE
                    : x == 1 && (y == 1 && z == 2 || y == 2 && z == 1) ? 167 << 4 | 8 : 0;
            BlockStates seen = (x, y, z) -> x == 1 && y == 1 ? BlockStates.UNKNOWN : known.state(x, y, z);
            run.stand(1.0D);
            run.client.x = 1.0D - PlayerPhysics.HALF_WIDTH;
            run.client.y = 1.6D + 0.01D * (i % 30);
            run.client.z = 1.5D + 0.02D * (i / 30);
            run.client.onGround = false;
            run.client.yaw = -71.0F;
            run.t.x = run.client.x;
            run.t.y = run.client.y;
            run.t.z = run.client.z;
            run.t.yaw = -71.0F;
            for (int n = 0; n < 12; n++) {
                double from = run.client.y;
                run.tick(known, seen, 1, false);
                stepped += run.client.onGround && run.client.y == from && from > 1.0D ? 1 : 0;
            }
        }
        assertTrue(stepped > 0);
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

    /** The floor is dug under a sneak: only a move that reaches the carpet, which the checks do not know, is not held. */
    @Test
    void aCarpetNotKnownLetsASneakGoOverTheEdge() {
        int walked = 0;
        for (int i = 0; i < 88; i++) {
            int gone = 1 + i % 11;
            int[] now = {0};
            BlockStates known = (x, y, z) -> y != 0 ? 0 : x > 0 ? 171 << 4 : now[0] < gone ? STONE : 0;
            BlockStates seen = (x, y, z) -> y == 0 && x > 0 ? BlockStates.UNKNOWN : known.state(x, y, z);
            GoneBlocksTest run = new GoneBlocksTest();
            run.stand(1.0D);
            run.client.x = 0.2D + 0.008D * (i / 11);
            run.client.yaw = -90.0F;
            run.client.sneaking = true;
            run.t.yaw = -90.0F;
            run.t.sneaking = true;
            for (; now[0] < 14; now[0]++) {
                double from = run.client.x;
                // Another key than in the tick before, whose move ends short of the carpet.
                run.tick(known, seen, now[0] == gone - 1 ? 0 : 1, false);
                walked += now[0] == gone && run.client.x > from && run.client.y < 1.0D ? 1 : 0;
            }
        }
        assertTrue(walked > 0);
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
        double dx = client.x - t.x;
        double dy = client.y - t.y;
        double dz = client.z - t.z;
        t.exact = !leavesOut || dx * dx + dy * dy + dz * dz > 9.0E-4D;
        if (t.exact) {
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
        }
        t.onGround = client.onGround;
        t.walkSpeed = 0.1F;
        t.sprintSpeed = (float) (0.1D * 1.3D);
        predictor.tick(seen, t);
        assertEquals(0.0D, predictor.judged() ? Math.max(0.0D, predictor.offset() - predictor.tolerance()) : 0.0D,
                "at " + t.x + " " + t.y + " " + t.z);
    }
}
