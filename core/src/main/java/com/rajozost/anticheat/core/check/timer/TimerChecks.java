package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;

import java.util.function.Supplier;

/**
 * TimerA (client ticks faster than 20 per second) and TimerB (slower) for one player. Runs on the player's network
 * thread as a {@link PlayerContext.TickListener}, so it sees exactly one call per client tick: teleport answers are
 * not ticks and never reach it (client reference M1, M4). See {@code docs/checks/timer.md}.
 *
 * <h2>Client clock lower bound</h2>
 * The client answers a transaction no earlier than the server wrote it, and every flying packet that arrives after
 * that answer (same TCP stream) was produced after it. So {@code clock} = write time of the latest answered own
 * transaction is a lower bound on the client's time when the current tick ran, independent of how long the uplink
 * delayed or clumped the flying packets. Arrival time is an upper bound.
 *
 * <h2>TimerA</h2>
 * {@code tickTime} advances 50 ms (minus {@link #DRIFT_ALLOWANCE}) per tick and is never allowed below {@code clock}:
 * a client can not bank time by lagging, it can only be as far behind as its transactions show. The vanilla timer
 * (Minecraft.Timer) never runs more than one tick per 50 ms of its own clock, except that after a stall it catches up
 * at most 10 missed ticks in one frame; that frame starts by processing the queued transactions, so the floor is
 * raised at the first catch-up tick. The time the floor gave back (at most {@link #CATCH_UP_NANOS}) may be spent by
 * the ticks that follow when they would otherwise fail, and whatever is left is settled when
 * {@link #CATCH_UP_WINDOW_NANOS} passes without another grant; both only down to {@code clock}, never below it. A legitimate client therefore never has
 * {@code tickTime} beyond its arrival time; each tick that is more than {@code margin} ms ahead fails and is then
 * not counted (one failure per extra tick).
 *
 * <h2>TimerB</h2>
 * {@code slowBalance} gains the progress of {@code clock} between two ticks and loses 50 ms per tick, plus a small
 * leak ({@link #SLOW_LEAK_NANOS}) for clock drift and ticks the vanilla timer really drops. A client that keeps
 * processing transactions while sending fewer ticks accumulates it. Progress counts at most
 * {@link #SLOW_CREDIT_NANOS} per tick, so a gap without any tick (death screen, world loading, a frozen window) adds
 * at most two ticks' worth; low frame rates below ~7 fps are therefore judged leniently.
 *
 * <p>Long freezes: a frame more than 1 s after the previous one makes {@code Minecraft.Timer.updateTimer} skip its
 * clock sync bookkeeping, so the next sync measures a ratio across the freeze and pulls {@code timeSyncAdjustment}
 * down by up to 20%; it recovers by a fifth per second. The client then legitimately runs slow, losing in total
 * {@code 1 - ratio} seconds, under 1 s (client reference M6). Each tick gap over {@link #FREEZE_GAP_NANOS} therefore
 * grants {@link #FREEZE_ALLOWANCE_NANOS} that absorbs positive TimerB balance for
 * {@link #FREEZE_ALLOWANCE_TTL_NANOS}, spent only by ticks less than {@link #DIP_TICK_GAP_NANOS} apart.
 */
public final class TimerChecks implements PlayerContext.TickListener {

