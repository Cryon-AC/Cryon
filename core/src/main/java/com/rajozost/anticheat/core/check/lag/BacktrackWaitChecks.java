package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.function.Supplier;

/**
 * BacktrackF: the answer to an own transaction waits for the target's <em>next</em> move. See
 * {@code docs/checks/backtrack-fakelag.md}.
 *
 * <p>Smart Backtrack (LiquidBounce/FDPClient) holds every incoming packet after the player's own hits while the target
 * moves away, and lets them all through as soon as a move arrives that shows the target closer. The transactions held
 * with them are answered late when the target kept moving away and early when it turned towards the player: the delay
 * of an answer depends on a packet the server wrote <em>after</em> the transaction. A network cannot do that (TCP
 * delivers in order, a later packet cannot speed up or slow down an earlier one), at any ping and with any jitter.
 *
 * <p>Every transaction written in combat (within 1 s of a hit on the target) is paired with the first move of the
 * last attacked player written after it: farther or closer than its position before, both measured from where the
 * player is now (horizontal distance). That is the comparison the cheat makes (the target's new position against the
 * one it shows, from its own position). Measuring the position before from where the player was then made the
 * player's own uplink part of the direction: while a stall froze its reported position, a target that it chased read
 * as moving away, and the stall's late answers went with it (#176). The move chain is kept for each of the last
 * {@value #TARGETS} attacked players, so hitting two opponents in turn does not restart it (review 2026-12-20: it
 * did on every switch). A move beyond 6 blocks is not paired but keeps the chain's direction: restarting there cost
 * pairs on real traces and cannot make a legit difference anyway.
 * Its answer's delay over the floor (capped at 500 ms) is compared between "next move farther" and "next move closer",
 * separately for the direction of the move before (the target's motion carries on, so the strata keep the current
 * direction out of the comparison). Welch t per stratum, combined (Stouffer), over an exponentially weighted window
 * of about {@value #WINDOW} pairs.
 *
 * <p>Pairs with one cause count as one in the variance: answers that arrive together ({@value #BURST_MS} ms apart or less:
 * a lost packet releasing its backlog, or a client frame answering several at once), and answers whose next move is the
 * same one. A target on a line that loses packets stands still and then makes one long move, the next one of up to 17
 * transactions; taken for independent, a few such moves ran the t up by chance in long fights (#176, #469). For the same
 * reason each side needs {@value #MIN_CAUSES} causes that weigh about the same.
 *
 * <p>Fails at a combined t of {@value #Z_LIMIT} (+ {@code margin}) with a mean difference of at least
 * {@value #MIN_DIFF_MS} ms, from the {@value #WARMUP_PAIRS}th pair on. A failure empties the window, so the one that
 * confirms it is proof of its own: while the buffer holds the first, a t of {@value #REPEAT_Z_LIMIT} from
 * {@value #REPEAT_WARMUP_PAIRS} new pairs fails too. Over one sliding window the second failure was mostly the first
 * one again: a legit fight on a line that loses packets ran up a t of 3.5 by chance and still had it 227 pairs later.
 *
 * <p>The difference must also show in the ticks. A client at 10-20 fps answers up to a frame late, and what it does in
 * a fight ties its frames to the target's steps, so its answers can differ by 20 ms without a hold (#336). But it
 * answers at the start of a frame, before the frame's ticks: whatever its frame rate, no tick comes between the time
 * the packet is there and its answer. A hold lets the ticks through. So the time by which a client tick came after the
 * answer was due (written + floor) and before it must differ between the two as well, by {@value #MIN_SKIPPED_MS} ms
 * (measured: legit at most 3.7, cheats from 10.3).
 *
 * <p>Second rule, for a client that holds only what comes after the other players' moves: {@link SplitHold}, on the same
 * buffer.
 *
 * <p>O(1) per packet, no allocation: a ring of the last {@value #RING} transactions and {@value #TARGETS} targets.
 */
