package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.check.wall.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockStates;

import java.util.Arrays;

/**
 * The block clicks whose client tick has not come yet: where the client looks in it decides what an item becomes. Then
 * each goes into the cells it may have changed ({@link PlayerBlocks#own}).
 */
final class WaitingClicks {

    /** The item: its head goes one block along the look. */
    private static final int BED = 355;

    private final PlayerBlocks blocks;
    /** As {@link BlockLog} has them. */
    private long[] clicks = new long[4 * BlockLog.STRIDE];
    private int waiting;
    /** The client tick of the click, for {@link #solid}. */
    private long acked;
    private long nanos;
    private final OwnClicks.Solid solid;

    WaitingClicks(PlayerBlocks blocks) {
        this.blocks = blocks;
        solid = (x, y, z) -> blocks.solid(x, y, z, acked, nanos);
    }

    void clear() {
        waiting = 0;
    }

    /** The click at {@code at} in {@code log}. */
    void add(long[] log, int at) {
        if (waiting == clicks.length) {
            clicks = Arrays.copyOf(clicks, 2 * waiting);
        }
        System.arraycopy(log, at, clicks, waiting, BlockLog.STRIDE);
        waiting += BlockLog.STRIDE;
    }

    /** The clicks of the tick that looked along {@code yaw}. */
    void look(float yaw) {
        for (int i = 0; i < waiting; i += BlockLog.STRIDE) {
            acked = clicks[i + 3];
            nanos = clicks[i + 4];
            click(clicks[i], clicks[i + 1], Float.intBitsToFloat((int) clicks[i + 2]), yaw);
        }
        waiting = 0;
    }

    private void click(long head, long key, float hitY, float yaw) {
        int x = BlockKeys.x(key);
        int y = BlockKeys.y(key);
        int z = BlockKeys.z(key);
        int face = BlockLog.face(head);
        int item = (short) BlockLog.item(head);
        int data = BlockLog.item(head) >>> 16;
        if (!BlockLog.sneaking(head) || item <= 0) {
            blocks.own(key, OwnClicks.TOGGLE, face, 0, acked, nanos);
            blocks.own(BlockKeys.key(x, y - 1, z), OwnClicks.ABOVE, face, 0, acked, nanos);
        }
        if (item == 0) {
            return;
        }
        // A snow layer on a full block goes on to the cell behind.
        int reach = item == OwnClicks.SNOW ? 3 : 2;
        for (int i = 0; i < reach; i++) {
            int placed = OwnClicks.placed(item, data, face, hitY, yaw, x, y, z, solid);
            if (placed != OwnClicks.NOTHING) {
                place(x, y, z, i == 0 ? OwnClicks.PLACE : OwnClicks.NEXT, face, item, placed);
            }
            x += face == 4 ? -1 : face == 5 ? 1 : 0;
            y += face == 0 ? -1 : face == 1 ? 1 : 0;
            z += face == 2 ? -1 : face == 3 ? 1 : 0;
        }
    }

    private void place(int x, int y, int z, int kind, int face, int item, int placed) {
        blocks.own(BlockKeys.key(x, y, z), kind, face, placed, acked, nanos);
        if (ClickEffects.twoHigh(item)) {
            blocks.own(BlockKeys.key(x, y + 1, z), kind, face, BlockStates.UNKNOWN, acked, nanos);
        }
        if (item == BED || item < 0) {
            for (int side = 0; side < 4; side++) {
                blocks.own(BlockKeys.key(x + (side - 1) % 2, y, z + (side - 2) % 2), OwnClicks.NEXT, face,
                        BlockStates.UNKNOWN, acked, nanos);
            }
        }
    }
}
