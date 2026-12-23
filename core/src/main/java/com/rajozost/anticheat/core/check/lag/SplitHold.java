package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * BacktrackF's second rule ({@link BacktrackWaitChecks} owns it and its buffer): the answer to the transaction written
 * right after the other players' moves comes later than the one written right before them, tick after tick. See
 * {@code docs/checks/backtrack-fakelag.md}.
 */
final class SplitHold {

    static final int COMBAT_MS = 2000;
    static final int MAX_GAP_MS = 24;
    static final int MIN_APART_MS = 28;
    static final int SAME_FRAME_MS = 5;
    static final int ON_TIME = 2;
    static final int WITH_TICK = 1;
    static final int EVIDENCE = 15;
    /** Two failures confirm. */
    static final double WEIGHT = 2.0D;
    private static final int RING = 256;
    private static final long MS = 1_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check;

    /** Per sequence (modulo {@link #RING}): the sequence itself when a player moved right after it was written. */
    private final long[] movedAfter = new long[RING];
    private long lastAttack = Long.MIN_VALUE;
    private long lastSequence = -1L;
    private long lastRtt;
    private long lastAnswer;
    private long lastTick = Long.MIN_VALUE / 2;
    /** The last answer came with a client tick, before or after it. */
    private boolean withTick;
    /** The first tick more than a 40 fps frame after the last answer, 0 before it. */
    private long laterTick;
    /** The last answer came together with the one before it. */
    private boolean together;

    private int evidence;
    private int maxEvidence;
    private long judged;
    private long late;
    /** Late pairs since the evidence was last 0, and what they lost. */
    private int runLate;
    private long runLost;

    SplitHold(Supplier<CheckConfig> config, ViolationSink sink, SubCheck check) {
        this.config = config;
        this.sink = sink;
        this.check = check;
        Arrays.fill(movedAfter, -1L);
    }

    void onAttack(long nanos) {
        lastAttack = nanos;
    }

    void onEntityMove(long seqBefore) {
        movedAfter[(int) (seqBefore & (RING - 1))] = seqBefore;
    }

    void onClientTick(long nanos) {
        lastTick = nanos;
        if (nanos - lastAnswer <= SAME_FRAME_MS * MS) {
            withTick = true;
        } else if (laterTick == 0L && nanos - lastAnswer > MIN_APART_MS * MS) {
            laterTick = nanos;
        }
    }

    void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long before = sequence - 1L;
        boolean pair = before == lastSequence && movedAfter[(int) (before & (RING - 1))] == before;
        // What the second answer lost to the first: the answers' distance less that of the transactions.
        long lost = rttNanos - lastRtt;
        long apart = nanos - lastAnswer;
        long gap = apart - lost;
        // A tick well between the two answers ran in a frame that had the second transaction.
        boolean ticked = withTick && (laterTick == 0L || nanos - laterTick <= SAME_FRAME_MS * MS);
        boolean released = together;
        lastSequence = sequence;
        lastRtt = rttNanos;
        lastAnswer = nanos;
        withTick = nanos - lastTick <= SAME_FRAME_MS * MS;
        laterTick = 0L;
        together = apart <= SAME_FRAME_MS * MS;
        if (!pair || gap > MAX_GAP_MS * MS || lastAttack == Long.MIN_VALUE || nanos - lastAttack > COMBAT_MS * MS) {
            return;
        }
        CheckSettings s = config.get().get(check.type);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (ticked || lost <= gap || apart <= MIN_APART_MS * MS) {
            evidence -= ticked ? WITH_TICK : released ? 0 : ON_TIME;
            if (evidence <= 0) {
                clear();
            }
            check.pass(s);
            return;
        }
        late++;
        runLate++;
        runLost += lost;
        maxEvidence = Math.max(maxEvidence, ++evidence);
        if (evidence >= EVIDENCE) {
            double mean = runLost / (double) runLate / MS;
            int of = runLate;
            clear();
            check.failWeighted(player, s, sink, WEIGHT, mean, String.format(java.util.Locale.ROOT,
                    "answers after the moves of others come %.0f ms behind the ones before them (%d late, %.0f%% of all)",
                    mean, of, 100.0D * late / judged));
        }
    }

    private void clear() {
        evidence = 0;
        runLate = 0;
        runLost = 0L;
    }

    /** Pairs judged. */
    long judged() {
        return judged;
    }

    /** Pairs whose second answer was late. */
    long late() {
        return late;
    }

    /** Highest evidence seen (for the trace statistics). */
    int maxEvidence() {
        return maxEvidence;
    }
}
