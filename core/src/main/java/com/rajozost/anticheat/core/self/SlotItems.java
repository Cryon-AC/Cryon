package com.rajozost.anticheat.core.self;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.Arrays;

/**
 * Modern servers: which item the server last put into each slot in reach of the hands ({@link
 * ConnectionEvents#serverSlotItem}). A slot packet that brings the same item again (a shield that took a hit) stops no
 * use of a 1.20+ client: {@code LivingEntity.updatingUsingItem} compares only the item.
 */
public final class SlotItems {

    private static final int FIRST = 36;
    /** The hotbar's and the off hand's. */
    private static final int SLOTS = 10;
    private static final int UNKNOWN = Integer.MIN_VALUE;

    private final int[] items = new int[SLOTS];
    private int next = UNKNOWN;

    public SlotItems() {
        forget();
    }

    /** The item of the own window's slot in the next slot packet. */
    public void item(int windowId, int item) {
        next = windowId == 0 ? item : UNKNOWN;
    }

    /** A packet for that slot of the own window: true if it brings the item that the client surely has there. */
    public boolean again(int slot) {
        int item = next;
        next = UNKNOWN;
        int i = slot - FIRST;
        if (i < 0 || i >= SLOTS) {
            return false;
        }
        boolean same = item != UNKNOWN && item != ConnectionEvents.ITEM_EMPTY && items[i] == item;
        items[i] = item;
        return same;
    }

    /** The client moved its stacks itself, or the server sent them all. */
    public void forget() {
        Arrays.fill(items, UNKNOWN);
    }
}
