package com.rajozost.anticheat.core.self;

import java.util.Arrays;

/**
 * The hotbar slots that surely hold a stack with Knockback on the client. Known is only what the server wrote
 * ({@code ConnectionEvents.serverSlotKnockback}): from the answer to the first transaction after it until another stack is
 * written to the slot, or the client may have moved or lost the stack itself. A stack written over it that has Knockback too
 * (the same sword with more wear) leaves no gap. Network thread, no allocation.
 */
public final class KnockbackSlots {

    private static final int HOTBAR = 9;
    private static final int FIRST_SLOT = 36;
    private static final long NONE = Long.MAX_VALUE;

    /** Per slot: the transaction written before the first of the stacks with Knockback in it, or {@link #NONE}. */
    private final long[] since = new long[HOTBAR];
    /** The slots the next packet fills with a stack that has Knockback. */
    private int next;

    public KnockbackSlots() {
        forget();
    }

    /** The next packet's stack for window 0's {@code slot} has Knockback. */
    public void item(int slot) {
        int h = slot - FIRST_SLOT;
        if (h >= 0 && h < HOTBAR) {
            next |= 1 << h;
        }
    }

    /** {@code S2F} written after transaction {@code seq}. */
    public void setSlot(int windowId, int slot, long seq) {
        int h = slot - FIRST_SLOT;
        if (windowId > 0) {
            // Another window holds the hotbar at other indices.
            forget();
        } else if (windowId == 0 && h >= 0 && h < HOTBAR) {
            put(h, seq);
        }
        next = 0;
    }

    /** {@code S30} written after transaction {@code seq}. */
    public void windowItems(int windowId, long seq) {
        if (windowId != 0) {
            forget();
        } else {
            for (int h = 0; h < HOTBAR; h++) {
                put(h, seq);
            }
        }
        next = 0;
    }

    private void put(int h, long seq) {
        if ((next & 1 << h) == 0) {
            since[h] = NONE;
        } else if (since[h] == NONE) {
            since[h] = seq;
        }
    }

    /** The client may have moved its stacks itself, or starts with none. */
    public void forget() {
        Arrays.fill(since, NONE);
    }

    /** The client may have taken the stack out of hotbar slot {@code h} (0-8). */
    public void forget(int h) {
        if (h >= 0 && h < HOTBAR) {
            since[h] = NONE;
        } else {
            forget();
        }
    }

    /** A client that answered transaction {@code acked} surely has Knockback in hotbar slot {@code h} (0-8). */
    public boolean surely(int h, long acked) {
        return h >= 0 && h < HOTBAR && since[h] != NONE && acked > since[h];
    }
}
