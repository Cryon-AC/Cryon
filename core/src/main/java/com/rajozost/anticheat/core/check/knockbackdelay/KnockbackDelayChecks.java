package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;

import java.util.function.Supplier;

/**
 * KnockbackDelayA: the client starts holding the server's packets exactly when it receives its own knockback. See
 * {@code docs/checks/knockback-delay.md}.
 *
 * <h2>Model</h2>
 * The platform writes a transaction right after every {@code S12} for the player itself, so the velocity sits between
 * transaction v (written before it) and v+1. A client handles both in the same frame or in neighbouring ones: the
 * second answer comes at most a frame and some network jitter later than the first, relative to when each was sent.
 * Knockback Delay (Slinky: Max delay 50-1000 ms, only in the air near a target) holds every inbound packet from the
 * {@code S12} on, so the client keeps the old motion; holding only the {@code S12} would let v+1 through and fail
 * VelocityA/B. So v is answered on time and v+1 only when the hold ends: the <em>onset</em>
 * {@code rtt(v+1) - rtt(v)} is the delay.
 *
 * <p>A knockback is <b>delayed</b> when its onset is above {@value #ONSET_MS} ms plus {@code margin} while the
 * client's flying packets kept coming (no gap above {@value #SMOOTH_GAP_MS} ms, and the onset longer than the
 * longest gap by {@value #ONSET_MS} ms beyond one tick: a frame hitch delays answers and ticks alike). The same onset
 * is measured on every other pair of neighbouring answers, which gives the connection's own rate of such holds
 * (decayed over about {@value #BASELINE_PAIRS} pairs). A delayed knockback <b>fails</b> when at least
 * {@value #MIN_DELAYED} of the last {@value #RECENT} knockbacks were delayed and that share is at least
 * {@value #RATIO} times the connection's rate. A bad connection holds packets at any time; the cheat holds them when
 * it is hit. A knockback that was not delayed removes {@code decay}.
 *
 * <h2>KnockbackDelayB: short delays</h2>
 * A hold of 25 ms (Slinky's lowest Max delay) hides in the jitter of one knockback, not in ten: a vanilla client's
 * onset is about 0 (median), a held one's the delay every time. A knockback is <b>slowed</b> when its onset is above
 * {@value #SMALL_ONSET_MS} ms plus {@code margin} with smooth ticks (the onset longer than the longest gap by that much
 * beyond one tick). It fails when at least {@value #MIN_SLOWED} of the last {@value #RECENT} knockbacks were slowed
 * and that share is at least {@value #SMALL_RATIO} times the connection's own rate of such onsets.
 */
