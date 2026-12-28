package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.check.wall.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;

import java.util.Arrays;

/**
 * The block clicks whose client tick has not come yet: where the client looks in it decides what an item becomes. Then
 * each goes into the cells it may have changed ({@link PlayerBlocks#own}).
 */
final class WaitingClicks {

    private final PlayerBlocks blocks;
    /** As {@link BlockLog} has them. */
    private long[] clicks = new long[4 * BlockLog.STRIDE];
    private int waiting;
    /** The client tick of the click, for {@link #is}. */
    private long acked;
    private long nanos;
    private final OwnClicks.Around around = this::is;

    WaitingClicks(PlayerBlocks blocks) {
        this.blocks = blocks;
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
            int placed = OwnClicks.placed(item, data, face, hitY, yaw, x, y, z, around);
            if (placed != OwnClicks.NOTHING) {
                int kind = i == 0 ? OwnClicks.PLACE : i == 1 ? OwnClicks.NEXT : OwnClicks.BEHIND;
                blocks.own(BlockKeys.key(x, y, z), kind, face, placed, acked, nanos);
                if (i == 2) {
                    blocks.unanswered.add(BlockKeys.key(x, y, z));
                }
                if (ClickEffects.twoHigh(item) && is(OwnClicks.ROOM, x, y, z) != 0) {
                    blocks.own(BlockKeys.key(x, y + 1, z), OwnClicks.NEXT, face, OwnClicks.above(placed, x, y, z, around),
                            acked, nanos);
                    blocks.unanswered.add(BlockKeys.key(x, y + 1, z));
                }
            }
            x += face == 4 ? -1 : face == 5 ? 1 : 0;
            y += face == 0 ? -1 : face == 1 ? 1 : 0;
            z += face == 2 ? -1 : face == 3 ? 1 : 0;
        }
    }

    /** {@link OwnClicks.Around} in the client tick of the click. */
    private int is(int what, int x, int y, int z) {
        StateSet states = blocks.read(x, y, z, acked, nanos);
        int all = -2;
        for (int i = 0; i < states.size; i++) {
            int s = states.states[i];
            if (s == BlockStates.UNKNOWN) {
                return -1;
            }
            int id = s >>> 4;
            int one = (what == OwnClicks.CUBE ? BlockShapes.normalCube(id)
                    : what == OwnClicks.ROOM ? ClickEffects.replaceable(id) : id == what) ? 1 : 0;
            if (all != -2 && all != one) {
                return -1;
            }
            all = one;
        }
        return all;
    }
}
