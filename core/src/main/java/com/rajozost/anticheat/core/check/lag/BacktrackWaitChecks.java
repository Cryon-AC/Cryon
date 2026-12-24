package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackListener;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Stamps;

import java.util.function.Supplier;

/**
 * BacktrackF: the answer to an own transaction waits for the target's <em>next</em> move, which the server wrote after
 * it: later when that move went away than when it came closer. {@link WaitSides} compares the two. TCP delivers in
 * order, so no line does that. See {@code docs/checks/backtrack-fakelag.md}.
 */
public final class BacktrackWaitChecks extends CheckFamily
        implements PlayerContext.TransactionListener, PlayerContext.EntityMoveListener,
        PlayerContext.TickListener, AttackListener {

    /** Attacked players whose move chain is kept. */
    static final int TARGETS = 4;
    /** Answers this close together are one burst. */
    static final long BURST_MS = 5L;
    private static final int RING = 128;
    /** 6 blocks, squared: moves farther away are not paired. */
    private static final double MAX_DISTANCE_SQ = 36.0D;
    private static final long MS = 1_000_000L;
    private static final long COMBAT_NANOS = 1000L * MS;
    private static final long CAP_NANOS = 500L * MS;
    private static final int NONE = -1;
    /** The target's next move, against the one before. */
    private static final int FARTHER = 0;
    private static final int CLOSER = 1;

    /** An own transaction: its answer and the target's next move after it, whichever comes first. */
    private static final class Pair {
        long sequence = -1L;
        /** The answer's delay over the floor in ms, or negative before it. */
        double excess;
        /** How long after the answer was due the client still ran a tick without it (ms). */
        double skipped;
        /** The {@link #burst} the answer arrived in. */
        long burst = -1L;
        int before;
        int next;
        /** The move, by the last sequence before it. */
        long move;

        void reset(long sequence) {
            this.sequence = sequence;
            excess = -1.0D;
            next = NONE;
        }

        void moved(int before, int next, long move) {
            this.before = before;
            this.next = next;
            this.move = move;
        }
    }

    /** The moves of an attacked player. */
    private static final class Chain {
        int id = NONE;
        long attack;
        /** The sequence before the last move, and that move's direction. */
        long move;
        int direction;
        /** NaN before the first move. */
        double x;
        double z;

        void start(int id) {
            this.id = id;
            move = -1L;
            direction = NONE;
            x = Double.NaN;
        }
    }

    private final SubCheck check = sub(CheckType.BACKTRACK_F);
    private final SplitHold split = new SplitHold(check);
    private final WaitSides sides = new WaitSides(check);
    /** By sequence modulo {@link #RING}. */
    private final Pair[] ring = new Pair[RING];
    private final Chain[] chains = new Chain[TARGETS];
    private int target = -1;
    private long lastAttack = Stamps.NEVER;
    private long lastTick = Long.MIN_VALUE / 2;
    private long burst;
    private long lastAnswerNanos = Long.MIN_VALUE / 2;

    public BacktrackWaitChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.BACKTRACK_F);
        for (int i = 0; i < RING; i++) {
            ring[i] = new Pair();
        }
        for (int i = 0; i < TARGETS; i++) {
            chains[i] = new Chain();
        }
    }

    private Chain chain(int entityId) {
        for (Chain c : chains) {
            if (c.id == entityId) {
                return c;
            }
        }
        return null;
    }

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
        Chain c = chain(target);
        if (c == null) {
            // A new target takes the chain attacked longest ago, from scratch.
            c = chains[0];
            for (Chain other : chains) {
                if (other.id == NONE || c.id != NONE && other.attack < c.attack) {
                    c = other;
                }
            }
            c.start(target);
        }
        c.attack = lastAttack;
    }

    @Override
    public void onEntityMove(PlayerContext player, int entityId, long seqBefore, long nanos) {
        split.onEntityMove(seqBefore);
        Chain c = chain(entityId);
        TrackedPlayer t = c == null || !player.self().hasPosition() ? null : player.entities().get(entityId);
        if (t == null) {
            return;
        }
        int next = direction(player, c, t.serverX(), t.serverZ());
        if (next == NONE) {
            return;
        }
        int before = c.direction;
        c.direction = next;
        long from = c.move;
        if (seqBefore == from) {
            return; // only the first move after a transaction counts
        }
        c.move = seqBefore;
        if (entityId != target || before == NONE || from < 0 || nanos - lastAttack > COMBAT_NANOS) {
            return;
        }
        for (long seq = Math.max(from + 1, seqBefore - RING + 1); seq <= seqBefore; seq++) {
            Pair p = ring[(int) (seq & RING - 1)];
            if (p.sequence != seq) {
                p.reset(seq);
                p.moved(before, next, seqBefore);
            } else if (p.next == NONE && p.excess >= 0.0D) {
                p.moved(before, next, seqBefore);
                add(player, p);
            }
        }
    }

    /**
     * The chain moves to there: closer to the player or farther, or {@link #NONE} if that says nothing. Both distances
     * are from where the player is now, so that the player's own movement cannot label a move.
     */
    private static int direction(PlayerContext player, Chain c, double x, double z) {
        double beforeX = c.x;
        double beforeZ = c.z;
        c.x = x;
        c.z = z;
        if (beforeX != beforeX || x == beforeX && z == beforeZ) {
            return NONE;
        }
        double px = player.self().x();
        double pz = player.self().z();
        double distanceSq = (x - px) * (x - px) + (z - pz) * (z - pz);
        double before = (beforeX - px) * (beforeX - px) + (beforeZ - pz) * (beforeZ - pz);
        return distanceSq == before || distanceSq > MAX_DISTANCE_SQ ? NONE : distanceSq < before ? CLOSER : FARTHER;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        split.onTransactionAck(player, sequence, rttNanos, nanos);
        long floor = player.latency().floorNanos(nanos);
        if (floor < 0) {
            return;
        }
        if (nanos - lastAnswerNanos > BURST_MS * MS) {
            burst++;
        }
        lastAnswerNanos = nanos;
        Pair p = ring[(int) (sequence & RING - 1)];
        if (p.sequence != sequence) {
            p.reset(sequence);
        } else if (p.excess >= 0.0D || p.next == NONE) {
            return;
        }
        p.excess = cappedMs(rttNanos - floor);
        p.skipped = cappedMs(lastTick - (nanos - rttNanos + floor));
        p.burst = burst;
        if (p.next != NONE) {
            add(player, p);
        }
    }

    private static double cappedMs(long nanos) {
        return Math.max(0L, Math.min(CAP_NANOS, nanos)) / (double) MS;
    }

    /** The pair's answer and its next move are both known. */
    private void add(PlayerContext player, Pair p) {
        sides.add(player, p.before, p.next, p.excess, p.skipped, p.burst, p.move);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        lastTick = nanos;
        split.onClientTick(nanos);
    }

    public long pairs() {
        return sides.pairs();
    }

    /** Answers {@link SplitHold} judged. */
    public long splitJudged() {
        return split.judged();
    }

    /** Its highest evidence (for the trace statistics). */
    public int splitEvidence() {
        return split.maxEvidence();
    }
}
