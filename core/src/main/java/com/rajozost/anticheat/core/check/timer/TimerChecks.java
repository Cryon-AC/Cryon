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
 * TimerA (client ticks faster than 20 per second), TimerB (slower) and TimerC (slightly faster over a long time) for
 * one player. Runs on the player's network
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
 * the catch-up ticks of that same frame when they would otherwise fail: the grant ends at the next answered
 * transaction (a later frame) or after {@link #CATCH_UP_TICKS} ticks, and what is left of it then lowers the frame's
 * last tick to the clock that frame proved, never below it (at the latest {@link #CATCH_UP_WINDOW_NANOS} after the
 * grant, down to the current {@code clock}). A legitimate client therefore never has
 * {@code tickTime} beyond its arrival time; each tick that is more than {@code margin} ms ahead fails and is then
 * not counted (one failure per extra tick).
 *
 * <h2>TimerB</h2>
 * {@code slowBalance} gains the progress of {@code clock} between two ticks and loses 50 ms per tick, plus a small
 * leak ({@link #SLOW_LEAK_NANOS}) for clock drift and ticks the vanilla timer really drops. A client that keeps
 * processing transactions while sending fewer ticks accumulates it. Progress counts at most
 * {@link #SLOW_CREDIT_NANOS} per tick, so a gap without any tick (death screen, world loading, a frozen window) adds
 * at most two ticks' worth; low frame rates below ~7 fps are therefore judged leniently. The balance starts at its
 * floor, and the check judges its lowest value over the last {@link #SLOW_WINDOW_NANOS}: a jump of the clock that the
 * ticks run meanwhile cancel in the same moment is not a slow client. Outside the freeze allowance's lifetime the
 * margin is cut to {@link #CALM_MARGIN_SHARE} of the setting.
 *
 * <p>Long freezes: a frame more than 1 s after the previous one makes {@code Minecraft.Timer.updateTimer} skip its
 * clock sync bookkeeping, so the next sync measures a ratio across the freeze and pulls {@code timeSyncAdjustment}
 * down by up to 20%; it recovers by a fifth per second. The client then legitimately runs slow, losing in total
 * {@code 1 - ratio} seconds, under 1 s (client reference M6). Each tick gap over {@link #FREEZE_GAP_NANOS} therefore
 * grants {@link #FREEZE_ALLOWANCE_NANOS} that absorbs positive TimerB balance for
 * {@link #FREEZE_ALLOWANCE_TTL_NANOS}, spent only by ticks less than {@link #DIP_TICK_GAP_NANOS} apart, and per tick
 * at most {@link #DIP_RATE_FACTOR} times what a client slowed by the modelled dip loses (the dip starts at 20% per
 * freeze and fades by a fifth per second), so a slow timer right after a freeze is not hidden by the whole second.
 *
 * <h2>TimerC</h2>
 * TimerA must wait until the extra ticks are ahead of the arrival time, about half a round trip plus its margin. The
 * lowest arrival offset against a 20 per second schedule shows the drift much sooner, because the uplink delay floor
 * is steady; see {@link #skew}. Measures what TimerA has not caught yet: ticks TimerA failed are not counted.
 */
public final class TimerChecks implements PlayerContext.TickListener {

    static final long TICK_NANOS = 50_000_000L;
    /** Ten catch-up ticks plus the fraction the vanilla timer carries over. */
    static final long CATCH_UP_NANOS = 550_000_000L;
    /**
     * How long one grant of time given back by the floor may be spent by catch-up ticks, counted from that grant, not
     * from the latest one: jitter grants small shortfalls every few ticks, and before (2026-12-04) they added up to
     * 550 ms that a timer could spend at any moment. 2 s fails a legit 8 fps client in the simulator, 3 s does not.
     */
    static final long CATCH_UP_WINDOW_NANOS = 4_000_000_000L;
    /** Share of each tick forgiven for client clock drift (TimerA). */
    static final double DRIFT_ALLOWANCE = 0.001D;
    /**
     * Share of the lowest recent transaction round trip subtracted from the TimerA margin. A legitimate tick arrives at
     * least one uplink delay after it ran, and the clock bound lags it by at least one downlink delay, so a
     * legitimate client stays a round trip behind; half of the lowest one is taken as certain. The lowest round trip
     * starts at 0 and only rises by {@link #MIN_RTT_RISE_NANOS}: right after join the downlink is full of chunks and
     * the first round trips are seconds long while the uplink is fast, so they say nothing about the uplink.
     */
    static final double RTT_SHARE = 0.5D;
    /** How fast the lowest round trip is allowed to rise again per tick (2 ms per second). */
    static final long MIN_RTT_RISE_NANOS = 100_000L;
    /** Most clock progress credited to TimerB between two ticks. */
    static final long SLOW_CREDIT_NANOS = 150_000_000L;
    /** TimerB balance removed per tick: tolerates a client up to 1% slow. */
    static final long SLOW_LEAK_NANOS = 500_000L;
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
    /** Share of the way to zero one clock sync across a freeze moves timeSyncAdjustment (and back, per second). */
    static final double DIP_STEP = 0.2D;
    /** Highest slowdown share the dip model grants (many freezes in a row). */
    static final double DIP_MAX = 0.9D;
    /** The allowance may absorb up to this many times what the modelled dip loses per tick (jitter, sync timing). */
    static final double DIP_RATE_FACTOR = 2.0D;
    /**
     * Share of the TimerB margin used while no freeze allowance is active: without a recent freeze, a legitimate
     * client's balance stays well below it (simulator and corpus), so a slow timer is reported sooner. 30 ms by
     * default (was a third, 100 ms, until 2026-12-04): 0 failures on all 295 traces down to 30 ms and in the
     * simulator down to 15 ms.
     */
    static final double CALM_MARGIN_SHARE = 0.1D;
    /** The adjustment recovers 20% per second; after 30 s less than 0.2% of the dip is left. */
    static final long FREEZE_ALLOWANCE_TTL_NANOS = 30_000_000_000L;
    /**
     * TimerB judges the lowest balance over this much arrival time. A legitimate spike (the clock jumps, and the ticks
     * the client ran meanwhile arrive in the same moment) is gone within it; a slow client stays up.
     */
    static final long SLOW_WINDOW_NANOS = 150_000_000L;
    /**
     * Most ticks after the answers that proved a grant that may still spend it: Minecraft.Timer runs at most 10 ticks
     * per frame, and the frame that catches up starts by answering the queued transactions.
     */
    static final int CATCH_UP_TICKS = 10;
    /** TimerC: the current offset (and round trip) floor is the lowest over this much arrival time. */
    static final long SKEW_WINDOW_NANOS = 3_000_000_000L;
    /**
     * TimerC: the epoch's anchor is the floor over its first this-much, and later follows every rise of the floor
     * over this much: long enough that the lowest sample is near the true floor even at high jitter.
     */
    static final long SKEW_ANCHOR_NANOS = 8_000_000_000L;
    /**
     * TimerC: a tick gap (arrival) that may hide lost ticks (a frame over 500 ms loses ticks in Minecraft.Timer, a
     * frame over 1 s all of them) starts a new epoch, so the offset step the lost ticks cause is forgiven.
     */
    static final long SKEW_BREAK_GAP_NANOS = 400_000_000L;
    /**
     * TimerC: share of the uplink spread (average offset above the floor) added to the margin, at most
     * {@link #SKEW_SPREAD_CAP_NANOS}. The lowest of a few seconds of samples is further above the true floor the more
     * the uplink jitters; a client adding jitter on purpose buys at most the cap.
     */
    static final double SKEW_SPREAD_SHARE = 0.3D;
    static final long SKEW_SPREAD_CAP_NANOS = 60_000_000L;
    /** TimerC: ticks the spread average spans (10 s). */
    private static final int SKEW_SPREAD_TICKS = 200;
    private static final int WINDOW_SIZE = 256;
    /** Catch-up grants kept apart; more within one window merge into the newest. */
    private static final int GRANTS = 32;
    /** Excess (ms) at which a failed tick gets the full weight of 2. */
    private static final double FULL_WEIGHT_AT_MS = 50.0D;

    private static final long TICK_COST_A = Math.round(TICK_NANOS * (1.0D - DRIFT_ALLOWANCE));

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private boolean started;
    private long tickTime;
    /** Sum of the unspent grants below. */
    private long catchUpNanos;
    /** Unspent catch-up grants (ring, oldest first), each usable for {@link #CATCH_UP_WINDOW_NANOS}. */
    private final long[] grantAt = new long[GRANTS];
    private final long[] grantLeft = new long[GRANTS];
    private int grantHead;
    private int grantLength;
    /** Answered-transaction count when the live grants were made, and ticks run since then. */
    private long grantSequence;
    private int ticksSinceGrant;
    /** The clock that frame proved. */
    private long grantClock;
    private long minRttNanos;
    private long lastClock;
    private long slowBalance;
    /** Sliding minimum of {@code slowBalance} over {@link #SLOW_WINDOW_NANOS} (monotonic queue, ring buffer). */
    private final long[] windowNanos = new long[WINDOW_SIZE];
    private final long[] windowValues = new long[WINDOW_SIZE];
    private int windowHead;
    private int windowLength;
    private long lastTickNanos;
    private long freezeAllowance;
    private long freezeAllowanceUntil;
    /** Largest share the vanilla timer may run slow by after the freezes seen, as of {@link #dipAt}. */
    private double dip;
    private long dipAt;

    /** TimerC: ticks counted (TimerA's extra ticks excluded), epoch anchor and carried lead. */
    private long skewTicks;
    private long skewEpochStart;
    private long skewAnchorOffset;
    private long skewAnchorRtt;
    private long skewCarried;
    private long skewLead;
    private long skewSpread;
    private long maxSkewLeadNanos = Long.MIN_VALUE;
    private final MinWindow skewOffsets = new MinWindow(SKEW_WINDOW_NANOS);
    private final MinWindow skewRtts = new MinWindow(SKEW_WINDOW_NANOS);
    private final MinWindow skewOffsetsLong = new MinWindow(SKEW_ANCHOR_NANOS);
    private final MinWindow skewRttsLong = new MinWindow(SKEW_ANCHOR_NANOS);

    private final double[] buffers = new double[3];
    private final int[] violations = new int[3];
    private final long[] failedTicks = new long[3];
    private long evaluatedTicks;
    private long maxAheadNanos = Long.MIN_VALUE;
    private long maxSlowNanos = Long.MIN_VALUE;
    /** The last tick failed TimerA (one tick more than real time allows); see {@link #takeExcessTick()}. */
    private boolean excessTick;
    private long excessTicks;

    public TimerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        excessTick = false;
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
            slowBalance = SLOW_FLOOR_NANOS;
            // Joining is a stall like any other; the first frame may catch up, and the freeze may slow the timer.
            grant(nanos, CATCH_UP_NANOS);
            grantSequence = latency.ackedSequence();
            grantClock = clock;
            grantFreezeAllowance(nanos);
            skewEpoch(nanos);
            return;
        }
        evaluatedTicks++;
        CheckConfig cfg = config.get();
        if (gap > FREEZE_GAP_NANOS) {
            grantFreezeAllowance(nanos);
        }
        fast(player, cfg, nanos, clock, latency.ackedSequence());
        slow(player, cfg, nanos, gap, clock);
        skew(player, cfg, nanos, gap, rtt);
    }

    /**
     * TimerC. {@code offset} = arrival time minus the tick's place in a 20 per second schedule (50 ms less the drift
     * allowance per tick). For a client keeping real time it is its start time plus the uplink delay plus how late
     * the frame ran the tick: all non-negative extras, so its floor over 2 s is flat, and lost ticks only raise it.
     * A timer client's floor falls by its speed-up times the elapsed time. The lead is the fall of the floor since
     * the epoch's anchor (the floor over its first 2 s), minus how much the round trip floor fell meanwhile (a
     * shorter uplink lowers both). Epochs end at tick gaps that may hide lost ticks; what an epoch proved (never
     * below 0) is carried into the next. Ticks TimerA already failed are not counted.
     */
    private void skew(PlayerContext player, CheckConfig cfg, long nanos, long gap, long rtt) {
        if (excessTick) {
            return;
        }
        skewTicks++;
        if (gap > SKEW_BREAK_GAP_NANOS) {
            skewEpoch(nanos);
        }
        long offset = nanos - skewTicks * TICK_COST_A;
        skewOffsets.add(nanos, offset);
        skewRtts.add(nanos, rtt);
        skewOffsetsLong.add(nanos, offset);
        skewRttsLong.add(nanos, rtt);
        if (nanos - skewEpochStart < SKEW_WINDOW_NANOS) {
            skewAnchorOffset = Math.min(skewAnchorOffset, offset);
            skewAnchorRtt = Math.min(skewAnchorRtt, rtt);
            return;
        }
        long floor = skewOffsets.min(nanos);
        long rttFloor = skewRtts.min(nanos);
        skewSpread += (offset - floor - skewSpread) / SKEW_SPREAD_TICKS;
        // The anchors follow every rise of the long floor: a client that kept real time banks neither the drift
        // allowance nor a legitimate slow phase (the timer dip after a freeze, a lost-tick step the gap rule
        // missed) against a later timer. Over 5 s a rise is real, not one lucky window.
        skewAnchorOffset = Math.max(skewAnchorOffset, skewOffsetsLong.min(nanos));
        skewAnchorRtt = Math.max(skewAnchorRtt, skewRttsLong.min(nanos));
        long rttDrop = Math.max(0L, skewAnchorRtt - rttFloor);
        skewLead = skewCarried + (skewAnchorOffset - floor) - rttDrop;
        maxSkewLeadNanos = Math.max(maxSkewLeadNanos, skewLead);
        CheckSettings s = cfg.get(CheckType.TIMER_C);
        if (!s.enabled) {
            return;
        }
        long marginNanos = Math.round(s.margin * 1e6)
                + Math.min(SKEW_SPREAD_CAP_NANOS, Math.round(skewSpread * SKEW_SPREAD_SHARE));
        if (skewLead > marginNanos) {
            long lead = skewLead;
            // Count the extra tick as caught, so every extra tick fails once.
            skewCarried -= TICK_COST_A;
            skewLead -= TICK_COST_A;
            judge(player, s, CheckType.TIMER_C, 2, (lead - marginNanos) / 1e6, String.format(
                    "ticks %.0fms ahead of schedule over %.0fs", lead / 1e6, (nanos - skewEpochStart) / 1e9));
        } else {
            decay(s, 2);
        }
    }

    private void skewEpoch(long nanos) {
        if (nanos - skewEpochStart >= SKEW_WINDOW_NANOS && skewEpochStart != 0) {
            skewCarried = Math.max(0L, skewLead);
        }
        skewEpochStart = nanos;
        skewAnchorOffset = Long.MAX_VALUE;
        // The round trip floor just before the gap also counts, so holding answers across it gains nothing.
        skewAnchorRtt = skewRtts.isEmpty() ? Long.MAX_VALUE : skewRtts.min(nanos);
        skewOffsets.clear();
        skewRtts.clear();
        skewOffsetsLong.clear();
        skewRttsLong.clear();
    }

    private void grantFreezeAllowance(long nanos) {
        freezeAllowance = Math.min(MAX_FREEZE_ALLOWANCE_NANOS, freezeAllowance + FREEZE_ALLOWANCE_NANOS);
        freezeAllowanceUntil = nanos + FREEZE_ALLOWANCE_TTL_NANOS;
        // Each sync across a freeze moves timeSyncAdjustment at most a fifth of the way towards zero.
        dip = DIP_STEP + (1.0D - DIP_STEP) * dipNow(nanos);
        dipAt = nanos;
    }

    /** The slowdown share still possible now: the adjustment recovers a fifth of the way back per second. */
    private double dipNow(long nanos) {
        return dip == 0.0D ? 0.0D : dip * Math.pow(1.0D - DIP_STEP, (nanos - dipAt) / 1e9);
    }

    private void fast(PlayerContext player, CheckConfig cfg, long nanos, long clock, long sequence) {
        long next = tickTime + TICK_COST_A;
        // Vanilla catches up only in the frame that answered the transactions proving the lost time: once a later
        // transaction is answered (a later frame) or more ticks ran than one frame can run, every grant is over.
        boolean frameOver = sequence != grantSequence || ++ticksSinceGrant >= CATCH_UP_TICKS;
        // Each shortfall may be spent by the catch-up ticks within the window after it, not by ticks long after:
        // otherwise jitter keeps granting small ones, which add up to a bank a timer can spend at any moment.
        while (grantLength > 0 && (frameOver || nanos - grantAt[grantHead] > CATCH_UP_WINDOW_NANOS)) {
            // Catch-up ticks that did not need this grant (high ping) may still have left tickTime above the client's
            // real clock; settle that now, never below what the transactions prove.
            long left = grantLeft[grantHead];
            // At the end of the catch-up frame, the frame's last tick down to the clock that frame proved: the
            // ticks after its first one ran for time before that clock (the current tick is not one of them).
            long floor = frameOver ? grantClock + TICK_COST_A : clock;
            next -= Math.min(left, Math.max(0L, next - floor));
            catchUpNanos -= left;
            grantHead = (grantHead + 1) % GRANTS;
            grantLength--;
        }
        if (clock > next) {
            // The client is behind what its transactions prove: forget the lost time, but let the vanilla catch-up
            // ticks that may follow spend it.
            grant(nanos, Math.min(CATCH_UP_NANOS - catchUpNanos, clock - next));
            grantSequence = sequence;
            grantClock = clock;
            ticksSinceGrant = 0;
            next = clock;
        }
        CheckSettings s = cfg.get(CheckType.TIMER_A);
        long marginNanos = Math.round(s.margin * 1e6) - Math.round(minRttNanos * RTT_SHARE);
        long ahead = next - nanos;
        if (ahead > marginNanos && catchUpNanos > 0 && next > clock) {
            // A catch-up tick: spend the forgiven time, but never below what the transactions prove.
            long use = Math.min(catchUpNanos, next - clock);
            next -= use;
            ahead -= use;
            spend(use);
        }
        tickTime = next;
        maxAheadNanos = Math.max(maxAheadNanos, ahead);
        if (!s.enabled) {
            return;
        }
        if (ahead > marginNanos) {
            // Do not count this tick, so every extra tick fails exactly once.
            tickTime -= TICK_COST_A;
            excessTick = true;
            excessTicks++;
            judge(player, s, CheckType.TIMER_A, 0, (ahead - marginNanos) / 1e6, String.format(
                    "tick %.0fms ahead of real time", ahead / 1e6));
        } else {
            decay(s, 0);
        }
    }

    private void grant(long nanos, long amount) {
        if (amount <= 0) {
            return;
        }
        if (grantLength == GRANTS) {
            // Merge into the newest grant (it now expires with it).
            int last = (grantHead + grantLength - 1) % GRANTS;
            grantLeft[last] += amount;
            grantAt[last] = nanos;
        } else {
            int tail = (grantHead + grantLength) % GRANTS;
            grantAt[tail] = nanos;
            grantLeft[tail] = amount;
            grantLength++;
        }
        catchUpNanos += amount;
    }

    /** Spends the oldest grants first. */
    private void spend(long amount) {
        catchUpNanos -= amount;
        while (amount > 0 && grantLength > 0) {
            long take = Math.min(amount, grantLeft[grantHead]);
            grantLeft[grantHead] -= take;
            amount -= take;
            if (grantLeft[grantHead] == 0) {
                grantHead = (grantHead + 1) % GRANTS;
                grantLength--;
            }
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
        if (nanos - freezeAllowanceUntil > 0) {
            marginNanos = Math.round(marginNanos * CALM_MARGIN_SHARE);
        }
        if (slowBalance > 0 && freezeAllowance > 0 && gap < DIP_TICK_GAP_NANOS) {
            // Time a vanilla timer may lose after a long freeze; see the class comment. Absorbed down to zero, not
            // just to the margin, so a later freeze does not start from a balance already at the margin.
            // At most what a client running that much slow loses per tick, so a slow timer right after a freeze
            // is not hidden by the whole allowance at once.
            double q = Math.min(DIP_MAX, dipNow(nanos));
            long rate = Math.round(TICK_NANOS * DIP_RATE_FACTOR * q / (1.0D - q));
            long use = Math.min(Math.min(freezeAllowance, rate), slowBalance);
            slowBalance -= use;
            freezeAllowance -= use;
        }
        long sustained = windowMin(nanos, slowBalance);
        maxSlowNanos = Math.max(maxSlowNanos, sustained);
        if (!s.enabled) {
            return;
        }
        if (sustained > marginNanos) {
            long behind = sustained;
            // Count the missing tick as sent, so every missing tick fails exactly once.
            slowBalance -= TICK_NANOS;
            for (int k = 0; k < windowLength; k++) {
                windowValues[(windowHead + k) % WINDOW_SIZE] -= TICK_NANOS;
            }
            judge(player, s, CheckType.TIMER_B, 1, (behind - marginNanos) / 1e6, String.format(
                    "ticks %.0fms behind the client's clock", behind / 1e6));
        } else {
            decay(s, 1);
        }
    }

    /** Adds a value to the sliding window and returns the window's minimum. */
    private long windowMin(long nanos, long value) {
        while (windowLength > 0 && windowValues[(windowHead + windowLength - 1) % WINDOW_SIZE] >= value) {
            windowLength--;
        }
        if (windowLength == WINDOW_SIZE) {
            windowHead = (windowHead + 1) % WINDOW_SIZE;
            windowLength--;
        }
        int tail = (windowHead + windowLength) % WINDOW_SIZE;
        windowNanos[tail] = nanos;
        windowValues[tail] = value;
        windowLength++;
        while (nanos - windowNanos[windowHead] > SLOW_WINDOW_NANOS) {
            windowHead = (windowHead + 1) % WINDOW_SIZE;
            windowLength--;
        }
        return windowValues[windowHead];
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
        if (type == CheckType.TIMER_C) {
            return 2;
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

    /**
     * Network thread, right after the flying packet that ran {@link #onClientTick}: true (once) if that tick was one more
     * than the client's real time allows (it failed TimerA). Timer mitigation drops such a packet before the server
     * handles it, so the server runs exactly as many player ticks as real time allows. The tick is
     * already not counted by TimerA, so a client that then slows down is not judged slow for the dropped ticks, and a
     * legitimate client never fails it (lag bursts are covered by the catch-up allowance, see the class comment).
     */
    public boolean takeExcessTick() {
        boolean excess = excessTick;
        excessTick = false;
        return excess;
    }

    /**
     * Valid during {@link PlayerContext.TickListener} callbacks registered after this one: the current tick failed
     * TimerA (one more tick than the client's real time allows). Does not consume it; see {@link #takeExcessTick()}.
     * Always false while TimerA is disabled.
     */
    public boolean excessThisTick() {
        return excessTick;
    }

    /** Ticks that failed TimerA since the session started (each one a tick timer mitigation may drop). */
    public long excessTicks() {
        return excessTicks;
    }

    public long evaluatedTicks() {
        return evaluatedTicks;
    }

    /** Largest TimerA lead over real time seen, after catch-up allowance (nanos; negative = always behind). */
    public long maxAheadNanos() {
        return maxAheadNanos;
    }

    /** TimerC lead at the last judged tick (nanos). */
    public long skewLeadNanos() {
        return skewLead;
    }

    /** Largest TimerC lead seen (nanos). */
    public long maxSkewLeadNanos() {
        return maxSkewLeadNanos;
    }

    /** Largest sustained TimerB balance seen (nanos; lowest over {@link #SLOW_WINDOW_NANOS}). */
    public long maxSlowNanos() {
        return maxSlowNanos;
    }

    /** Sliding minimum over a span of arrival time (monotonic queue in a fixed ring). */
    private static final class MinWindow {
        private final long span;
        private final long[] at = new long[WINDOW_SIZE];
        private final long[] values = new long[WINDOW_SIZE];
        private int head;
        private int length;

        MinWindow(long span) {
            this.span = span;
        }

        void add(long nanos, long value) {
            while (length > 0 && values[(head + length - 1) % WINDOW_SIZE] >= value) {
                length--;
            }
            if (length == WINDOW_SIZE) {
                head = (head + 1) % WINDOW_SIZE;
                length--;
            }
            int tail = (head + length) % WINDOW_SIZE;
            at[tail] = nanos;
            values[tail] = value;
            length++;
        }

        long min(long nanos) {
            while (length > 1 && nanos - at[head] > span) {
                head = (head + 1) % WINDOW_SIZE;
                length--;
            }
            return values[head];
        }

        boolean isEmpty() {
            return length == 0;
        }

        void clear() {
            length = 0;
        }
    }
}
