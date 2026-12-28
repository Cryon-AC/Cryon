package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockStates;

/**
 * Blocks a click may have changed on the client that the server's answer does not name: it sends the clicked block and
 * the one next to it, not the upper half of a door or a tall plant, nor a snow layer behind the next block, and nothing for a bucket. Refused, they
 * would stay on the client for good, and in doubt here. Once the server has handled the click it is told to send them.
 */
public final class Unanswered {

    /** Who sends the block to the client, as {@code id << 4 | data}. */
    public interface Answer {
        void send(int x, int y, int z, int state);
    }

    /** {@link #refused}: what the server sent since has settled it. */
    private static final int NO_DOUBT = -4;

    /** Ticks until the server has handled the click for certain, and until it is given up. */
    private static final int HANDLED = 2;
    private static final int GIVEN_UP = 20;
    private static final int MAX = 64;

    private final long[] cells = new long[MAX];
    /** The tick each was drained in; -1: this one, not known here. */
    private final int[] ticks = new int[MAX];
    private int size;

    void clear() {
        size = 0;
    }

    void add(long cell) {
        for (int i = 0; i < size; i++) {
            if (cells[i] == cell) {
                return;
            }
        }
        if (size < MAX) {
            cells[size] = cell;
            ticks[size++] = -1;
        }
    }

    void answer(PlayerBlocks blocks, int tick, long nanos, Answer to) {
        int kept = 0;
        for (int i = 0; i < size; i++) {
            long cell = cells[i];
            int since = ticks[i] < 0 ? tick : ticks[i];
            int state = tick - since < HANDLED ? BlockStates.UNKNOWN : refused(blocks, cell, tick, nanos);
            if (state == NO_DOUBT || tick - since > GIVEN_UP) {
                continue;
            }
            // Not known: the server is about to send another, or a plugin sent this client one of its own.
            if (state != BlockStates.UNKNOWN) {
                to.send(BlockKeys.x(cell), BlockKeys.y(cell), BlockKeys.z(cell), state);
                continue;
            }
            cells[kept] = cell;
            ticks[kept++] = since;
        }
        size = kept;
    }

    /** The block as the server has sent it, if the client goes back to that when all it did there is refused. */
    private static int refused(PlayerBlocks blocks, long cell, int tick, long nanos) {
        int x = BlockKeys.x(cell);
        int y = BlockKeys.y(cell);
        int z = BlockKeys.z(cell);
        StateSet states = blocks.read(x, y, z, Long.MAX_VALUE, nanos);
        int before = states.states[0];
        if (states.size == 1 && before != BlockStates.UNKNOWN) {
            return NO_DOUBT;
        }
        return before == blocks.world().at(x, y, z, tick) ? before : BlockStates.UNKNOWN;
    }
}
