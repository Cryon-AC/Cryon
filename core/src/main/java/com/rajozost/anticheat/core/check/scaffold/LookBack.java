package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.LookReturns;
import com.rajozost.anticheat.core.check.SubCheck;

/**
 * Looks turned to the block for the click only: ScaffoldD, a turn there and back within a few ticks, and ScaffoldI, the
 * exact look back after the click ({@link LookReturns}). No allocation.
 */
final class LookBack {

    /** ScaffoldD: smallest turn (degrees) into and out of the held look; {@code margin} adds to it. */
    private static final double SNAP_MIN = 20.0D;
    /** The look held for the click may drift at most this share of the smaller snap. */
    private static final double PLATEAU_SHARE = 0.25D;
    /** The look after the return lies within this share of the smaller snap from the look before. */
    private static final double RETURN_SHARE = 0.35D;
    /** Packets of two ticks that come closer together than this may be one frame's. */
    private static final long APART = 25_000_000L;

    /** {@link #snap}: a slow frame or a module's turn, which the client's packets do not tell apart. */
    private static final double UNKNOWN = -1.0D;

    /** Short frames this long before the turn, too: the longer, the surer one of the slow ones shows. */
    private static final long LEAD = 150_000_000L;

    private final SubCheck snaps;
    private final SubCheck exact;
    private final LookReturns returns = new LookReturns();
    /** The held look lasts at most this many ticks. */
    private final int longest;
    /** What one such click adds. */
    private final double weight;
    /** Ticks a click waits: the held look may end {@link #longest} - 1 ticks after it, then the return and a calm tick. */
    private final int wait;
    /** Ticks before the click that are read: the held look may start {@link #longest} before it, after a turn and a calm tick. */
    private final int back;
    private long tick;
    /** The most client ticks up to each of the last ticks ({@link #tick}). */
    private final long[] mostTicks = new long[LookReturns.RING];
    /** When their packets came. */
    private final long[] arrived = new long[LookReturns.RING];
    /** Since when the client's frames had been short by then ({@link ShortFrames#since}). */
    private final long[] brief = new long[LookReturns.RING];
    /** The ticks of the clicks that wait for what the look does after them. */
    private final long[] clicks = new long[ScaffoldChecks.MAX_PENDING];
    private int waiting;
    long snapsJudged;
    long returnsJudged;

    LookBack(SubCheck snaps, SubCheck exact, int longest, double weight) {
        this.snaps = snaps;
        this.exact = exact;
        this.longest = longest;
        this.weight = weight;
        wait = longest + 1;
        back = longest + 2;
    }

    /** A click; the flying packet that ends its tick is the next one. One entry per tick. */
    void click() {
        long now = tick + 1;
        if (waiting < clicks.length && (waiting == 0 || clicks[waiting - 1] != now)) {
            clicks[waiting++] = now;
        }
    }

    /**
     * A flying packet, at most the client's tick {@code most}; {@code blind}: its look may not be the player's own;
     * {@code brief}: since when its frames were surely short.
     */
    void tick(PlayerContext player, long nanos, long most, boolean blind, long brief) {
        tick++;
        this.brief[slot(tick)] = brief;
        arrived[slot(tick)] = nanos;
        mostTicks[slot(tick)] = most;
        returns.add(tick, player.self().yaw(), player.self().pitch(), blind);
    }

    private static int slot(long tick) {
        return (int) (tick & (LookReturns.RING - 1));
    }

    /** ScaffoldD: the clicks whose looks after them are known now. */
    void judgeSnaps(PlayerContext player) {
        if (waiting == 0 || clicks[0] + wait > tick) {
            return;
        }
        CheckSettings s = snaps.settings();
        int kept = 0;
        for (int k = 0; k < waiting; k++) {
            long t = clicks[k];
            if (t + wait > tick) {
                clicks[kept++] = t;
                continue;
            }
            // The window t-4 .. t+4 must still be in the ring and its looks the client's own.
            if (t - back < 1 || tick - (t - back) >= LookReturns.RING) {
                continue;
            }
            boolean blind = false;
            for (long j = t - back; j <= t + wait && !blind; j++) {
                blind = returns.blind(j);
            }
            if (blind) {
                continue;
            }
            snapsJudged++;
            double snap = snap(t, SNAP_MIN + s.margin);
            if (snap == UNKNOWN) {
                continue;
            }
            if (snap == 0.0D || !s.enabled) {
                snaps.pass();
                continue;
            }
            snaps.failWeighted(player, weight, snap, String.format("turned %.0f deg to a block for the click and back "
                    + "the next tick (yaw %.1f, pitch %.1f)", snap, returns.yaw(t), returns.pitch(t)));
        }
        waiting = kept;
    }

