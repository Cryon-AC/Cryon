package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * A bucket or a lily pad used in the air ({@code ItemBucket}, {@code ItemLilyPad.onItemRightClick}): it changes what the
 * look meets within 5 blocks. The cells are found along the look among the blocks the client had, and each is changed only
 * the way that item can.
 */
final class UsedItems {

    static final int BUCKET = 325;
    static final int WATER_BUCKET = 326;
    static final int LAVA_BUCKET = 327;
    static final int LILY_PAD = 111;

    /** {@code Item.getMovingObjectPositionFromPlayer}. */
    private static final double REACH = 5.0D;
    private static final double[] EYES = {1.62D, 1.54D};
    private static final double STEP = 0.1D;
    /** Half a step, and the 0.03 blocks a client may have moved without telling. */
    private static final double SLACK = 0.08D;
    private static final int MAX_CELLS = 96;
    private static final int MAX_POURED = 48;

    private final PlayerBlocks blocks;
    private final OwnClicks.Around around;
    private final Vec3 look = new Vec3();
    private final long[] seen = new long[MAX_CELLS];
    private int seenCount;
    private final long[] poured = new long[MAX_POURED];
    private int pouredCount;

    UsedItems(PlayerBlocks blocks, OwnClicks.Around around) {
        this.blocks = blocks;
        this.around = around;
    }

    static boolean follows(int item) {
        return item >= BUCKET && item <= LAVA_BUCKET || item == LILY_PAD;
    }

    /** {@code x, y, z}: the feet. */
    void use(int item, double x, double y, double z, float yaw, float pitch, long acked, long nanos) {
        LookVector.vanilla(yaw, pitch, look);
        seenCount = 0;
        pouredCount = 0;
        for (double eye : EYES) {
            for (double d = 0.0D; d <= REACH + STEP; d += STEP) {
                if (!at(item, x + look.x * d, y + eye + look.y * d, z + look.z * d, d == 0.0D, acked, nanos)) {
                    break;
                }
            }
        }
    }

    /** The cells the look may pass here; false if it certainly ends in this one. */
    private boolean at(int item, double x, double y, double z, boolean eye, long acked, long nanos) {
        int x0 = floor(x - SLACK);
        int y0 = floor(y - SLACK);
        int z0 = floor(z - SLACK);
        int x1 = floor(x + SLACK);
        int y1 = floor(y + SLACK);
        int z1 = floor(z + SLACK);
        for (int cx = x0; cx <= x1; cx++) {
            for (int cy = y0; cy <= y1; cy++) {
                for (int cz = z0; cz <= z1; cz++) {
                    if (first(BlockKeys.key(cx, cy, cz))) {
                        cell(item, cx, cy, cz, eye, acked, nanos);
                    }
                }
            }
        }
        return x0 != x1 || y0 != y1 || z0 != z1 || around.is(OwnClicks.WHOLE, x0, y0, z0) != 1;
    }

    private boolean first(long cell) {
        for (int i = 0; i < seenCount; i++) {
            if (seen[i] == cell) {
                return false;
            }
        }
        if (seenCount < MAX_CELLS) {
            seen[seenCount++] = cell;
        }
        return true;
    }

    /** {@code eye}: the look starts in it, maybe inside its block, and then ends on the far side. */
    private void cell(int item, int x, int y, int z, boolean eye, long acked, long nanos) {
        if (item == BUCKET) {
            if (around.is(OwnClicks.SOURCE, x, y, z) != 0) {
                changed(OwnClicks.SCOOP, 0, x, y, z, acked, nanos);
            }
        } else if (item == LILY_PAD) {
            if (around.is(OwnClicks.SOURCE, x, y, z) != 0 && around.is(0, x, y + 1, z) != 0) {
                changed(OwnClicks.POUR, LILY_PAD << 4, x, y + 1, z, acked, nanos);
            }
        } else if (around.is(OwnClicks.HIT, x, y, z) != 0) {
            // On the side of the block the look meets, which it need not have passed: the top of a lily pad.
            int state = (item == WATER_BUCKET ? 8 : 10) << 4;
            for (int way = 1; way >= (eye ? -1 : 1); way -= 2) {
                pour(state, x - way * (int) Math.signum(look.x), y, z, acked, nanos);
                pour(state, x, y - way * (int) Math.signum(look.y), z, acked, nanos);
                pour(state, x, y, z - way * (int) Math.signum(look.z), acked, nanos);
            }
        }
    }

    private void pour(int state, int x, int y, int z, long acked, long nanos) {
        long cell = BlockKeys.key(x, y, z);
        for (int i = 0; i < pouredCount; i++) {
            if (poured[i] == cell) {
                return;
            }
        }
        if (pouredCount < MAX_POURED && around.is(OwnClicks.WASHED, x, y, z) != 0) {
            poured[pouredCount++] = cell;
            changed(OwnClicks.POUR, state, x, y, z, acked, nanos);
        }
    }

    private void changed(int kind, int state, int x, int y, int z, long acked, long nanos) {
        long cell = BlockKeys.key(x, y, z);
        blocks.own(cell, kind, 0, state, acked, nanos);
        // The server answers a use in the air with no block at all.
        blocks.unanswered.add(cell);
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
