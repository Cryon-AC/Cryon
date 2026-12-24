package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.Supplier;

/**
 * PingSpoofH: a knockback shown in a tick that arrived before the answer to the transaction written ahead of it. See
 * {@code docs/checks/pingspoof.md}. The 1.8.9 client handles both on its game thread, in that order, at the start of a
 * frame (1.7.10: of a tick): it answers the transaction there and moves by the velocity in its next tick.
 */
public final class KnockbackOrderChecks extends CheckFamily implements PlayerContext.MotionListener,
        PlayerContext.TickListener, PlayerContext.TransactionListener {

    /** Velocities judged: at least this up (blocks per tick); smaller ones can be lost in the client's own motion. */
    static final double MIN_UP = 0.1D;
    /** A y difference equal to a velocity: the client adds it to a double, rounding is ~1e-14 at build height. */
    static final double EXACT = 1e-9D;
    private static final double GRAVITY = 0.08D;
    /** {@code EntityLivingBase.moveEntityWithHeading}: {@code motionY *= 0.98F}. */
    private static final double DRAG = 0.9800000190734863D;
    private static final double WEIGHT = 1.5D;
    private static final int CAPACITY = 8;

    private static final int NONE = 0;
    /** Its tick arrived before the answer; the tick after it is not read yet. */
    private static final int CANDIDATE = 1;
    /** Its tick and the next both moved as the knockback, the first before the answer. */
    private static final int EARLY = 2;

    private final SubCheck check = sub(CheckType.PINGSPOOF_H);

    // Velocities in flight, oldest first (a ring of CAPACITY).
    private final long[] seq = new long[CAPACITY];
    private final double[] up = new double[CAPACITY];
    private final boolean[] answered = new boolean[CAPACITY];
    private final long[] answerNanos = new long[CAPACITY];
    private final int[] early = new int[CAPACITY];
    private final long[] earlyNanos = new long[CAPACITY];
    private final boolean[] applied = new boolean[CAPACITY];
    /** An early one that moved the client again after its answer, or whose ticks there could not be read exactly. */
    private final boolean[] cleared = new boolean[CAPACITY];
    private int head;
    private int size;

    /** Whether the last tick sent its position, that y, and the teleport answers counted then. */
    private boolean prevExact;
    private double lastSentY;
    private long teleportsAtLastSent = Long.MIN_VALUE;

    private long legal;
    private long ahead;

    public KnockbackOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PINGSPOOF_H);
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        if (y < MIN_UP) {
            return;
        }
        if (size == CAPACITY) {
            // More velocities in flight than kept: the oldest goes unjudged.
            head = (head + 1) % CAPACITY;
            size--;
        }
        int i = (head + size) % CAPACITY;
        seq[i] = player.latency().sentSequence();
        up[i] = y;
        answered[i] = seq[i] <= player.latency().ackedSequence();
        answerNanos[i] = Long.MIN_VALUE;
        early[i] = NONE;
        applied[i] = false;
        cleared[i] = false;
        size++;
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (!answered[i] && sequence >= seq[i]) {
                answered[i] = true;
                answerNanos[i] = nanos;
            }
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long answers = player.teleportAnswers();
        boolean sent = self.positionExact();
        boolean teleported = answers != teleportsAtLastSent || player.pendingTeleports() != 0;
        boolean exact = sent && prevExact && !teleported;
        double dy = self.y() - lastSentY;
        prevExact = sent;
        if (sent) {
            lastSentY = self.y();
            teleportsAtLastSent = answers;
        }
        if (size == 0) {
            return;
        }
        boolean claimed = secondTick(exact, dy);
        if (exact && !claimed) {
            match(dy, nanos);
        } else if (sent && !exact) {
            unread(dy, teleported);
        }
        // Once the transaction written after a velocity is answered, the client has handled it.
        long acked = player.latency().ackedSequence();
        while (size > 0 && acked > seq[head]) {
            resolve(player, head);
            head = (head + 1) % CAPACITY;
            size--;
        }
    }

    /** The tick after a candidate's: the knockback's second tick (true), or the candidate was not the knockback. */
    private boolean secondTick(boolean exact, double dy) {
        boolean claimed = false;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (early[i] == CANDIDATE) {
                boolean second = exact && Math.abs(dy - (up[i] - GRAVITY) * DRAG) <= EXACT;
                early[i] = second ? EARLY : NONE;
                claimed |= second;
            }
        }
        return claimed;
    }

    /**
     * A tick that moved and cannot be read exactly may be where a vanilla client applied an answered early one: the
     * position before it was omitted (within 0.03 of the last sent one) or a teleport came between.
     */
    private void unread(double dy, boolean teleported) {
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (answered[i] && early[i] == EARLY && (teleported
                    || Math.abs(dy - up[i]) <= SelfState.OMITTED_POSITION_RADIUS + EXACT)) {
                cleared[i] = true;
            }
        }
    }

    /** An exact move of {@code dy}: an answered velocity's tick as vanilla, else possibly one that is not answered yet. */
    private void match(double dy, long nanos) {
        boolean matched = false;
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (answered[i] && Math.abs(dy - up[i]) <= EXACT) {
                if (early[i] != NONE) {
                    cleared[i] = true;
                } else if (!matched) {
                    applied[i] = true;
                }
                matched = true;
            }
        }
        if (matched) {
            return;
        }
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (!answered[i] && early[i] == NONE && Math.abs(dy - up[i]) <= EXACT) {
                early[i] = CANDIDATE;
                earlyNanos[i] = nanos;
                return;
            }
        }
    }

    private void resolve(PlayerContext player, int i) {
        if (early[i] == EARLY && !cleared[i]) {
            ahead++;
            double ms = answerNanos[i] == Long.MIN_VALUE ? 0.0D : (answerNanos[i] - earlyNanos[i]) / 1e6D;
            check.failWeighted(player, WEIGHT, ms, String.format("knockback (%.3f up) moved a tick that"
                    + " arrived %.0fms before the answer to the transaction written ahead of it", up[i], ms));
        } else if (applied[i]) {
            legal++;
            check.pass();
        }
    }

    /** Knockbacks whose tick was read: in order, or ahead of the answer. */
    public long judged() {
        return legal + ahead;
    }

    /** Knockbacks moved in a tick after their answer, as vanilla. */
    public long inOrder() {
        return legal;
    }

    /** Knockbacks moved in a tick that arrived before their answer. */
    public long ahead() {
        return ahead;
    }
}