    static final long TICK_NANOS = 50_000_000L;
    /** Ten catch-up ticks plus the fraction the vanilla timer carries over. */
    static final long CATCH_UP_NANOS = 550_000_000L;
    /** How long time given back by the floor may be spent by catch-up ticks. */
    static final long CATCH_UP_WINDOW_NANOS = 1_000_000_000L;
    /** Share of each tick forgiven for client clock drift (TimerA). */
    static final double DRIFT_ALLOWANCE = 0.001D;
    /**
     * Share of the lowest recent transaction round trip subtracted from the TimerA margin. A legitimate tick arrives at
     * least one uplink delay after it ran, and the clock bound lags it by at least one downlink delay, so a
     * legitimate client stays a round trip behind; half of the lowest one is taken as certain.
     */
    static final double RTT_SHARE = 0.5D;
    /** How fast the lowest round trip is allowed to rise again per tick (2 ms per second). */
    static final long MIN_RTT_RISE_NANOS = 100_000L;
    /** Most clock progress credited to TimerB between two ticks. */
    static final long SLOW_CREDIT_NANOS = 150_000_000L;
    /** TimerB balance removed per tick: tolerates a client up to 2% slow. */
    static final long SLOW_LEAK_NANOS = 1_000_000L;
    /** Lowest slow balance; lets jitter average out without banking more than a few ticks. */
    static final long SLOW_FLOOR_NANOS = -250_000_000L;
    /** Tick gap (arrival time) treated as a possible client freeze over 1 s; lower than 1 s for uplink jitter. */
    static final long FREEZE_GAP_NANOS = 800_000_000L;
    /** Upper bound of the time a vanilla client loses to timeSyncAdjustment after one freeze. */
    static final long FREEZE_ALLOWANCE_NANOS = 1_000_000_000L;
    static final long MAX_FREEZE_ALLOWANCE_NANOS = 2_000_000_000L;
    /**
     * Only ticks closer together than this spend the allowance: the vanilla dip is at most 20% slow (ticks about
     * 62 ms apart), while a client ticking every half second or slower is a slow timer, not a dip.
     */
    static final long DIP_TICK_GAP_NANOS = 500_000_000L;
    /** The adjustment recovers 20% per second; after 30 s less than 0.2% of the dip is left. */
    static final long FREEZE_ALLOWANCE_TTL_NANOS = 30_000_000_000L;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_MS = 50.0D;

    private static final long TICK_COST_A = Math.round(TICK_NANOS * (1.0D - DRIFT_ALLOWANCE));

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private boolean started;
    private long tickTime;
    private long catchUpNanos;
    private long catchUpGrantedAt;
    private long minRttNanos = Long.MAX_VALUE;
    private long lastClock;
    private long slowBalance;
    private long lastTickNanos;
    private long freezeAllowance;
    private long freezeAllowanceUntil;

    private final double[] buffers = new double[2];
    private final int[] violations = new int[2];
    private final long[] failedTicks = new long[2];
    private long evaluatedTicks;
    private long maxAheadNanos = Long.MIN_VALUE;
    private long maxSlowNanos = Long.MIN_VALUE;

