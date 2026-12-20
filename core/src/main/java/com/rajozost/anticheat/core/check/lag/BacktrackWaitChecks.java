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
 * last attacked player written after it: farther or closer than the move before (horizontal distance to the player).
 * The move chain is kept for each of the last {@value #TARGETS} attacked players, so hitting two opponents in turn
 * does not restart it (review 2026-12-20: it did on every switch); a move beyond 6 blocks restarts it.
 * Its answer's delay over the floor (capped at 500 ms) is compared between "next move farther" and "next move closer",
 * separately for the direction of the move before (the target's motion carries on, so the strata keep the current
 * direction out of the comparison). Welch t per stratum, combined (Stouffer), over an exponentially weighted window
 * of about {@value #WINDOW} pairs. Fails at a combined t of {@value #Z_LIMIT} (+ {@code margin}) with a mean
 * difference of at least {@value #MIN_DIFF_MS} ms, from the {@value #WARMUP_PAIRS}th pair on; at most once per
 * {@value #FAIL_SPACING} pairs.
 *
 * <p>O(1) per packet, no allocation: a ring of the last {@value #RING} transactions and {@value #TARGETS} targets.
 */
public final class BacktrackWaitChecks implements PlayerContext.TransactionListener, PlayerContext.EntityMoveListener,
        AttackListener {

    static final int WINDOW = 600;
    static final double Z_LIMIT = 4.0D;
    static final double MIN_DIFF_MS = 20.0D;
    static final int MIN_PAIRS = 30;
    /** Pairs before the first verdict: the weighted window must be about full. */
    static final int WARMUP_PAIRS = 400;
    static final int FAIL_SPACING = 200;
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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.BACKTRACK_F);

    // Per transaction (sequence modulo RING): which sequence the slot holds, its delay over the floor once answered,
    // and the stratum once its next move is known.
    private final long[] slotSeq = new long[RING];
    private final double[] slotExcess = new double[RING];
    private final byte[] slotPrev = new byte[RING];
    private final byte[] slotNext = new byte[RING];

    private int target = -1;
    private long lastAttack = Long.MIN_VALUE;
    // Per kept target: its id (-1 free), last attack on it, and its move chain (squared distance, direction, the
    // sequence before its last move).
    private final int[] chainId = new int[TARGETS];
    private final long[] chainAttack = new long[TARGETS];
    private final long[] chainMoveSeq = new long[TARGETS];
    private final byte[] chainDir = new byte[TARGETS];
    private final double[] chainDistanceSq = new double[TARGETS];

    // Weighted sums per stratum [previous direction][next direction], direction 0 = farther, 1 = closer.
    private final double[][] n = new double[2][2];
    private final double[][] sum = new double[2][2];
    private final double[][] sumSq = new double[2][2];
    private long pairs;
    private long lastFailPair = Long.MIN_VALUE / 2;
    private double lastZ;
    private double maxZ;

    public BacktrackWaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        java.util.Arrays.fill(slotSeq, -1L);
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
            chainDistanceSq[c] = -1.0D;
        }
        chainAttack[c] = lastAttack;
    }

    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        int c = chain(entityId);
        if (c < 0 || !player.self().hasPosition()) {
            return;
        }
        TrackedPlayer t = player.entities().get(entityId);
        if (t == null) {
            return;
        }
        double dx = t.serverX() - player.self().x();
        double dz = t.serverZ() - player.self().z();
        double distanceSq = dx * dx + dz * dz;
        double before = chainDistanceSq[c];
        chainDistanceSq[c] = distanceSq;
        if (distanceSq > MAX_DISTANCE_SQ) {
            chainDir[c] = NONE; // out of range (or a teleport, a respawn): the next move starts the chain again
            return;
        }
        if (before < 0.0D || distanceSq == before) {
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
                add(player, prev, dir, slotExcess[i]);
                slotNext[i] = dir; // counted
            } else if (slotSeq[i] != seq) {
                slotSeq[i] = seq;
                slotExcess[i] = -1.0D;
                slotPrev[i] = prev;
                slotNext[i] = dir;
            }
        }
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        long floor = player.latency().floorNanos(nanos);
        if (floor < 0) {
            return;
        }
        double excess = Math.max(0L, Math.min(CAP_NANOS, rttNanos - floor)) / (double) MS;
        int i = (int) (sequence & (RING - 1));
        if (slotSeq[i] == sequence && slotExcess[i] < 0.0D && slotNext[i] != NONE) {
            slotExcess[i] = excess;
            add(player, slotPrev[i], slotNext[i], excess);
        } else if (slotSeq[i] != sequence) {
            slotSeq[i] = sequence;
            slotExcess[i] = excess;
            slotNext[i] = NONE;
        }
    }

    private void add(PlayerContext player, int prev, int next, double x) {
        for (int a = 0; a < 2; a++) {
            for (int b = 0; b < 2; b++) {
                n[a][b] *= LAMBDA;
                sum[a][b] *= LAMBDA;
                sumSq[a][b] *= LAMBDA;
            }
        }
        n[prev][next] += 1.0D;
        sum[prev][next] += x;
        sumSq[prev][next] += x * x;
        pairs++;
        CheckSettings s = config.get().get(CheckType.BACKTRACK_F);
        double tSum = 0.0D;
        double diffSum = 0.0D;
        int strata = 0;
        for (int a = 0; a < 2; a++) {
            double n0 = n[a][0];
            double n1 = n[a][1];
            if (n0 < MIN_PAIRS || n1 < MIN_PAIRS) {
                continue;
            }
            double m0 = sum[a][0] / n0;
            double m1 = sum[a][1] / n1;
            double v0 = Math.max(0.0D, sumSq[a][0] / n0 - m0 * m0);
            double v1 = Math.max(0.0D, sumSq[a][1] / n1 - m1 * m1);
            double se = Math.sqrt(v0 / n0 + v1 / n1 + 1.0D);
            tSum += (m0 - m1) / se;
            diffSum += m0 - m1;
            strata++;
        }
        if (strata == 0) {
            return;
        }
        double z = tSum / Math.sqrt(strata);
        double diff = diffSum / strata;
        lastZ = z;
        if (pairs >= WARMUP_PAIRS && z > maxZ) {
            maxZ = z;
        }
        if (pairs >= WARMUP_PAIRS && z >= Z_LIMIT + s.margin && diff >= MIN_DIFF_MS && pairs - lastFailPair >= FAIL_SPACING && s.enabled) {
            lastFailPair = pairs;
            check.fail(player, s, sink, z, String.format(
                    "answers waited for the target's next move: %.0f ms later when it moved away next than when it"
                            + " came closer (t %.1f, %d pairs)", diff, z, pairs));
        } else {
            check.pass(s);
        }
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
