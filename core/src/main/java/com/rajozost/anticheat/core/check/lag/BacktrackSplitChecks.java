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
 * order and the server wrote them at most {@value #MAX_GAP_MS} ms apart. The second answer is late when
 * <ul>
 *   <li>it came more than {@value #MIN_APART_MS} ms (+ {@code margin}) after the first: longer than a frame at 40 fps.
 *   A client at 60 or 40 fps stays in step with the server's ticks, so its frames can begin between the two for
 *   seconds on end;</li>
 *   <li>it lost more to the first than the two were written apart. A frame of {@code T} ms begins between packets
 *   {@code g} ms apart in {@code g} of {@code T} cases and costs {@code T - g} then, so with {@code T - g > g} at most
 *   half of a slower client's pairs are late. Jitter and loss delay either packet and stay below that too;</li>
 *   <li>the first answer did not come with a client tick ({@value #SAME_FRAME_MS} ms), or a tick came well between the
 *   two. Around 20 fps, in step with the server as well, every frame has its tick, so every answer comes with one and
 *   no tick comes between.</li>
 * </ul>
 * Each late pair counts {@code +1}, a pair whose first answer came with a tick {@code -}{@value #WITH_TICK}, any other
 * {@code -}{@value #ON_TIME}, never below 0: that only climbs when more than two thirds are late. A pair on time whose
 * first answer was released together with the one before it says nothing (a hold ends that way) and counts 0. Fails at
 * {@value #EVIDENCE} and starts over. Measured on simulated legit lines (docs): at most 7.
 *
 * <p>O(1) per move, answer and tick, no allocation.
 */
public final class BacktrackSplitChecks implements PlayerContext.TransactionListener, PlayerContext.EntityMoveListener,
        PlayerContext.TickListener, AttackListener {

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
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_H);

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
    public void onClientTick(PlayerContext player, long nanos) {
        lastTick = nanos;
        if (nanos - lastAnswer <= SAME_FRAME_MS * MS) {
            withTick = true;
        } else if (laterTick == 0L && nanos - lastAnswer > MIN_APART_MS * MS) {
            laterTick = nanos;
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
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
        CheckSettings s = config.get().get(CheckType.BACKTRACK_H);
        if (!s.enabled) {
            return;
        }
        judged++;
        if (ticked || lost <= gap || apart <= MIN_APART_MS * MS + (long) (s.margin * MS)) {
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
