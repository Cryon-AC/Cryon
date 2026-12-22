package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.function.Supplier;

/**
 * PingSpoofH: a knockback shown in a tick that arrived before the answer to the transaction written ahead of it. See
 * {@code docs/checks/pingspoof.md}.
 *
 * <p>The server writes an own transaction right before the player's {@code S12} (OutboundBridge). The 1.8.9 client
 * handles both on its game thread, in that order, at the start of a frame (1.7.10: of a tick): it answers the
 * transaction there and moves by the velocity in its next tick. Its packets reach the server in the order it wrote
 * them. So the answer always arrives before the first tick that moved by the knockback, whatever the ping, loss, frame
 * rate or proxy. A client that holds its answers back while its ticks go out (PingSpoof, a transaction delay) sends
 * the knockback tick ahead of them.
 *
 * <p>The knockback tick is recognised exactly: its y moved by the velocity's y (the client sends its box's minY, so the
 * difference is exact to rounding) and the next tick's by {@code (y - 0.08) * 0.98}, the vanilla air drag. Only
 * velocities of {@value #MIN_UP}+ up are judged. A tick an earlier velocity that was already answered explains is that
 * velocity's. A knockback matched before its answer fails once the client certainly handled it (the transaction
 * written after it answered), unless a tick after the answer moved by it again, where a vanilla client would have.
 * O(8) per tick and answer, no allocation.
 */
public final class KnockbackOrderChecks implements PlayerContext.MotionListener, PlayerContext.TickListener,
        PlayerContext.TransactionListener {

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

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.PINGSPOOF_H);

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

    private long judged;
    private long legal;
    private long ahead;

    public KnockbackOrderChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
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
        if (player.skipsTicks() && player.tickStatusOnly()) {
            // ViaVersion's idle packet for a 1.9+ client: written on the translator's clock, not a tick of the client.
            return;
        }
        SelfState self = player.self();
        long answers = player.teleportAnswers();
        boolean sent = self.positionExact();
        boolean exact = sent && prevExact && answers == teleportsAtLastSent && player.pendingTeleports() == 0;
        double dy = exact ? self.y() - lastSentY : Double.NaN;
        prevExact = sent;
        if (size == 0) {
            if (sent) {
                lastSentY = self.y();
                teleportsAtLastSent = answers;
            }
            return;
        }
        boolean claimed = false;
        // The tick after a candidate's: the knockback's second tick, or the candidate was not the knockback.
        for (int k = 0; k < size; k++) {
            int i = (head + k) % CAPACITY;
            if (early[i] == CANDIDATE) {
                if (exact && Math.abs(dy - (up[i] - GRAVITY) * DRAG) <= EXACT) {
                    early[i] = EARLY;
                    claimed = true;
                } else {
                    early[i] = NONE;
                }
            }
        }
        if (exact) {
            if (!claimed) {
                match(dy, nanos);
            }
        } else if (sent) {
            // A tick that moved and cannot be read exactly may be where a vanilla client applied an answered early
            // one: the position before it was omitted (within 0.03 of the last sent one) or a teleport came between.
            boolean teleported = answers != teleportsAtLastSent || player.pendingTeleports() != 0;
            double approx = self.y() - lastSentY;
            for (int k = 0; k < size; k++) {
                int i = (head + k) % CAPACITY;
                if (answered[i] && early[i] == EARLY && (teleported
                        || Math.abs(approx - up[i]) <= SelfState.OMITTED_POSITION_RADIUS + EXACT)) {
                    cleared[i] = true;
                }
            }
        }
        if (sent) {
            lastSentY = self.y();
            teleportsAtLastSent = answers;
        }
        // Once the transaction written after a velocity is answered, the client has handled it.
        long acked = player.latency().ackedSequence();
        while (size > 0 && acked > seq[head]) {
            resolve(player, head);
            head = (head + 1) % CAPACITY;
            size--;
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
                } else if (!matched && !applied[i]) {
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
        CheckSettings s = config.get().get(CheckType.PINGSPOOF_H);
        if (early[i] == EARLY && !cleared[i]) {
            judged++;
            ahead++;
            if (!s.enabled) {
                return;
            }
            double ms = answerNanos[i] == Long.MIN_VALUE ? 0.0D : (answerNanos[i] - earlyNanos[i]) / 1e6D;
            check.failWeighted(player, s, sink, WEIGHT, ms, String.format("knockback (%.3f up) moved a tick that"
                    + " arrived %.0fms before the answer to the transaction written ahead of it", up[i], ms));
        } else if (applied[i]) {
            judged++;
            legal++;
            check.pass(s);
        }
    }

    /** Knockbacks whose tick was read: in order, or ahead of the answer. */
    public long judged() {
        return judged;
    }

    /** Knockbacks moved in a tick after their answer, as vanilla. */
    public long inOrder() {
        return legal;
    }

    /** Knockbacks moved in a tick that arrived before their answer. */
    public long ahead() {
        return ahead;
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
        return type == CheckType.PINGSPOOF_H;
    }
}