    /**
     * The largest snap around the click of tick {@code t}: from a calm look, a turn of at least {@code min} in one tick
     * into a look held 1 to {@link #longest} ticks that holds the click's look (tick t-1 or t), then a turn of at
     * least {@code min} in one tick back to within {@link #RETURN_SHARE} of the look before, which stays calm. A human
     * turning to a block and back speeds up and slows down over several ticks. 0 if there is none.
     *
     * <p>The look only changes with a frame, so under 20 fps a flick of any client is one step, and its look is held for
     * the frame's other ticks: with frames that slow it is not judged. Ticks without a packet are {@link #UNKNOWN}, unless
     * the client showed that it drew frames meanwhile.
     */
    private double snap(long t, double min) {
        double best = 0.0D;
        boolean unknown = false;
        for (long s = t - longest; s <= t; s++) {
            for (long e = Math.max(s, t - 1); e <= Math.min(s + longest - 1, t + wait - 2); e++) {
                double in = angle(s - 1, s);
                double out = angle(e, e + 1);
                double m = Math.min(in, out);
                if (m < min || m <= best) {
                    continue;
                }
                long most = mostTicks[slot(e + 1)] - mostTicks[slot(s)];
                if (most > longest) {
                    continue; // ticks without a packet may have held the look longer than its packets show
                }
                if (slowFrames(s - 2, e + 2)) {
                    continue;
                }
                double drift = m * PLATEAU_SHARE;
                boolean held = angle(s, e) <= drift && angle(s - 2, s - 1) <= drift && angle(e + 1, e + 2) <= drift;
                for (long j = s; j < e && held; j++) {
                    held = angle(j, j + 1) <= drift;
                }
                if (held && angle(s - 1, e + 1) <= m * RETURN_SHARE) {
                    boolean shown = most <= e - s + 1 || brief[slot(e + 1)] <= arrived[slot(s)] - LEAD;
                    unknown |= !shown;
                    best = shown ? m : best;
                }
            }
        }
        return best == 0.0D && unknown ? UNKNOWN : best;
    }

    /** Two of these ticks may be one frame's: they came together and with the same look. */
    private boolean slowFrames(long from, long to) {
        for (long j = from; j < to; j++) {
            if (arrived[slot(j + 1)] - arrived[slot(j)] < APART && returns.yaw(j) == returns.yaw(j + 1)
                    && returns.pitch(j) == returns.pitch(j + 1)) {
                return true;
            }
        }
        return false;
    }

    /** Angle in degrees between the looks of ticks {@code a} and {@code b} (yaw wrapped, then with pitch). */
    private double angle(long a, long b) {
        double dy = (returns.yaw(b) - returns.yaw(a)) % 360.0D;
        if (dy > 180.0D) {
            dy -= 360.0D;
        } else if (dy < -180.0D) {
            dy += 360.0D;
        }
        double dp = returns.pitch(b) - returns.pitch(a);
        return Math.sqrt(dy * dy + dp * dp);
    }

    /**
     * ScaffoldI: a block click between a look and the exact way back to it ({@link LookReturns}). One no return covered
     * passes.
     */
    void judgeReturn(PlayerContext player, boolean click) {
        CheckSettings s = exact.settings();
        if (returns.click(tick, click)) {
            returnsJudged++;
            exact.pass();
        }
        int covered = returns.covered(tick, s.margin);
        returnsJudged += covered;
        if (covered == 0 || !s.enabled) {
            return;
        }
        double weight = returns.weight(tick);
        if (weight > 0.0D) {
            exact.failWeighted(player, weight, 0.0D, returns.describe(tick, "block click(s)"));
        }
    }
}
