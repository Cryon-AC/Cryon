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
    /** The held look lasts at most this many ticks. */
    private static final int MAX_PLATEAU = 3;
    /** Ticks a click waits: the held look may end at t+2, then the return and one calm tick. */
    private static final int SNAP_WAIT = MAX_PLATEAU + 1;
    /** Ticks before the click that are read: the held look may start at t-3, after a turn and one calm tick. */
    private static final int SNAP_BACK = MAX_PLATEAU + 2;

    private final SubCheck snaps;
    private final SubCheck exact;
    private final LookReturns returns = new LookReturns();
    private long tick;
    /** The most client ticks up to each of the last ticks ({@link #tick}). */
    private final long[] mostTicks = new long[LookReturns.RING];
    /** The ticks of the clicks that wait for what the look does after them. */
    private final long[] clicks = new long[ScaffoldChecks.MAX_PENDING];
    private int waiting;
    long snapsJudged;
    long returnsJudged;

    LookBack(SubCheck snaps, SubCheck exact) {
        this.snaps = snaps;
        this.exact = exact;
    }

    /** A click; the flying packet that ends its tick is the next one. One entry per tick. */
    void click() {
        long now = tick + 1;
        if (waiting < clicks.length && (waiting == 0 || clicks[waiting - 1] != now)) {
            clicks[waiting++] = now;
        }
    }

    /**
     * A flying packet, at most the client's tick {@code most}; {@code blind}: its look may not be the player's own.
     */
    void tick(PlayerContext player, long most, boolean blind) {
        tick++;
        mostTicks[slot(tick)] = most;
        returns.add(tick, player.self().yaw(), player.self().pitch(), blind);
    }

    private static int slot(long tick) {
        return (int) (tick & (LookReturns.RING - 1));
    }

    /** ScaffoldD: the clicks whose looks after them are known now. */
    void judgeSnaps(PlayerContext player) {
        if (waiting == 0 || clicks[0] + SNAP_WAIT > tick) {
            return;
        }
        CheckSettings s = snaps.settings();
        int kept = 0;
        for (int k = 0; k < waiting; k++) {
            long t = clicks[k];
            if (t + SNAP_WAIT > tick) {
                clicks[kept++] = t;
                continue;
            }
            // The window t-4 .. t+4 must still be in the ring and its looks the client's own.
            if (t - SNAP_BACK < 1 || tick - (t - SNAP_BACK) >= LookReturns.RING) {
                continue;
            }
            boolean blind = false;
            for (long j = t - SNAP_BACK; j <= t + SNAP_WAIT && !blind; j++) {
                blind = returns.blind(j);
            }
            if (blind) {
                continue;
            }
            snapsJudged++;
            double snap = snap(t, SNAP_MIN + s.margin);
            if (snap == 0.0D || !s.enabled) {
                snaps.pass();
                continue;
            }
            snaps.failWeighted(player, 1.0D, snap, String.format("turned %.0f deg to a block for the click and back the "
                    + "next tick (yaw %.1f, pitch %.1f)", snap, returns.yaw(t), returns.pitch(t)));
        }
        waiting = kept;
    }

    /**
     * The largest snap around the click of tick {@code t}: from a calm look, a turn of at least {@code min} in one tick
     * into a look held 1 to {@link #MAX_PLATEAU} ticks that holds the click's look (tick t-1 or t), then a turn of at
     * least {@code min} in one tick back to within {@link #RETURN_SHARE} of the look before, which stays calm. A human
     * turning to a block and back speeds up and slows down over several ticks. 0 if there is none.
     */
    private double snap(long t, double min) {
        double best = 0.0D;
        for (long s = t - MAX_PLATEAU; s <= t; s++) {
            for (long e = Math.max(s, t - 1); e <= Math.min(s + MAX_PLATEAU - 1, t + SNAP_WAIT - 2); e++) {
                double in = angle(s - 1, s);
                double out = angle(e, e + 1);
                double m = Math.min(in, out);
                if (m < min || m <= best) {
                    continue;
                }
                if (mostTicks[slot(e + 1)] - mostTicks[slot(s)] > MAX_PLATEAU) {
                    continue; // ticks without a packet may have held the look longer than its packets show
                }
                double drift = m * PLATEAU_SHARE;
                boolean held = angle(s, e) <= drift && angle(s - 2, s - 1) <= drift && angle(e + 1, e + 2) <= drift;
                for (long j = s; j < e && held; j++) {
                    held = angle(j, j + 1) <= drift;
                }
                if (held && angle(s - 1, e + 1) <= m * RETURN_SHARE) {
                    best = m;
                }
            }
        }
        return best;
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
