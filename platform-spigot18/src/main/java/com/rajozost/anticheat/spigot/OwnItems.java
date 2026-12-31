package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

/**
 * Where the inventory of a 1.8 server and the client's differ at a right click. The client moves stacks in its windows and
 * takes the arrow it shoots before the server has read of it, and has an arrow it picked up only after the slot packet. A
 * use the server's inventory promises may then never begin, so it is not sure. Owned by the connection's thread.
 */
final class OwnItems {

    /** The slots of window 0 that {@code InventoryPlayer.hasItem} looks through. */
    static final int FIRST_SLOT = 9;
    static final int ARROW = 262;
    /**
     * Server ticks until the main thread has handled a packet: the tick it came in had handled its packets before, and the
     * next one handles them before it writes anything ({@code MinecraftServer.B}).
     */
    private static final int HANDLED = 2;
    private static final int NEVER = Integer.MIN_VALUE / 2;

    /** The server ticks of the client's last window click and its last release of an item. */
    private int clicked = NEVER;
    private int released = NEVER;
    /** The slots with arrows as last written, a bit each; {@link #complete}: every other slot has none. */
    private long arrows;
    private boolean complete;
    /** The transaction written before the first of them. */
    private long arrowsSeq = -1L;

    /** {@code C0E} while server tick {@code tick} is the last one that wrote to the client. */
    void clicked(int tick) {
        clicked = tick;
        arrows = 0L;
        complete = false;
    }

    /** {@code C07 RELEASE_USE_ITEM}, as {@link #clicked}. */
    void released(int tick) {
        released = tick;
    }

    /** {@code S2F} of window 0's {@code slot}, written after transaction {@code sent}. */
    void slot(int slot, boolean arrow, long sent) {
        long bit = 1L << slot;
        write(arrow ? arrows | bit : arrows & ~bit, sent);
    }

    /** {@code S30} of window 0; {@code all}: every slot could be read. */
    void window(long arrows, boolean all, long sent) {
        write(arrows, sent);
        complete = all;
    }

    /** Another window holds the same slots at other places: what comes there is not followed. */
    void otherWindow() {
        complete = false;
    }

    private void write(long next, long sent) {
        if (arrows == 0L && next != 0L) {
            arrowsSeq = sent;
        }
        arrows = next;
    }

    /** The client's stack may be another than the server's, as it moved one the server may not have moved yet. */
    boolean moved(int tick) {
        return tick - clicked < HANDLED;
    }

    /**
     * What the right click does ({@code ConnectionEvents.USE_*}): {@code kind} by the server's inventory; {@code other}:
     * the client names another item than the server has there; {@code acked}: the transaction it has answered.
     */
    int kind(int kind, boolean other, ServerEngine engine, Object player, int slot, int tick, long acked) {
        boolean bow = kind == ConnectionEvents.USE_BOW;
        if (moved(tick) && (other || bow) || bow && (arrows == 0L ? complete : acked <= arrowsSeq)
                || bow && tick - released < HANDLED && engine.lastArrow(player, slot)) {
            return ConnectionEvents.USE_UNCLEAR;
        }
        return kind;
    }
}
