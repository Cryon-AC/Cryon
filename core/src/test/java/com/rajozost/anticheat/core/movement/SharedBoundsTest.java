package com.rajozost.anticheat.core.movement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Random;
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
        ClientTick t = new ClientTick();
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

    private static final int STONE = 1 << 4;
    private static final int SLAB = 44 << 4;
    private static final int[] ANVILS = {0, 0, 0, 0, 145 << 4, ANVIL_X, 145 << 4, ANVIL_X, STONE, SLAB};
    private static final int[] CHESTS = {0, 0, 0, CHEST, 0, 0, 0, 0, STONE, SLAB};

    /** {@code blocks} strewn on a floor, all chests and anvils colliding with {@code bounds}. */
    private static BlockStates strewn(int[] blocks, int bounds) {
        return new BlockStates() {
            @Override
            public int state(int x, int y, int z) {
                return y <= 0 ? STONE : y == 1 ? blocks[Math.floorMod(x * 7 + z * 13 + x * z, blocks.length)] : 0;
            }

            @Override
            public int sharedBounds(int id) {
                return bounds;
            }
        };
    }

    /**
     * Keys tapped among them, with the positions within 0.03 left out: the ticks after one start from a range of places,
     * and what the client's anvils and chests stop is still what it may have done. Returns the ticks left out, or -1
     * less the first one that failed.
     */
    private static int tapped(int[] blocks, int bounds, long seed, double push) {
        BlockStates seen = strewn(blocks, bounds);
        BlockStates server = strewn(blocks, BlockStates.OWN_BOUNDS);
        Random random = new Random(seed);
        PlayerPhysics client = new PlayerPhysics();
        client.place(0.5D, 3.0D, 0.5D);
        MovementPredictor predictor = new MovementPredictor();
        ClientTick t = new ClientTick();
        t.x = Double.MAX_VALUE;
        int forward = 0;
        int strafe = 0;
        int hidden = 0;
        for (int i = 0; i < 20_000; i++) {
            if (random.nextInt(5) == 0) {
                forward = random.nextInt(3) - 1;
                strafe = random.nextInt(3) - 1;
                client.yaw += (random.nextFloat() - 0.5F) * 120.0F;
            }
            boolean pushed = push > 0.0D && !t.exact && hidden > 100;
            client.moveSpeed = 0.1F;
            client.tick(seen, forward, strafe, random.nextInt(15) == 0, false);
            client.x += pushed ? push : 0.0D;
            double dx = client.x - t.x;
            double dy = client.y - t.y;
            double dz = client.z - t.z;
            t.exact = !(dx * dx + dy * dy + dz * dz <= 9.0E-4D);
            if (t.exact) {
                t.x = client.x;
                t.y = client.y;
                t.z = client.z;
            } else {
                hidden++;
            }
            t.yaw = client.yaw;
            t.onGround = client.onGround;
            t.walkSpeed = 0.1F;
            t.sprintSpeed = (float) (0.1D * 1.3D);
            predictor.tick(server, t);
            if (predictor.judged() && predictor.offset() > predictor.tolerance()) {
                return -1 - i;
            }
        }
        return hidden;
    }

    @Test
    void positionsLeftOutBesideAnAnvilOrChestAreExplained() {
        for (long seed = 0; seed < 3; seed++) {
            for (int bounds = 0; bounds < BlockShapes.CHEST_VARIANTS; bounds++) {
                int hidden = tapped(CHESTS, bounds, 107L + bounds + 100L * seed, 0.0D);
                assertTrue(hidden > 500, "chests " + bounds + " seed " + seed + ": " + hidden);
                if (bounds < BlockShapes.ANVIL_VARIANTS) {
                    hidden = tapped(ANVILS, bounds, 7L + bounds + 100L * seed, 0.0D);
                    assertTrue(hidden > 500, "anvils " + bounds + " seed " + seed + ": " + hidden);
                }
            }
        }
    }

    @Test
    void aPushAfterOneIsStillSeen() {
        assertTrue(tapped(ANVILS, 1, 7L, 0.1D) < 0);
        assertTrue(tapped(CHESTS, 1, 7L, 0.1D) < 0);
    }
}