    public TimerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        LatencyTracker latency = player.latency();
        if (latency.ackedSequence() == 0) {
            // No answered transaction yet: no lower bound on the client's clock.
            return;
        }
        long clock = latency.lastAckNanos() - latency.lastRttNanos();
        long rtt = latency.lastRttNanos();
        minRttNanos = rtt < minRttNanos ? rtt : Math.min(rtt, minRttNanos + MIN_RTT_RISE_NANOS);
        long gap = nanos - lastTickNanos;
        lastTickNanos = nanos;
        if (!started) {
            started = true;
            tickTime = clock;
            lastClock = clock;
            // Joining is a stall like any other; the first frame may catch up, and the freeze may slow the timer.
            catchUpNanos = CATCH_UP_NANOS;
            catchUpGrantedAt = nanos;
            grantFreezeAllowance(nanos);
            return;
        }
        evaluatedTicks++;
        CheckConfig cfg = config.get();
        if (gap > FREEZE_GAP_NANOS) {
            grantFreezeAllowance(nanos);
        }
        fast(player, cfg, nanos, clock);
        slow(player, cfg, nanos, gap, clock);
    }

    private void grantFreezeAllowance(long nanos) {
        freezeAllowance = Math.min(MAX_FREEZE_ALLOWANCE_NANOS, freezeAllowance + FREEZE_ALLOWANCE_NANOS);
        freezeAllowanceUntil = nanos + FREEZE_ALLOWANCE_TTL_NANOS;
    }

    private void fast(PlayerContext player, CheckConfig cfg, long nanos, long clock) {
        long next = tickTime + TICK_COST_A;
        if (clock > next) {
            // The client is behind what its transactions prove: forget the lost time, but let the vanilla catch-up
            // ticks that may follow spend it.
            // The largest single shortfall, not their sum: jitter makes many small ones that are not missed ticks.
            catchUpNanos = Math.min(CATCH_UP_NANOS, catchUpNanos + (clock - next));
            catchUpGrantedAt = nanos;
            next = clock;
        } else if (catchUpNanos > 0 && nanos - catchUpGrantedAt > CATCH_UP_WINDOW_NANOS) {
            // The window is over. Catch-up ticks that did not need the allowance yet (high ping) may still have left
            // tickTime above the client's real clock; settle that now, never below what the transactions prove.
            next -= Math.min(catchUpNanos, Math.max(0L, next - clock));
            catchUpNanos = 0;
        }
        CheckSettings s = cfg.get(CheckType.TIMER_A);
        long marginNanos = Math.round(s.margin * 1e6) - Math.round(minRttNanos * RTT_SHARE);
        long ahead = next - nanos;
        if (ahead > marginNanos && catchUpNanos > 0 && next > clock) {
            // A catch-up tick: spend the forgiven time, but never below what the transactions prove.
            long use = Math.min(catchUpNanos, next - clock);
            next -= use;
            catchUpNanos -= use;
            ahead -= use;
        }
        tickTime = next;
        maxAheadNanos = Math.max(maxAheadNanos, ahead);
        if (!s.enabled) {
            return;
        }
        if (ahead > marginNanos) {
            // Do not count this tick, so every extra tick fails exactly once.
            tickTime -= TICK_COST_A;
            judge(player, s, CheckType.TIMER_A, 0, (ahead - marginNanos) / 1e6, String.format(
                    "tick %.0fms ahead of real time", ahead / 1e6));
        } else {
            decay(s, 0);
        }
    }

    private void slow(PlayerContext player, CheckConfig cfg, long nanos, long gap, long clock) {
        long progress = Math.min(SLOW_CREDIT_NANOS, Math.max(0L, clock - lastClock));
        lastClock = clock;
        slowBalance = Math.max(SLOW_FLOOR_NANOS, slowBalance + progress - TICK_NANOS - SLOW_LEAK_NANOS);
        CheckSettings s = cfg.get(CheckType.TIMER_B);
        long marginNanos = Math.round(s.margin * 1e6);
        if (freezeAllowance > 0 && nanos - freezeAllowanceUntil > 0) {
            freezeAllowance = 0;
        }
        if (slowBalance > 0 && freezeAllowance > 0 && gap < DIP_TICK_GAP_NANOS) {
            // Time a vanilla timer may lose after a long freeze; see the class comment. Absorbed down to zero, not
            // just to the margin, so a later freeze does not start from a balance already at the margin.
            long use = Math.min(freezeAllowance, slowBalance);
            slowBalance -= use;
            freezeAllowance -= use;
        }
        maxSlowNanos = Math.max(maxSlowNanos, slowBalance);
        if (!s.enabled) {
            return;
        }
        if (slowBalance > marginNanos) {
            long behind = slowBalance;
            // Count the missing tick as sent, so every missing tick fails exactly once.
            slowBalance -= TICK_NANOS;
            judge(player, s, CheckType.TIMER_B, 1, (behind - marginNanos) / 1e6, String.format(
                    "ticks %.0fms behind the client's clock", behind / 1e6));
        } else {
            decay(s, 1);
        }
    }

    private void decay(CheckSettings s, int i) {
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void judge(PlayerContext player, CheckSettings s, CheckType type, int i, double magnitudeMs,
                       String detail) {
        failedTicks[i]++;
        double weight = 1.0D + Math.min(1.0D, magnitudeMs / FULL_WEIGHT_AT_MS);
        buffers[i] = Math.min(2.0D * s.threshold, buffers[i] + weight);
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        // Every failed tick is reported; only confirmed ones count as violations for punishment.
        sink.onViolation(new Violation(type, player.uuid(), player.name(), (int) failedTicks[i], confirmed,
                buffers[i], magnitudeMs, detail, player.latency().medianRttNanos()));
    }

    private static int index(CheckType type) {
        if (type == CheckType.TIMER_A) {
            return 0;
        }
        if (type == CheckType.TIMER_B) {
            return 1;
        }
        throw new IllegalArgumentException(type.id() + " is not a timer check");
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    /** Failed ticks that left the buffer at or above the threshold (confirmed violations). */
    public int violations(CheckType type) {
        return violations[index(type)];
    }

    /** Ticks that failed the check, whether or not they raised a violation. */
    public long failedTicks(CheckType type) {
        return failedTicks[index(type)];
    }

    public long evaluatedTicks() {
        return evaluatedTicks;
    }

    /** Largest TimerA lead over real time seen, after catch-up allowance (nanos; negative = always behind). */
    public long maxAheadNanos() {
        return maxAheadNanos;
    }

    /** Largest TimerB balance seen (nanos). */
    public long maxSlowNanos() {
        return maxSlowNanos;
    }
}