public final class KnockbackDelayChecks implements PlayerContext.MotionListener, PlayerContext.TransactionListener,
        PlayerContext.TickListener {

    public static final long ONSET_MS = 21L;
    static final long SMOOTH_GAP_MS = 110L;
    static final long TICK_NANOS = 50_000_000L;
    /** Velocities smaller than this (blocks per tick) on both axes are not judged. */
    static final double MIN_VELOCITY = 0.1D;
    static final int RECENT = 10;
    static final int MIN_DELAYED = 3;
    static final double RATIO = 2.0D;
    static final long SMALL_ONSET_MS = 8L;
    static final int MIN_SLOWED = 4;
    static final double SMALL_RATIO = 2.0D;
    /** Time constant of the connection's baseline, in answer pairs (about 25 per second). */
    static final int BASELINE_PAIRS = 3000;
    /** Prior added to the baseline: as if one hold had been seen in {@value #PRIOR_PAIRS} pairs. */
    static final double PRIOR_HOLDS = 1.0D;
    static final double PRIOR_PAIRS = 200.0D;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;
    private static final long MS = 1_000_000L;
    private static final int WATCH_CAPACITY = 16;
    private static final int FLYING_CAPACITY = 128;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Transactions written right before a velocity (v), oldest first.
    private final long[] watched = new long[WATCH_CAPACITY];
    private int watchedCount;

    private long lastAckSeq;
    private long lastAckRtt;

    private final long[] flyings = new long[FLYING_CAPACITY];
    private int flyingCount;
    private long lastFlying = -1;

    // The connection's baseline, decayed per pair.
    private double pairs;
    private double holds;
    private double slows;

    private final boolean[] recent = new boolean[RECENT];
    private final boolean[] recentSlow = new boolean[RECENT];
    private int recentNext;
    private int recentCount;

    private double buffer;
    private int violations;
    private long failures;
    private long judged;
    private long delayed;
    private long maxOnsetNanos;
    private double bufferB;
    private int violationsB;
    private long failuresB;
    private long slowed;

    public KnockbackDelayChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        long v = player.latency().sentSequence();
        if (v <= 0 || (Math.abs(y) < MIN_VELOCITY && x * x + z * z < MIN_VELOCITY * MIN_VELOCITY)) {
            return;
        }
        if (watchedCount > 0 && watched[watchedCount - 1] == v) {
            return;
        }
        if (watchedCount == WATCH_CAPACITY) {
            System.arraycopy(watched, 1, watched, 0, watchedCount - 1);
            watchedCount--;
        }
        watched[watchedCount++] = v;
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        lastFlying = nanos;
        flyings[flyingCount % FLYING_CAPACITY] = nanos;
        flyingCount++;
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        boolean pair = lastAckSeq > 0 && sequence == lastAckSeq + 1;
        boolean knockback = false;
        int drop = 0;
        while (drop < watchedCount && watched[drop] < sequence) {
            knockback |= watched[drop] == sequence - 1;
            drop++;
        }
        if (drop > 0) {
            System.arraycopy(watched, drop, watched, 0, watchedCount - drop);
            watchedCount -= drop;
        }
        if (pair) {
            long onset = rttNanos - lastAckRtt;
            CheckSettings s = config.get().get(CheckType.KNOCKBACK_DELAY_A);
            CheckSettings b = config.get().get(CheckType.KNOCKBACK_DELAY_B);
            long limit = ONSET_MS * MS + Math.round(s.margin * MS);
            long smallLimit = SMALL_ONSET_MS * MS + Math.round(b.margin * MS);
            boolean held = onset > limit && smooth(nanos - rttNanos, onset, ONSET_MS * MS);
            boolean slow = onset > smallLimit && smooth(nanos - rttNanos, onset, SMALL_ONSET_MS * MS);
            if (knockback) {
                judge(player, s, held, onset);
                judgeSmall(player, b, slow, onset);
            } else {
                double keep = 1.0D - 1.0D / BASELINE_PAIRS;
                pairs = pairs * keep + 1.0D;
                holds = holds * keep + (held ? 1.0D : 0.0D);
                slows = slows * keep + (slow ? 1.0D : 0.0D);
            }
        }
        lastAckSeq = sequence;
        lastAckRtt = rttNanos;
    }

    private void judge(PlayerContext player, CheckSettings s, boolean held, long onset) {
        judged++;
        recent[recentNext] = held;
        recentNext = (recentNext + 1) % RECENT;
        recentCount = Math.min(RECENT, recentCount + 1);
        if (!s.enabled) {
            return;
        }
        if (!held) {
            buffer = Math.max(0.0D, buffer - s.decay);
            return;
        }
        delayed++;
        maxOnsetNanos = Math.max(maxOnsetNanos, onset);
        int recentHeld = 0;
        for (int k = 0; k < recentCount; k++) {
            recentHeld += recent[k] ? 1 : 0;
        }
        double baseline = (holds + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double share = recentHeld / (double) RECENT;
        if (recentHeld < MIN_DELAYED || share < RATIO * baseline) {
            return;
        }
        failures++;
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        buffer = Math.min(2.0D * s.threshold, buffer + weight);
        boolean confirmed = buffer >= s.threshold;
        if (confirmed) {
            violations++;
        }
        sink.onViolation(new Violation(CheckType.KNOCKBACK_DELAY_A, player.uuid(), player.name(), (int) failures,
                confirmed, buffer, onset / 1e6, String.format(
                        "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks "
                                + "held, the connection otherwise %.1f%%",
                        onset / 1e6, recentHeld, RECENT, 100.0D * baseline),
                player.latency().medianRttNanos()));
    }

    private void judgeSmall(PlayerContext player, CheckSettings s, boolean slow, long onset) {
        // judge() already advanced recentNext and recentCount for this knockback.
        recentSlow[(recentNext + RECENT - 1) % RECENT] = slow;
        if (!s.enabled) {
            return;
        }
        if (!slow) {
            bufferB = Math.max(0.0D, bufferB - s.decay);
            return;
        }
        slowed++;
        int recentSlowed = 0;
        for (int k = 0; k < recentCount; k++) {
            recentSlowed += recentSlow[k] ? 1 : 0;
        }
        double baseline = (slows + PRIOR_HOLDS) / (pairs + PRIOR_PAIRS);
        double share = recentSlowed / (double) RECENT;
        if (recentSlowed < MIN_SLOWED || share < SMALL_RATIO * baseline) {
            return;
        }
        failuresB++;
        double weight = 1.0D + Math.min(1.0D, onset / 1e6 / FULL_WEIGHT_AT_MS);
        bufferB = Math.min(2.0D * s.threshold, bufferB + weight);
        boolean confirmed = bufferB >= s.threshold;
        if (confirmed) {
            violationsB++;
        }
        sink.onViolation(new Violation(CheckType.KNOCKBACK_DELAY_B, player.uuid(), player.name(), (int) failuresB,
                confirmed, bufferB, onset / 1e6, String.format(
                        "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks "
                                + "held %dms+, the connection otherwise %.1f%%",
                        onset / 1e6, recentSlowed, RECENT, SMALL_ONSET_MS, 100.0D * baseline),
                player.latency().medianRttNanos()));
    }

    /**
     * True if the client kept ticking while the second answer was held: no gap between flying packets since it was
     * sent above {@value #SMOOTH_GAP_MS} ms, and the hold longer than the longest gap by {@code by} beyond a tick.
     */
    private boolean smooth(long sent, long onset, long by) {
        int n = Math.min(flyingCount, FLYING_CAPACITY);
        long max = 0;
        long next = lastFlying;
        for (int k = 1; k < n; k++) {
            long t = flyings[(flyingCount - 1 - k) % FLYING_CAPACITY];
            max = Math.max(max, next - t);
            if (t - sent < 0) {
                return max <= SMOOTH_GAP_MS * MS && onset > max - TICK_NANOS + by;
            }
            next = t;
        }
        return false;
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_A || type == CheckType.KNOCKBACK_DELAY_B;
    }

    public double buffer() {
        return buffer;
    }

    public int violations() {
        return violations;
    }

    public long failures() {
        return failures;
    }

    /** Knockbacks whose onset could be measured (both answers arrived in order). */
    public long judged() {
        return judged;
    }

    public double buffer(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_B ? bufferB : buffer;
    }

    public int violations(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_B ? violationsB : violations;
    }

    public long failures(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_B ? failuresB : failures;
    }

    /** Knockbacks after which the packets were held {@value #SMALL_ONSET_MS} ms or more (KnockbackDelayB). */
    public long slowed() {
        return slowed;
    }

    /** Knockbacks after which the packets were held. */
    public long delayed() {
        return delayed;
    }

    /** Longest hold that began at a knockback, in milliseconds. */
    public double maxOnsetMs() {
        return maxOnsetNanos / 1e6;
    }

    /** The connection's own share of answer pairs with such a hold, without knockback. */
    public double baselineShare() {
        return pairs <= 0.0D ? 0.0D : holds / pairs;
    }
}
