package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;

/** The states one cell may have on the client, as {@link ClientBlocks} finds them one after the other. */
final class CellStates {

    private static final int NONE = -2;
    /** For {@link #event}: what comes now hangs on nothing that another cell hangs on as well. */
    static final long ALONE = 0L;
    private static final long NOTHING = Long.MIN_VALUE;

    private int one;
    private int other;
    /** Not known, or more than two. */
    boolean unclear;
    /** {@link #unclear} because the state before a change was never read. */
    boolean unseen;
    /** The server's world was asked, or what it held at an earlier action. */
    boolean guess;
    /** What the states added from now on came with: a packet (above 0), an own action (below), or {@link #ALONE}. */
    long event;
    private long by;

    void clear() {
        one = NONE;
        other = NONE;
        unclear = false;
        unseen = false;
        guess = false;
        event = ALONE;
        by = NOTHING;
    }

    /** It is {@code state}, whatever was found before. */
    void only(int state) {
        boolean guessed = guess;
        clear();
        guess = guessed;
        add(state);
    }

    void add(int state) {
        if (state == BlockStates.UNKNOWN) {
            lose();
        } else if (one == NONE) {
            one = state;
        } else if (state != one || other != NONE) {
            by = by == NOTHING || by == event ? event : ALONE;
            if (other == NONE) {
                other = state;
            } else if (state != one && state != other) {
                lose();
            }
        }
    }

    void addBefore(int state, boolean holds) {
        add(holds ? state : BlockStates.UNKNOWN);
        unseen = unclear;
    }

    void lose() {
        unclear = true;
        unseen = false;
    }

    /** One of them is the block of a table with that trait. */
    boolean either(ClientBlocks blocks, int trait) {
        return blocks.is(one, trait) || blocks.is(other, trait);
    }

    int state() {
        return unclear ? BlockStates.UNKNOWN : other == NONE ? one : BlockStates.either(one, other);
    }

    /**
     * {@link BlockStates#decidedBy}, an even number, or 0 if no other cell changes with this one. {@link
     * BlockStates#either} has air last, also where the client had that first: then it is not that of a cell that lost
     * its block with the same event.
     */
    long decidedBy() {
        return by == NOTHING ? ALONE : 4L * by + (by != ALONE && one == 0 ? 2L : 0L);
    }
}
