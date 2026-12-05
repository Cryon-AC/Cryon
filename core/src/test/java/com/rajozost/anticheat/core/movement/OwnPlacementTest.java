package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * Towering: the player jumps in place and puts a stone under its feet once they clear the top. The client sets the
 * block at the click; the server knows it is air before the click, stone {@link BlockStates#OR_AIR} until the client
 * has handled the echo ({@code BlockSync.placedState}) and stone after. Legit towering is judged with no failure at
 * any echo delay; a tower that jumps again from the air at the placement fails.
 */
class OwnPlacementTest {

    private static final int STONE = 1 << 4;
    private static final int X = 0;
    private static final int Z = 0;

    private static final class Result {
        int judged;
        int failed;
        int placed;
    }

    /** {@code top[0]} is the highest placed block; {@code placedAt[y]} the tick it was placed, -1 none. */
    private static Result tower(int echoDelay, boolean fastTower) {
        int[] placedAt = new int[300];
        java.util.Arrays.fill(placedAt, -1);
        int[] tick = {0};
        BlockStates client = (x, y, z) -> {
            if (y <= 0) {
                return STONE;
            }
            return x == X && z == Z && y < placedAt.length && placedAt[y] >= 0 ? STONE : 0;
        };
        BlockStates server = (x, y, z) -> {
            if (y <= 0) {
                return STONE;
            }
            if (x != X || z != Z || y >= placedAt.length || placedAt[y] < 0) {
                return 0;
            }
            return tick[0] < placedAt[y] + echoDelay ? STONE | BlockStates.OR_AIR : STONE;
        };
        PlayerPhysics p = new PlayerPhysics();
        p.x = X + 0.5;
        p.y = 1.0;
        p.z = Z + 0.5;
        p.onGround = true;
        p.yaw = 0.0F;
        p.moveSpeed = 0.1F;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        Result out = new Result();
        int top = 0;
        for (int i = 0; i < 400; i++) {
            tick[0] = i;
            // The click comes before the tick's movement (rightClickMouse runs before onUpdate).
            if (p.y >= top + 2.0D && top + 1 < placedAt.length - 1) {
                top++;
                placedAt[top] = i;
                out.placed++;
                if (fastTower) {
                    p.motionY = 0.42D;
                }
            }
            p.sprinting = false;
            p.airSprinting = false;
            p.sneaking = false;
            p.tick(client, 0, 0, true, false);
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.exact = true;
            t.x = p.x;
            t.y = p.y;
            t.z = p.z;
            t.yaw = 0.0F;
            t.onGround = p.onGround;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            predictor.tick(server, t);
            if (predictor.judged()) {
                out.judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                }
            }
        }
        return out;
    }

    @Test
    void legitToweringIsJudgedWithoutFailure() {
        for (int delay = 0; delay <= 12; delay++) {
            Result r = tower(delay, false);
            assertTrue(r.placed > 20, "placed " + r.placed);
            assertEquals(0, r.failed, "echo delay " + delay);
            assertTrue(r.judged > 300, "judged " + r.judged + " at delay " + delay);
        }
    }

    @Test
    void aTowerThatJumpsFromTheAirFails() {
        for (int delay = 0; delay <= 12; delay += 4) {
            Result r = tower(delay, true);
            assertTrue(r.failed > 10, "failed " + r.failed + " at delay " + delay);
        }
    }
}
