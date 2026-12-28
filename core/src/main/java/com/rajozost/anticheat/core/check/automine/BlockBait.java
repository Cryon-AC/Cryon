package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.core.ConnectionEvents;

import java.util.function.IntConsumer;

/**
 * One block that only this client is shown for a moment, where its player cannot see it. The bait is on the client's
 * screen from its answer to the transaction written right after the block to that right after its removal, so a dig there
 * between the two was made by something that reads the client's world. Network thread.
 */
public final class BlockBait {

    /** {@link #answered}: nothing to judge yet. */
    static final int NONE = -1;
    /** The client dug it. */
    public static final int TAKEN = 0;
    /** The client dug other blocks all the while. */
    public static final int LEFT_ALONE = 1;
    /** It says nothing: the client stopped digging, or something else changed the block. */
    public static final int VOID = 2;

    /** Other blocks the client must have started on while the bait was there, for leaving it alone to mean something. */
    private static final int OTHER_DIGS = 2;

    private boolean shown;
    private boolean counts;
    private boolean voided;
    private int x;
    private int y;
    private int z;
    /** The last transaction written before the block and before its removal; the client has it once it answers a later one. */
    private long shownAfter;
    private long goneAfter;
    private boolean seen;
    private boolean taken;
    private int others;
    private long judged;
    private IntConsumer report;

    void report(IntConsumer report) {
        this.report = report;
    }

    void changed(int action, int x, int y, int z, long sentSequence) {
        if (action == ConnectionEvents.BAIT_SHOWN || action == ConnectionEvents.BAIT_TEST) {
            shown = true;
            counts = action == ConnectionEvents.BAIT_SHOWN;
            voided = false;
            seen = false;
            taken = false;
            others = 0;
            this.x = x;
            this.y = y;
            this.z = z;
            shownAfter = sentSequence;
            goneAfter = Long.MAX_VALUE;
        } else if (shown) {
            goneAfter = sentSequence;
            voided |= action == ConnectionEvents.BAIT_VOID;
        }
    }

    boolean at(int x, int y, int z) {
        return shown && x == this.x && y == this.y && z == this.z;
    }

    /** The client started to dig a block; true if it was the bait. */
    boolean dug(int x, int y, int z) {
        if (at(x, y, z)) {
            taken |= seen;
            return true;
        }
        others += seen ? 1 : 0;
        return false;
    }

    /** The client answered transaction {@code sequence}: the result once the bait is gone on its side, else {@link #NONE}. */
    int answered(long sequence) {
        if (!shown) {
            return NONE;
        }
        seen |= sequence > shownAfter;
        if (goneAfter == Long.MAX_VALUE || sequence <= goneAfter) {
            return NONE;
        }
        shown = false;
        int result = voided ? VOID : taken ? TAKEN : others >= OTHER_DIGS ? LEFT_ALONE : VOID;
        IntConsumer to = report;
        report = null;
        if (to != null) {
            to.accept(result);
        }
        if (!counts || result == VOID) {
            return NONE;
        }
        judged++;
        return result;
    }

    long judged() {
        return judged;
    }
}
