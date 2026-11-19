package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * A cobweb the player breaks while walking through it: the client sets it to air at once, the server may refuse
 * (WorldGuard) and send it back. The predictor sees the cell as {@link BlockStates#OR_AIR} from the dig on and must
 * explain both outcomes, while a client that ignores a web it never dug still fails.
 */
class DugBlockTest {

    private static final int WEB = 30 << 4;
    private static final int WX = 10;
    private static final int WZ = 5;

    /** Stone floor at y 0, one cobweb at (WX, 1, WZ) if {@code web}, OR_AIR on it if {@code dug}. */
    private static BlockStates world(boolean web, boolean dug) {
        return (x, y, z) -> {
            if (y <= 0) {
                return 1 << 4;
            }
            if (web && x == WX && y == 1 && z == WZ) {
                return dug ? WEB | BlockStates.OR_AIR : WEB;
            }
            return 0;
        };
    }

    private static final class Result {
        int judged;
        int failed;
        int judgedWhileDug;
    }

    /**
     * Walks east through the web. The client breaks it at {@code digTick} and holds air until {@code restoreTick},
     * then has the web again (WorldGuard); {@code clientWeb} false is a client that ignores the web (NoWeb).
     */
    private static Result walk(int digTick, int restoreTick, boolean clientWeb, boolean serverDig) {
        PlayerPhysics client = new PlayerPhysics();
        client.x = 6.5;
        client.y = 1.0;
        client.z = WZ + 0.5;
        client.onGround = true;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        Result out = new Result();
        for (int i = 0; i < 120; i++) {
            boolean broken = i >= digTick && i < restoreTick;
            BlockStates seen = world(clientWeb && !broken, false);
            BlockStates server = world(true, serverDig && i >= digTick);
            client.yaw = -90.0F;
            client.airSprinting = false;
            client.sprinting = false;
            client.sneaking = false;
            client.moveSpeed = 0.1F;
            client.jumpTicks = 0;
            client.tick(seen, 1, 0, false, false);
            t.unknown = false;
            t.reset = false;
            t.noJudge = false;
            t.velocity = 0;
            t.exact = true;
            t.x = client.x;
            t.y = client.y;
            t.z = client.z;
            t.yaw = -90.0F;
            t.onGround = client.onGround;
            t.sprinting = false;
            t.sneaking = false;
            t.itemUse = 0;
            t.attacks = 0;
            predictor.tick(server, t);
            if (predictor.judged()) {
                out.judged++;
                if (predictor.offset() > predictor.tolerance()) {
                    out.failed++;
                } else if (i >= digTick && client.x > WX - 0.3 && client.x < WX + 1.3) {
                    out.judgedWhileDug++;
                }
            }
        }
        return out;
    }

    @Test
    void aBrokenWebTheServerRestoresIsExplained() {
        // The player reaches the web at about tick 20 (0.1 * 0.98 / 0.454 ≈ 0.216 per tick, walking).
        Result r = walk(22, 30, true, true);
        assertEquals(0, r.failed);
        assertTrue(r.judgedWhileDug > 0, "judged in the web " + r.judgedWhileDug);
    }

    @Test
    void aBrokenWebThatStaysGoneIsExplained() {
        Result r = walk(22, Integer.MAX_VALUE, true, true);
        assertEquals(0, r.failed);
        assertTrue(r.judgedWhileDug > 0, "judged in the web " + r.judgedWhileDug);
    }

    @Test
    void walkingThroughAWebNeverDugFails() {
        Result r = walk(Integer.MAX_VALUE, Integer.MAX_VALUE, false, false);
        assertTrue(r.failed > 0, "failed " + r.failed);
        // The same NoWeb client: a dig marked on the block hides only what air explains.
        assertEquals(0, walk(Integer.MAX_VALUE, Integer.MAX_VALUE, true, false).failed);
    }
}
