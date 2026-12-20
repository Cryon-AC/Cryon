package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * 1.8 chests and anvils collide with the bounds of the last one the client ray-traced or rendered
 * ({@link BlockStates#sharedBounds}): a client that last looked at the south half of a double chest walks into a single
 * chest 0.0625 earlier than its own shape says. The predictor tries every variant and still fails a client that walks
 * through the block.
 */
class SharedBoundsTest {

    private static final int BX = 10;
    private static final int BZ = 5;

    /** Stone floor at y 0, {@code block} at (BX, 1, BZ) (0 = none), colliding with {@code bounds}. */
    private static BlockStates world(int block, int bounds) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                if (y <= 0) {
                    return 1 << 4;
                }
                return x == BX && y == 1 && z == BZ ? block : 0;
            }

            @Override
            public int sharedBounds(int id) {
                return bounds;
            }
        };
    }

    private static final class Result {
        int judged;
        int failed;
        int judgedAgainst;
    }

    /** Walks along +x ({@code alongX}) or +z into the block for 80 ticks, sprinting. */
    private static Result walk(BlockStates seen, BlockStates server, boolean alongX) {
        PlayerPhysics client = new PlayerPhysics();
        client.x = alongX ? BX - 4.5 : BX + 0.5;
        client.y = 1.0;
        client.z = alongX ? BZ + 0.5 : BZ - 4.5;
        client.onGround = true;
        float yaw = alongX ? -90.0F : 0.0F;
        MovementPredictor predictor = new MovementPredictor();
        MovementPredictor.Tick t = new MovementPredictor.Tick();
        Result out = new Result();
        for (int i = 0; i < 80; i++) {
            client.yaw = yaw;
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
            t.yaw = yaw;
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
                } else if (client.collidedHorizontally) {
                    out.judgedAgainst++;
                }
            }
        }
        return out;
    }

    private static final int CHEST = 54 << 4;
    private static final int ANVIL_X = 145 << 4 | 1;

    @Test
    void aChestWithAnotherChestsBoundsIsExplained() {
        // The client last ray-traced a chest joined to the west (minX 0): the single chest stops it at x 9.7, not 9.7625.
        Result r = walk(world(CHEST, 3), world(CHEST, BlockStates.OWN_BOUNDS), true);
        assertEquals(0, r.failed);
        assertTrue(r.judgedAgainst > 10, "judged against the chest " + r.judgedAgainst);
        // Its own bounds, as before.
        Result own = walk(world(CHEST, BlockStates.OWN_BOUNDS), world(CHEST, BlockStates.OWN_BOUNDS), true);
        assertEquals(0, own.failed);
        assertTrue(own.judgedAgainst > 10, "judged against the chest " + own.judgedAgainst);
    }

    @Test
    void anAnvilWithTheFullCubeOrTheOtherAxisIsExplained() {
        // An anvil along x (z 0.125-0.875) walked into along +z: full cube (never ray-traced) and the z-axis shape.
        for (int bounds = 0; bounds < BlockShapes.ANVIL_VARIANTS; bounds++) {
            Result r = walk(world(ANVIL_X, bounds), world(ANVIL_X, BlockStates.OWN_BOUNDS), false);
            assertEquals(0, r.failed, "bounds " + bounds);
            assertTrue(r.judgedAgainst > 10, "judged against the anvil " + r.judgedAgainst);
        }
    }

    @Test
    void walkingThroughAChestStillFails() {
        Result r = walk(world(0, BlockStates.OWN_BOUNDS), world(CHEST, BlockStates.OWN_BOUNDS), true);
        assertTrue(r.failed > 0, "failed " + r.failed);
        Result anvil = walk(world(0, BlockStates.OWN_BOUNDS), world(ANVIL_X, BlockStates.OWN_BOUNDS), false);
        assertTrue(anvil.failed > 0, "failed " + anvil.failed);
    }
}
