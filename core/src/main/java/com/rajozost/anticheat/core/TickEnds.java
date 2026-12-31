package com.rajozost.anticheat.core;

/**
 * The ends of a 1.21.2+ client's ticks as it sends them itself ({@link ConnectionEvents#clientTickDone}). Every tick
 * has one, so the movement packets between two of them came from one tick, and what follows the tick's movement packet
 * before its end was sent out of vanilla's order ({@code Minecraft.tick}: the keys and clicks, then the player's own
 * tick, whose last packet is its movement, then {@code CLIENT_TICK_END}; the server's packets are answered between
 * ticks).
 */
public final class TickEnds {

    private boolean read;
    /** Movement packets of the client's own ticks since the last end, and how many of them are surely one. */
    private int moves;
    private int sureMoves;
    /** {@code PlayerContext.packetAnswers} at the last end. */
    private long answersAtEnd;
    private boolean secondMove;
    private long endedAt;
    /** Ticks that ended without any movement packet since the last one ({@code PlayerContext.ticksMissing}). */
    private int unseen;

    /**
     * A movement packet that answers nothing. {@code sure}: it cannot be an answer the model did not know, nor one that
     * ViaVersion wrote for an item use.
     */
    void onMove(boolean sure) {
        moves++;
        secondMove = false;
        if (sure) {
            secondMove = read && sureMoves > 0;
            sureMoves++;
        }
    }

    /** The client's tick ended, {@code answers} being its answers to teleports and rotations so far. */
    void onEnd(long answers, long nanos) {
        endedAt = nanos;
        if (moves == 0) {
            unseen++;
        }
        read = true;
        moves = 0;
        sureMoves = 0;
        answersAtEnd = answers;
    }

    /** None were the client's: it is of a release that sends none, and a translator made them up. */
    void forget() {
        read = false;
        secondMove = false;
        moves = 0;
        sureMoves = 0;
        unseen = 0;
    }

    /** After the tick listeners: the packet that ended their span has shown them the ticks before it. */
    void nextTick() {
        unseen = 0;
    }

    /**
     * Ticks since the last tick-ending flying packet that ended without one: a dead player's, whose movement packets
     * ViaVersion drops.
     */
    int unseen() {
        return unseen;
    }

    long answersAtEnd() {
        return answersAtEnd;
    }

    /** The client's own tick ends arrive: no tick is ever hidden, and each packet's tick is known. */
    public boolean read() {
        return read;
    }

    /** When the last end arrived, {@code System.nanoTime()}; meaningful for a client whose ends are {@link #read}. */
    public long endedAt() {
        return endedAt;
    }

    /** Movement packets of the client's own ticks since the last end; meaningful for a client whose ends are read. */
    public int moves() {
        return moves;
    }

    /**
     * The current tick has surely sent its movement packet, and has not ended: whatever a click or a key sends now is
     * after it.
     */
    public boolean moved() {
        return read && sureMoves > 0;
    }

    /**
     * Valid during {@link PlayerEvents.TickListener} callbacks: the client's tick had sent its movement packet before
     * this one.
     */
    public boolean secondMove() {
        return secondMove;
    }
}
