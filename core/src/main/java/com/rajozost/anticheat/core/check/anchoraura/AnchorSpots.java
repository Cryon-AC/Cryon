package com.rajozost.anticheat.core.check.anchoraura;

import com.rajozost.anticheat.core.ConnectionEvents;

/** Where a player placed its last respawn anchors, and what its next click on each does. */
final class AnchorSpots {

    /** What {@link #click} did: nothing with an anchor, one of its three clicks, or a click before the slot for it came. */
    static final int NOTHING = -1;
    static final int PLACED = 0;
    static final int CHARGED = 1;
    static final int SET_OFF = 2;
    static final int MISCLICKED = 3;
    /** Anchors followed at a time. */
    static final int ANCHORS = 4;

    /** Anchors are numbered from 1; 0: free. */
    private final long[] number = new long[ANCHORS];
    private final boolean[] charged = new boolean[ANCHORS];
    /** The spot, and the block clicked for it (tall grass is replaced). */
    private final long[] spot = new long[ANCHORS];
    private final long[] clicked = new long[ANCHORS];
    private long last;
    private long current;
    /** The block the last anchor set off was placed against. */
    private long lastClicked = -1L;

    /** A click with {@code item} on this face of a block. */
    int click(int item, int x, int y, int z, int face) {
        long block = key(x, y, z);
        for (int i = 0; i < ANCHORS; i++) {
            if (number[i] == 0L || spot[i] != block && clicked[i] != block) {
                continue;
            }
            current = number[i];
            if (item == ConnectionEvents.ITEM_GLOWSTONE) {
                charged[i] = true;
                return CHARGED;
            }
            if (charged[i]) {
                number[i] = 0L;
                lastClicked = clicked[i];
                return SET_OFF;
            }
            if (item != ConnectionEvents.ITEM_RESPAWN_ANCHOR) {
                return MISCLICKED;
            }
        }
        if (item == ConnectionEvents.ITEM_RESPAWN_ANCHOR) {
            current = ++last;
            int i = slot(current);
            number[i] = current;
            charged[i] = false;
            clicked[i] = block;
            spot[i] = key(x + (face == 5 ? 1 : face == 4 ? -1 : 0), y + (face == 1 ? 1 : face == 0 ? -1 : 0),
                    z + (face == 3 ? 1 : face == 2 ? -1 : 0));
            return PLACED;
        }
        return item == ConnectionEvents.ITEM_GLOWSTONE && block == lastClicked ? MISCLICKED : NOTHING;
    }

    /** The anchor of the last click that did something. */
    long current() {
        return current;
    }

    static int slot(long anchor) {
        return (int) (anchor % ANCHORS);
    }

    /** This anchor was left standing. */
    void forget(long anchor) {
        int i = slot(anchor);
        number[i] = number[i] == anchor ? 0L : number[i];
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL;
    }
}