public final class BacktrackWaitChecks implements PlayerContext.TransactionListener, PlayerContext.EntityMoveListener,
        PlayerContext.TickListener, AttackListener {

    static final int WINDOW = 600;
    static final double Z_LIMIT = 3.5D;
    static final double REPEAT_Z_LIMIT = 2.5D;
    static final double MIN_DIFF_MS = 12.0D;
    static final double MIN_SKIPPED_MS = 6.0D;
    static final int MIN_PAIRS = 30;
    /** Causes per side of a stratum, where each weighs the same (Kish's effective sample size). */
    static final double MIN_CAUSES = 7.0D;
    /** Pairs before the first verdict: the weighted window must be about full. */
    static final int WARMUP_PAIRS = 400;
    static final int REPEAT_WARMUP_PAIRS = 300;
    private static final int RING = 128;
    /** Attacked players whose move chain is kept. */
    static final int TARGETS = 4;
    /** 6 blocks, squared: moves farther away are not paired. */
    private static final double MAX_DISTANCE_SQ = 36.0D;
    private static final long MS = 1_000_000L;
    private static final long COMBAT_NANOS = 1000L * MS;
    private static final long CAP_NANOS = 500L * MS;
    private static final double LAMBDA = 1.0D - 1.0D / WINDOW;
    private static final byte NONE = -1;
    /** Answers this close together are one burst. */
    static final long BURST_MS = 5L;
    private static final long BURST_NANOS = BURST_MS * MS;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_F);
    private final SplitHold split;

    // Per transaction (sequence modulo RING): which sequence the slot holds, its delay over the floor once answered,
    // and the stratum once its next move is known.
    private final long[] slotSeq = new long[RING];
    private final double[] slotExcess = new double[RING];
    /** How long after the answer was due the client still ran a tick without it (ms). */
    private final double[] slotSkipped = new double[RING];
    private final byte[] slotPrev = new byte[RING];
    private final byte[] slotNext = new byte[RING];
    /** The {@link #burst} the slot's answer arrived in. */
    private final long[] slotBurst = new long[RING];
    /** The slot's next move, by the last sequence before it. */
    private final long[] slotMove = new long[RING];

    private int target = -1;
    private long lastAttack = Long.MIN_VALUE;
    // Per kept target: its id (-1 free), last attack on it, and its move chain (horizontal position, NaN before the
    // first move; direction; the sequence before its last move).
    private final int[] chainId = new int[TARGETS];
    private final long[] chainAttack = new long[TARGETS];
    private final long[] chainMoveSeq = new long[TARGETS];
    private final byte[] chainDir = new byte[TARGETS];
    private final double[] chainX = new double[TARGETS];
    private final double[] chainZ = new double[TARGETS];

    // Weighted sums per stratum [previous direction][next direction], direction 0 = farther, 1 = closer: count, sum,
    // slotSkipped, and per closed cause the square of its deviations' sum and of its count.
    private final double[][] n = new double[2][2];
    private final double[][] sum = new double[2][2];
    private final double[][] skippedSum = new double[2][2];
    private final double[][] causeSq = new double[2][2];
    private final double[][] sizeSq = new double[2][2];
    private long lastTick = Long.MIN_VALUE / 2;
    private long burst;
    private long lastAnswerNanos = Long.MIN_VALUE / 2;
    // The open cause: its first pair's burst and move, and its pairs' count and sum per stratum.
    private long openBurst = -1L;
    private long openMove = -1L;
    private final double[][] openN = new double[2][2];
    private final double[][] openSum = new double[2][2];
    private long pairs;
    /** {@link #pairs} when the window was last emptied. */
    private long windowStart;
    private double lastZ;
    private double maxZ;

    public BacktrackWaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        this.split = new SplitHold(config, sink, check);
        java.util.Arrays.fill(slotSeq, -1L);
        java.util.Arrays.fill(slotBurst, -1L);
        java.util.Arrays.fill(chainId, -1);
    }

    private int chain(int entityId) {
        for (int c = 0; c < TARGETS; c++) {
            if (chainId[c] == entityId) {
                return c;
            }
        }
        return -1;
    }

    /**
     * Mobs are fighting too; an attack on an id the client was never sent (the server ignores it) is not: it would keep
     * every second "fighting", so the calm baselines were never learnt (review 2026-12-20).
     */
    @Override
    public boolean acceptsMobs() {
        return true;
    }

    @Override
    public void onAttack(PlayerContext player, AttackResult attack) {
        if (attack.status == AttackResult.Status.UNKNOWN_TARGET) {
            return;
        }
        target = attack.targetId;
        lastAttack = attack.arrivalNanos;
        split.onAttack(lastAttack);
        int c = chain(target);
        if (c < 0) {
            // A new target takes the chain attacked longest ago, from scratch.
            c = 0;
            for (int i = 1; i < TARGETS; i++) {
                if (chainId[i] == -1 || (chainId[c] != -1 && chainAttack[i] < chainAttack[c])) {
                    c = i;
                }
            }
            chainId[c] = target;
            chainMoveSeq[c] = -1;
            chainDir[c] = NONE;
            chainX[c] = Double.NaN;
        }
        chainAttack[c] = lastAttack;
    }

    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        split.onEntityMove(seqBefore);
        int c = chain(entityId);
        if (c < 0 || !player.self().hasPosition()) {
            return;
        }
        TrackedPlayer t = player.entities().get(entityId);
        if (t == null) {
            return;
        }
        double x = t.serverX();
        double z = t.serverZ();
        double beforeX = chainX[c];
        double beforeZ = chainZ[c];
        chainX[c] = x;
        chainZ[c] = z;
        if (beforeX != beforeX || (x == beforeX && z == beforeZ)) {
            return;
        }
        // Both distances from where the player is now (see class comment).
        double px = player.self().x();
        double pz = player.self().z();
        double distanceSq = (x - px) * (x - px) + (z - pz) * (z - pz);
        double before = (beforeX - px) * (beforeX - px) + (beforeZ - pz) * (beforeZ - pz);
        if (distanceSq == before || distanceSq > MAX_DISTANCE_SQ) {
            return;
        }
        byte dir = distanceSq < before ? (byte) 1 : (byte) 0;
        byte prev = chainDir[c];
        chainDir[c] = dir;
        long from = chainMoveSeq[c];
        if (seqBefore == from) {
            return; // only the first move after a transaction counts
        }
        chainMoveSeq[c] = seqBefore;
        if (entityId != target || prev == NONE || from < 0 || nanos - lastAttack > COMBAT_NANOS) {
            return;
        }
        for (long seq = Math.max(from + 1, seqBefore - RING + 1); seq <= seqBefore; seq++) {
            int i = (int) (seq & (RING - 1));
            if (slotSeq[i] == seq && slotNext[i] == NONE && slotExcess[i] >= 0.0D) {
                slotPrev[i] = prev;
                slotNext[i] = dir;
                slotMove[i] = seqBefore;
                add(player, i);
            } else if (slotSeq[i] != seq) {
                slotSeq[i] = seq;
                slotExcess[i] = -1.0D;
                slotPrev[i] = prev;
                slotNext[i] = dir;
                slotMove[i] = seqBefore;
            }
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        split.onTransactionAck(player, sequence, rttNanos, nanos);
        long floor = player.latency().floorNanos(nanos);
        if (floor < 0) {
            return;
        }
        double excess = Math.max(0L, Math.min(CAP_NANOS, rttNanos - floor)) / (double) MS;
        double skipped = Math.max(0L, Math.min(CAP_NANOS, lastTick - (nanos - rttNanos + floor))) / (double) MS;
        if (nanos - lastAnswerNanos > BURST_NANOS) {
            burst++;
        }
        lastAnswerNanos = nanos;
        int i = (int) (sequence & (RING - 1));
        if (slotSeq[i] == sequence && slotExcess[i] < 0.0D && slotNext[i] != NONE) {
            slotExcess[i] = excess;
            slotBurst[i] = burst;
            slotSkipped[i] = skipped;
            add(player, i);
        } else if (slotSeq[i] != sequence) {
            slotSeq[i] = sequence;
            slotExcess[i] = excess;
            slotSkipped[i] = skipped;
            slotBurst[i] = burst;
            slotNext[i] = NONE;
        }
    }

    /** Ends the open cause: the squared sum of its deviations goes into the variance. */
    private void closeCause() {
        for (int a = 0; a < 2; a++) {
            for (int b = 0; b < 2; b++) {
                if (openN[a][b] > 0.0D) {
                    double d = openSum[a][b] - openN[a][b] * (sum[a][b] / n[a][b]);
                    causeSq[a][b] += d * d;
                    sizeSq[a][b] += openN[a][b] * openN[a][b];
                    openN[a][b] = 0.0D;
                    openSum[a][b] = 0.0D;
                }
            }
        }
    }

    /** Counts the pair in slot {@code i}: its answer and its next move are both known. */
    private void add(PlayerContext player, int i) {
        if (slotBurst[i] != openBurst && slotMove[i] != openMove) {
            closeCause();
            openBurst = slotBurst[i];
            openMove = slotMove[i];
        }
        for (int a = 0; a < 2; a++) {
            for (int b = 0; b < 2; b++) {
                n[a][b] *= LAMBDA;
                sum[a][b] *= LAMBDA;
                skippedSum[a][b] *= LAMBDA;
                causeSq[a][b] *= LAMBDA;
                sizeSq[a][b] *= LAMBDA;
            }
        }
        int prev = slotPrev[i];
        int next = slotNext[i];
        double x = slotExcess[i];
        n[prev][next] += 1.0D;
        sum[prev][next] += x;
        skippedSum[prev][next] += slotSkipped[i];
        openN[prev][next] += 1.0D;
        openSum[prev][next] += x;
        pairs++;
        CheckSettings s = config.get().get(CheckType.BACKTRACK_F);
        double tSum = 0.0D;
        double diffSum = 0.0D;
        double skippedDiff = 0.0D;
        int strata = 0;
        for (int a = 0; a < 2; a++) {
            double n0 = n[a][0];
            double n1 = n[a][1];
            if (n0 < MIN_PAIRS || n1 < MIN_PAIRS || causes(a, 0) < MIN_CAUSES || causes(a, 1) < MIN_CAUSES) {
                continue;
            }
            double m0 = sum[a][0] / n0;
            double m1 = sum[a][1] / n1;
            // Variance of each mean from its causes, the open one included as it stands.
            double o0 = openSum[a][0] - openN[a][0] * m0;
            double o1 = openSum[a][1] - openN[a][1] * m1;
            double se = Math.sqrt((causeSq[a][0] + o0 * o0) / (n0 * n0) + (causeSq[a][1] + o1 * o1) / (n1 * n1) + 1.0D);
            tSum += (m0 - m1) / se;
            diffSum += m0 - m1;
            skippedDiff += skippedSum[a][0] / n0 - skippedSum[a][1] / n1;
            strata++;
        }
        if (strata == 0) {
            return;
        }
        double z = tSum / Math.sqrt(strata);
        double diff = diffSum / strata;
        lastZ = z;
        boolean repeat = windowStart > 0L && check.buffer() > 0.0D;
        if (pairs - windowStart < (repeat ? REPEAT_WARMUP_PAIRS : WARMUP_PAIRS)) {
            return;
        }
        if (z > maxZ) {
            maxZ = z;
        }
        if (z >= (repeat ? REPEAT_Z_LIMIT : Z_LIMIT) + s.margin && diff >= MIN_DIFF_MS
                && skippedDiff / strata >= MIN_SKIPPED_MS && s.enabled) {
            emptyWindow();
            check.fail(player, s, sink, z, String.format(
                    "answers waited for the target's next move: %.0f ms later when it moved away next than when it"
                            + " came closer (t %.1f, %d pairs)", diff, z, pairs));
        } else {
            check.pass(s);
        }
    }

    private void emptyWindow() {
        for (int a = 0; a < 2; a++) {
            for (int b = 0; b < 2; b++) {
                n[a][b] = 0.0D;
                sum[a][b] = 0.0D;
                skippedSum[a][b] = 0.0D;
                causeSq[a][b] = 0.0D;
                sizeSq[a][b] = 0.0D;
                openN[a][b] = 0.0D;
                openSum[a][b] = 0.0D;
            }
        }
        windowStart = pairs;
    }

    /** How many causes of the same weight the pairs of a side are worth. */
    private double causes(int prev, int next) {
        double count = n[prev][next];
        return count * count / (sizeSq[prev][next] + openN[prev][next] * openN[prev][next]);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        lastTick = nanos;
        split.onClientTick(nanos);
    }

    public long pairs() {
        return pairs;
    }

    public double lastZ() {
        return lastZ;
    }

    /** Highest combined t since the warm-up (for the trace statistics). */
    public double maxZ() {
        return maxZ;
    }

    /** Answers {@link SplitHold} judged. */
    public long splitJudged() {
        return split.judged();
    }

    /** Those that came late. */
    public long splitLate() {
        return split.late();
    }

    /** Its highest evidence (for the trace statistics). */
    public int splitEvidence() {
        return split.maxEvidence();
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
        return type == CheckType.BACKTRACK_F;
    }
}
