package com.rajozost.anticheat.core.check.knockbackdelay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.util.RecentTimes;

import java.util.function.Supplier;

/**
 * KnockbackDelay: the client holds every packet from its own knockback on, and keeps the old motion meanwhile. The
 * platform writes a transaction right before and right after every {@code S12} for the player, so the client answers both
 * in the same frame or in neighbouring ones; the <em>onset</em>, how much later than the first the second is answered
 * (each from when it was sent), is the delay. The same onset on every other pair of neighbouring answers gives the
 * line's own rate of such holds ({@link KnockbackShare}). See {@code docs/checks/knockback-delay.md}.
 *
 * <ul>
 *   <li><b>B</b>, every knockback a little late: an onset above {@value #SMALL_ONSET_MS} ms while the ticks kept coming,
 *       on many of the last {@value #RECENT}.</li>
 *   <li><b>C</b>, rare long holds: an onset above {@value #LONG_ONSET_MS} ms while the ticks kept coming.</li>
 *   <li><b>D</b>, ticks slowed after the knockback: {@link LateTicks}.</li>
 *   <li><b>E</b>, frozen holds: an onset above {@value #ONSET_MS} ms while the ticks stopped too, as in a frame hitch. It
 *       never passes B or C: it proves nothing for them.</li>
 * </ul>
 */
