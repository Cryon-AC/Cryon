package com.rajozost.anticheat.core.self;

import java.util.Arrays;

/**
 * When a 1.7/1.8 client may be told how worn the sword in its hand is. Every hit that lands wears the sword, and the
 * {@code S2F} for it ends the client's sword block in {@code EntityPlayer.onUpdate} (the stack in hand is another one)
 * without a {@code C07}: the server goes on blocking for a player who does not, and nothing tells that client from one
 * that keeps its releases back. So in a fight that packet waits for the end of the block, or {@link #WAIT_NANOS}
 * without one. The client wears its sword by itself for every hit it sends, so it only sees its own count for a moment
 * longer. Any other change of the stack goes out at once. Network thread only; no verdict.
 */
public final class SwordWear {

    /** How long a client that uses nothing waits: longer than the time from a hit to the block that follows it. */
    static final long WAIT_NANOS = 1_000_000_000L;
    /**
     * A sword with fewer hits left is never kept back: the client counts every hit it sends, also those that do not land,
     * and would break its sword before the server does.
     */
    static final int LAST_HITS = 40;
    private static final int HOTBAR = 9;
    private static final int NONE = -1;

    /** The newest stack the server wrote for each hotbar slot, sent or waiting: item id and count, or {@link #NONE}. */
    private final int[] items = new int[HOTBAR];
    private final int[] damages = new int[HOTBAR];
    private final long[] tags = new long[HOTBAR];
    /** The client hit something and opened no window since. */
    private boolean fighting;
    /** The client uses its item, as far as its own packets tell. */
    private boolean using;
    /** The hotbar slot whose packet waits, or {@link #NONE}. */
    private int waiting = NONE;
    private long since;
    /** The packet waits for nothing any more. */
    private boolean over;

    public SwordWear() {
        Arrays.fill(items, NONE);
    }

    /** {@code C02} attack: a client drops its attack clicks while it uses an item. */
    public void attacked() {
        fighting = true;
        using = false;
    }

    /** {@code C08} with the item in hand. */
    public void used() {
        using = true;
    }

    /** {@code C07} RELEASE, or another slot in hand: the packet ends nothing now. */
    public void stopped() {
        using = false;
        over = true;
    }

    /** A window opens or is clicked in: the client's clicks name the stack as it sees it. */
    public void window() {
        fighting = false;
        over = true;
    }

    /**
     * The server writes a stack for hotbar slot {@code slot} (0-8). {@code hand}: the slot in the client's hand;
     * {@code tag}: any number that stands for the stack's NBT. True if the packet has to wait: it replaces the one that
     * waits already. False: it goes out, and one waiting for the same slot is obsolete.
     */
    public boolean waits(long nanos, int slot, int hand, int id, int count, int damage, long tag) {
        int item = id << 8 | count & 0xFF;
        boolean worn = items[slot] == item && tags[slot] == tag && damage > damages[slot];
        items[slot] = item;
        tags[slot] = tag;
        damages[slot] = damage;
        if (worn && fighting && slot == hand && (waiting == NONE || waiting == slot)
                && uses(id) - damage >= LAST_HITS) {
            if (waiting == NONE) {
                waiting = slot;
                since = nanos;
                over = false;
            }
            return true;
        }
        if (waiting == slot) {
            waiting = NONE;
        }
        if (slot == hand) {
            using = false;
        }
        return false;
    }

    /** The server writes every stack anew: what waits is obsolete, and what the hotbar holds comes with {@link #holds}. */
    public void rewritten() {
        waiting = NONE;
        using = false;
        Arrays.fill(items, NONE);
    }

    /** After {@link #rewritten}: the stack the server wrote for hotbar slot {@code slot}. */
    public void holds(int slot, int id, int count, int damage, long tag) {
        items[slot] = id << 8 | count & 0xFF;
        damages[slot] = damage;
        tags[slot] = tag;
    }

    public boolean waiting() {
        return waiting != NONE;
    }

    /** Whether the waiting packet goes out now. */
    public boolean due(long nanos) {
        return waiting != NONE && (over || !using && nanos - since >= WAIT_NANOS);
    }

    /** The waiting packet goes out. */
    public void sent() {
        waiting = NONE;
    }

    /** {@code Item.getMaxDamage} of the 1.8 swords; 0 for anything else. */
    private static int uses(int id) {
        switch (id) {
            case 268: // wood
                return 59;
            case 272: // stone
                return 131;
            case 267: // iron
                return 250;
            case 276: // diamond
                return 1561;
            default: // gold (283) has fewer than LAST_HITS
                return 0;
        }
    }
}
