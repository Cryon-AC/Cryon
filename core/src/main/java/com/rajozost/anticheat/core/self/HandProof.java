package com.rajozost.anticheat.core.self;

import java.util.Arrays;

/**
 * Whether the stack a 1.7/1.8 client names in a {@code C08} shows that it has the server's last change of the slot in
 * hand, before it answered the transaction behind it: the packet put another item there, and the client uses that item.
 * Only for items a client never gets by itself (swords and bows, not a bottle it fills). Network thread, no allocation.
 */
public final class HandProof {

    private static final int HOTBAR = 9;
    private static final int FIRST_SLOT = 36;
    private static final int UNKNOWN = Integer.MIN_VALUE;

    /** The items the server wrote last for each hotbar slot ({@code ConnectionEvents.serverSlotItem}). */
    private final int[] items = new int[HOTBAR];
    /** The transaction written before the last change of each slot. */
    private final long[] seqs = new long[HOTBAR];
    /** The items of the next packet. */
    private final int[] next = new int[HOTBAR];
    /** The slots (a bit each) whose last change put an item there that the client can't have had before. */
    private int shows;
    /** The slots whose last change the client surely has, shown by its use. */
    private int proven;

    public HandProof() {
        Arrays.fill(next, UNKNOWN);
        forget();
    }

    /** The item of window 0's {@code windowSlot} in the packet that follows. */
    public void item(int windowId, int windowSlot, int item) {
        int h = windowSlot - FIRST_SLOT;
        if (windowId == 0 && h >= 0 && h < HOTBAR) {
            next[h] = item;
        }
    }

    /** {@code S2F} written after transaction {@code seq}; the client answered {@code acked}. */
    public void setSlot(int windowId, int windowSlot, long seq, long acked) {
        int h = windowSlot - FIRST_SLOT;
        if (windowId > 0) {
            // Another window holds the hotbar at other indices.
            forget();
        } else if (windowId == 0 && h >= 0 && h < HOTBAR) {
            put(h, seq, acked);
        }
        Arrays.fill(next, UNKNOWN);
    }

    /** {@code S30} written after transaction {@code seq}; the client answered {@code acked}. */
    public void windowItems(int windowId, long seq, long acked) {
        if (windowId != 0) {
            forget();
        } else {
            for (int h = 0; h < HOTBAR; h++) {
                put(h, seq, acked);
            }
        }
        Arrays.fill(next, UNKNOWN);
    }

    private void put(int h, long seq, long acked) {
        boolean other = items[h] != UNKNOWN && next[h] != UNKNOWN && next[h] != items[h] && acked > seqs[h];
        shows = other ? shows | 1 << h : shows & ~(1 << h);
        proven &= ~(1 << h);
        items[h] = next[h];
        seqs[h] = seq;
    }

    /**
     * The packet just written is for slot {@code held}, in hand on the server, and ends its use. A finished meal is one,
     * and the {@code S19} before it ends whatever the client uses by then: no older packet of another slot shows whether
     * that came (physics oracle, shapes with items, seed 41049).
     */
    public void ended(int held) {
        int mask = held >= 0 && held < HOTBAR ? 1 << held : 0;
        shows &= mask;
        proven &= mask;
    }

    /** The server takes another slot into the client's hand: which one it uses is not known. */
    public void changed() {
        shows = 0;
        proven = 0;
    }

    /** The client may have moved or made its stacks itself, or starts with none. */
    public void forget() {
        Arrays.fill(items, UNKNOWN);
        changed();
    }

    /** {@code C08} with {@code item} from hotbar slot {@code held}, which is surely the client's. */
    public void used(int held, int item) {
        if (held >= 0 && held < HOTBAR && (shows >> held & 1) != 0 && item == items[held]) {
            proven |= 1 << held;
        }
    }

    /** The client surely has every change of hotbar slot {@code held} the server wrote. */
    public boolean proven(int held) {
        return held >= 0 && held < HOTBAR && (proven >> held & 1) != 0;
    }
}