public final class KnockbackDelayChecks extends CheckFamily implements PlayerContext.MotionListener,
        PlayerContext.TransactionListener, PlayerContext.TickListener {

    /** The onset of a frozen hold, beyond the jitter of neighbouring answers. */
    static final long ONSET_MS = 21L;
    static final long SMOOTH_GAP_MS = 110L;
    static final long TICK_NANOS = 50_000_000L;
    /** Velocities smaller than this (blocks per tick) on both axes are not judged. */
    static final double MIN_VELOCITY = 0.1D;
    static final int RECENT = 10;
    public static final long SMALL_ONSET_MS = 8L;
    /** The transactions around a velocity are written within this (99 % in half of it, a real server with 70 bots). */
    static final long TOGETHER_MS = 1L;
    static final int MIN_SLOWED = 4;
    static final double SMALL_RATIO = 2.0D;
    /** B: log10 of the most that so many held knockbacks of {@value #RECENT} may be chance at the line's own rate. */
    static final double MOST_CHANCE = -5.0D;
    static final long LONG_ONSET_MS = 100L;
    /** C, D and E: knockbacks remembered. */
    static final int LONG_WINDOW = 100;
    /** As if one hold had been seen in this many pairs. */
    static final double PRIOR_PAIRS = 200.0D;
    /**
     * D: Jeffreys' prior (half a late window in one), in independent windows: neighbouring references share all but one
     * of their ticks, so {@value LateTicks#TICKS} of them are about one window's evidence.
     */
    static final double LATE_PRIOR = 5.0D;
    static final double LATE_PRIOR_REFERENCES = 10.0D;
    /** D, silent windows: one freeze is in twice as many references, those before it and the steps of its own length. */
    static final double STOOD_OVERLAP = 2.0D * LateTicks.TICKS;
    private static final double FULL_WEIGHT_AT_MS = 200.0D;
    private static final double LATE_FULL_WEIGHT_AT_MS = 100.0D;
    private static final long MS = 1_000_000L;
    private static final int WATCH_CAPACITY = 16;

    // Transactions written right before a velocity, oldest first.
    private final long[] watched = new long[WATCH_CAPACITY];
    private int watchedCount;
    private long lastAckSeq;
    private long lastAckRtt;
    private long lastAckSent;
    private final RecentTimes ticks = new RecentTimes(128);

    private final KnockbackShare small = holds(CheckType.KNOCKBACK_DELAY_B, RECENT);
    private final KnockbackShare longer = holds(CheckType.KNOCKBACK_DELAY_C, LONG_WINDOW);
    private final KnockbackShare frozen = holds(CheckType.KNOCKBACK_DELAY_E, LONG_WINDOW);
    private final KnockbackShare late = new KnockbackShare(sub(CheckType.KNOCKBACK_DELAY_D), LONG_WINDOW, LATE_PRIOR,
            LATE_PRIOR_REFERENCES, LATE_FULL_WEIGHT_AT_MS);
    private final KnockbackShare stood = new KnockbackShare(late.check, LONG_WINDOW, LATE_PRIOR, LATE_PRIOR_REFERENCES,
            STOOD_OVERLAP, LATE_FULL_WEIGHT_AT_MS);
    private final LateTicks lateTicks = new LateTicks(late, stood);

    private long judged;
    private long slowed;
    private long maxOnsetNanos;

    public KnockbackDelayChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.KNOCKBACK_DELAY_B, CheckType.KNOCKBACK_DELAY_C, CheckType.KNOCKBACK_DELAY_D,
                CheckType.KNOCKBACK_DELAY_E);
    }

    private KnockbackShare holds(CheckType type, int window) {
        return new KnockbackShare(sub(type), window, 1.0D, PRIOR_PAIRS, FULL_WEIGHT_AT_MS);
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        long v = player.latency().sentSequence();
        if (v <= 0 || Math.abs(y) < MIN_VELOCITY && x * x + z * z < MIN_VELOCITY * MIN_VELOCITY
                || watchedCount > 0 && watched[watchedCount - 1] == v) {
            return;
        }
        if (watchedCount == WATCH_CAPACITY) {
            dropWatched(1);
        }
        watched[watchedCount++] = v;
    }

    private void dropWatched(int oldest) {
        watchedCount -= oldest;
        System.arraycopy(watched, oldest, watched, 0, watchedCount);
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        ticks.add(nanos);
        lateTicks.onTick(player, nanos);
    }

    @Override
    public void onTransactionAck(PlayerContext player, long sequence, long rttNanos, long nanos) {
        boolean knockback = false;
        int answered = 0;
        while (answered < watchedCount && watched[answered] < sequence) {
            knockback |= watched[answered++] == sequence - 1;
        }
        dropWatched(answered);
        lateTicks.onAnswer(player, knockback, nanos);
        if (lastAckSeq > 0 && sequence == lastAckSeq + 1) {
            long onset = rttNanos - lastAckRtt;
            long gap = onset > SMALL_ONSET_MS * MS ? ticks.longestGap(nanos - rttNanos, nanos, null) : 0L;
            if (!knockback || !nextFrame(onset, nanos - rttNanos - lastAckSent, gap)) {
                onPair(player, knockback, onset, gap);
            }
        }
        lastAckSeq = sequence;
        lastAckRtt = rttNanos;
        lastAckSent = nanos - rttNanos;
    }

    /**
     * True if the second answer may only have waited for the next frame: the server wrote its transaction {@code
     * apartNanos} after the first, so a frame can have begun between them. A client at 20 fps runs a tick in each, in step
     * with the server's ticks, and then it does so at every knockback. Written right behind each other, as they nearly
     * always are, both are in the same frame but for chance.
     */
    private static boolean nextFrame(long onset, long apartNanos, long gap) {
        return onset > SMALL_ONSET_MS * MS && apartNanos > TOGETHER_MS * MS
                && onset + apartNanos <= gap + SMALL_ONSET_MS * MS;
    }

    /**
     * Two neighbouring answers. {@code gap}: the longest between two ticks since the server wrote the second transaction
     * (which can only add gaps from before the client saw it), up to its answer: after a freeze that comes before the
     * ticks of the frame that ends it.
     */
    private void onPair(PlayerContext player, boolean knockback, long onset, long gap) {
        boolean overSmall = onset > SMALL_ONSET_MS * MS + Math.round(small.check.settings().margin * MS);
        boolean isSmall = overSmall && smooth(onset, gap, SMALL_ONSET_MS);
        boolean smooth = smooth(onset, gap, ONSET_MS);
        boolean isLong = onset > LONG_ONSET_MS * MS && smooth;
        boolean isFrozen = onset > ONSET_MS * MS && !smooth;
        if (!knockback) {
            small.addReference(isSmall);
            longer.addReference(isLong);
            frozen.addReference(isFrozen);
            return;
        }
        judged++;
        judgeSmall(player, isSmall, isFrozen || overSmall && !isSmall, onset);
        longer.judge(player, isLong, onset, "packets held %.0fms from the knockback on with smooth ticks", "held");
        frozen.judge(player, isFrozen, onset, "packets held %.0fms from the knockback on while its ticks stopped",
                "held so");
    }

    /** True if the ticks kept coming, and the onset is longer than the longest gap by {@code byMs} beyond a tick. */
    private static boolean smooth(long onset, long gap, long byMs) {
        return gap >= 0 && gap <= SMOOTH_GAP_MS * MS && onset > gap - TICK_NANOS + byMs * MS;
    }

    private void judgeSmall(PlayerContext player, boolean slow, boolean noEvidence, long onset) {
        small.knockbacks.add(slow);
        if (!slow) {
            if (!noEvidence) {
                small.check.pass();
            }
            return;
        }
        slowed++;
        maxOnsetNanos = Math.max(maxOnsetNanos, onset);
        int recent = small.knockbacks.count();
        double rate = small.rate();
        if (recent >= MIN_SLOWED && recent / (double) RECENT >= SMALL_RATIO * rate
                && small.log10(RECENT) <= MOST_CHANCE) {
            small.check.failWeighted(player, small.weight(onset), onset / 1e6, String.format(
                    "packets held %.0fms from the knockback on with smooth ticks; %d of the last %d knockbacks "
                            + "held %dms+, the connection otherwise %.1f%%",
                    onset / 1e6, recent, RECENT, SMALL_ONSET_MS, 100.0D * rate));
        }
    }

    /** Knockbacks whose onset could be measured (both answers arrived in order). */
    public long judged() {
        return judged;
    }

    /** Knockbacks after which the packets were held {@value #SMALL_ONSET_MS} ms or more (B). */
    public long slowed() {
        return slowed;
    }

    /** Longest hold that began at a knockback, in milliseconds. */
    public double maxOnsetMs() {
        return maxOnsetNanos / 1e6;
    }

    /** For the tests: the measure of a rule, and how many knockbacks D judged. */
    KnockbackShare share(CheckType type) {
        return type == CheckType.KNOCKBACK_DELAY_B ? small : type == CheckType.KNOCKBACK_DELAY_C ? longer
                : type == CheckType.KNOCKBACK_DELAY_D ? late : frozen;
    }

    long lateJudged() {
        return lateTicks.judged();
    }
}
