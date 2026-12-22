package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;

import java.util.Arrays;
import java.util.function.Supplier;

/**
 * BacktrackH: the answer to the transaction written right after the other players' moves comes later than the one
 * written right before them, tick after tick. See {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>The server writes a transaction at the start of a tick and one more after the tick's entity moves, normally a few
 * milliseconds later. The client answers both in the first frame that has them, so the second answer comes when the
 * first did, or, when a frame began between the two, one frame later. A client that delays the moves, or only claims to
 * have seen them later, holds the second answer and lets the first through, which leaves its ping alone.
 *
 * <p>A pair is judged while fighting (an own attack in the last {@value #COMBAT_MS} ms) when both were answered in
 * order and the server wrote them at most {@value #MAX_GAP_MS} ms apart. The second answer is late when it lost more
 * than {@value #MIN_LATE_MS} ms (+ {@code margin}), and more than the gap between the two, to the first. A frame can
 * begin between two packets {@code g} ms apart in {@code g} of its {@code T} ms, and costs {@code T - g} then, so at
 * any frame rate at most half of a vanilla client's pairs are late. Jitter and loss delay either packet, so they stay
 * below that too (measured: 35 % with 60 ms of jitter each way). Each late pair counts {@code +1}, any other
 * {@code -}{@value #ON_TIME}, never below 0: that only climbs when more than two thirds are late. Fails at
 * {@value #EVIDENCE} and starts over.
 *
 * <p>O(1) per move and answer, no allocation.
 */
public final class BacktrackSplitChecks implements PlayerContext.TransactionListener, PlayerContext.EntityMoveListener,
        AttackListener {

    static final int COMBAT_MS = 2000;
    static final int MAX_GAP_MS = 24;
    static final int MIN_LATE_MS = 10;
    static final int ON_TIME = 2;
    static final int EVIDENCE = 25;
    /** Two failures confirm. */
    static final double WEIGHT = 2.0D;
    private static final int RING = 256;
    private static final long MS = 1_000_000L;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_H);

    /** Per sequence (modulo {@link #RING}): the sequence itself when a player moved right after it was written. */
    private final long[] movedAfter = new long[RING];
    private long lastAttack = Long.MIN_VALUE;
    private long lastSequence = -1L;
    private long lastRtt;
    private long lastAnswer;

    private int evidence;
    private int maxEvidence;
    private long judged;
    private long late;
    /** Late pairs since the evidence was last 0, and what they lost. */
    private int runLate;
    private long runLost;

    public BacktrackSplitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        Arrays.fill(movedAfter, -1L);
    }

    /** Hitting a mob is fighting too, an attack on an id the client was never sent is not. */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (attack.status != AttackResult.Status.UNKNOWN_TARGET) {
            lastAttack = attack.arrivalNanos;
        }
    }

    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        movedAfter[(int) (seqBefore & (RING - 1))] = seqBefore;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long before = sequence - 1L;
        boolean pair = before == lastSequence && movedAfter[(int) (before & (RING - 1))] == before;
        // What the second answer lost to the first: the answers' distance less that of the transactions.
        long lost = rttNanos - lastRtt;
        long gap = nanos - lastAnswer - lost;
        lastSequence = sequence;
        lastRtt = rttNanos;
        lastAnswer = nanos;
        if (!pair || gap > MAX_GAP_MS * MS || lastAttack == Long.MIN_VALUE || nanos - lastAttack > COMBAT_MS * MS) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.BACKTRACK_H);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (lost <= Math.max(MIN_LATE_MS * MS, gap) + (long) (s.margin * MS)) {
            evidence -= ON_TIME;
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
    public long judged() {
        return judged;
    }

    /** Pairs whose second answer was late. */
    public long late() {
        return late;
    }

    /** Highest evidence seen (for the trace statistics). */
    public int maxEvidence() {
        return maxEvidence;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.BACKTRACK_H;
    }
}
