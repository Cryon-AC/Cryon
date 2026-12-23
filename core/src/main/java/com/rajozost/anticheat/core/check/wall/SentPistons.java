package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import java.util.Arrays;

/**
 * The pistons one client was told to move ({@code S24}), newest last in a ring, by {@link BlockSync}'s lock. Per entry:
 * the piston, the sequence sent before it, the client tick from which it certainly had it ({@link Long#MIN_VALUE} until
 * a tick answered past the sequence), the move it carries (null if the platform did not find it), when it was written,
 * and the sequences the server's echo (moving blocks) and end (placed blocks) of it were written after, at the move's
 * cells.
 */
final class SentPistons {
    private static final int PISTONS = 32;
    private final long[] pistons = new long[PISTONS];
    private final long[] sentAfter = new long[PISTONS];
    private final long[] hadSince = new long[PISTONS];
    private final PistonMove[] moveOf = new PistonMove[PISTONS];
    private final long[] writtenAt = new long[PISTONS];
    private final long[] echoMin = new long[PISTONS];
    private final long[] echoMax = new long[PISTONS];
    private final long[] endMin = new long[PISTONS];
    private final long[] endMax = new long[PISTONS];
    private int count;
    private int next;
    private long clientTicks;
    /**
     * Entries with a move written in the last {@link BlockSync#WINDOW_NANOS} (a block change then looks for its cell).
     */
    private int moveCount;

    void clear() {
        count = 0;
        moveCount = 0;
        Arrays.fill(moveOf, null);
    }

    void clientTick() {
        clientTicks++;
    }

    void sent(int x, int y, int z, long sequence, PistonMove move, long nanos) {
        if (moveOf[next] != null) {
            moveCount--;
        }
        pistons[next] = BlockKeys.block(x, y, z);
        sentAfter[next] = sequence;
        hadSince[next] = Long.MIN_VALUE;
        moveOf[next] = move;
        writtenAt[next] = nanos;
        echoMin[next] = Long.MAX_VALUE;
        echoMax[next] = Long.MIN_VALUE;
        endMin[next] = Long.MAX_VALUE;
        endMax[next] = Long.MIN_VALUE;
        if (move != null) {
            moveCount++;
        }
        next = (next + 1) % PISTONS;
        if (count < PISTONS) {
            count++;
        }
    }

    /** A block change for one of a recent move's cells: the server's echo of the move (36) or its end. */
    void blockSent(int x, int y, int z, int state, long sequence, long nanos) {
        if (moveCount == 0) {
            return;
        }
        for (int k = 1; k <= count; k++) {
            int i = (next - k + PISTONS) % PISTONS;
            PistonMove m = moveOf[i];
            if (m == null) {
                continue;
            }
            if (nanos - writtenAt[i] >= BlockSync.WINDOW_NANOS) {
                moveOf[i] = null;
                moveCount--;
                continue;
            }
            if (sequence < sentAfter[i] || m.cellAt(x, y, z) < 0) {
                continue;
            }
            if (state >>> 4 == 36) {
                echoMin[i] = Math.min(echoMin[i], sequence);
                echoMax[i] = Math.max(echoMax[i], sequence);
            } else {
                endMin[i] = Math.min(endMin[i], sequence);
                endMax[i] = Math.max(endMax[i], sequence);
            }
        }
    }

    /** See {@link BlockSync#pistonList}. */
    int list(long ackedSequence, long nowNanos, boolean legacy, PistonMove[] moves, int[] events, int max) {
        if (moveCount == 0) {
            return 0;
        }
        int n = 0;
        for (int k = count; k >= 1; k--) {
            int i = (next - k + PISTONS) % PISTONS;
            PistonMove m = moveOf[i];
            if (m == null || nowNanos - writtenAt[i] >= BlockSync.WINDOW_NANOS || newer(i, k)) {
                continue;
            }
            if (ackedSequence > endMax[i] && endMax[i] != Long.MIN_VALUE) {
                continue; // the client certainly holds the placed blocks
            }
            if (legacy && !m.legacyExact) {
                // A move a 1.7 client plays differently from the server's list: not followed, its cells stay
                // unknown to the prediction.
                continue;
            }
            if (n == max) {
                return -1;
            }
            moves[n] = m;
            events[n * 3] = status(ackedSequence, sentAfter[i], sentAfter[i]);
            events[n * 3 + 1] = status(ackedSequence, echoMin[i], echoMax[i]);
            events[n * 3 + 2] = status(ackedSequence, endMin[i], endMax[i]);
            n++;
        }
        return n;
    }

    /** True if an S24 newer than ring entry {@code i} ({@code k} back) is for the same piston. */
    private boolean newer(int i, int k) {
        for (int j = k - 1; j >= 1; j--) {
            if (pistons[(next - j + PISTONS) % PISTONS] == pistons[i]) {
                return true;
            }
        }
        return false;
    }

    /** Written after transactions {@code min..max} ({@link Long#MAX_VALUE}: not yet): handled before the tick? */
    private static int status(long acked, long min, long max) {
        if (min == Long.MAX_VALUE || acked < min) {
            return PredictionWorld.PISTON_NO;
        }
        return acked > max ? PredictionWorld.PISTON_YES : PredictionWorld.PISTON_MAYBE;
    }

    /** See {@link BlockSync#pistonPhase}. */
    int phase(int x, int y, int z, long ackedSequence) {
        long key = BlockKeys.block(x, y, z);
        for (int k = 1; k <= count; k++) {
            int i = (next - k + PISTONS) % PISTONS;
            if (pistons[i] != key) {
                continue;
            }
            if (ackedSequence < sentAfter[i]) {
                return BlockSync.PISTON_BEFORE;
            }
            if (ackedSequence == sentAfter[i]) {
                return BlockSync.PISTON_MOVING;
            }
            if (hadSince[i] == Long.MIN_VALUE) {
                hadSince[i] = clientTicks;
            }
            return clientTicks - hadSince[i] >= BlockSync.PISTON_TICKS ? BlockSync.PISTON_DONE
                    : BlockSync.PISTON_MOVING;
        }
        return BlockSync.PISTON_NONE;
    }
}
