package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;
import static com.rajozost.anticheat.core.check.lag.LagLine.SMOOTH_GAP_MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.util.RecentTimes;
import com.rajozost.anticheat.core.util.Stamps;

/**
 * BacktrackC: short inbound holds from one hit to the next. A Backtrack that only holds for a short delay right after its
 * own hit, and lets go when it hits again, shows as a batch of transactions whose answer was due at most
 * {@value #FLUSH_AFTER_ATTACK_MS} ms after an attack and came {@value #FLUSH_EXCESS_MS}+ ms late, at most
 * {@value #FLUSH_RELEASE_MS} ms after a tick with an attack, with ticks smooth.
 *
 * <p>A bad line holds as long, and a fast clicker always has a hit near both ends. So each hold is also laid over the
 * player's own clicks of the last {@value #SHIFTS} ticks, one tick earlier at a time: the share of them that hits begin
 * and end is the chance that this one did by itself. It fails when chance gives so many of the last holds at most
 * 10^-{@value #MIN_LOG} of the time. O({@value #SHIFTS} ticks) per hold, no allocation.
 */
final class HitHolds {

    static final int FLUSH_EXCESS_MS = 40;
    static final int FLUSH_AFTER_ATTACK_MS = 100;
    static final int FLUSH_RELEASE_MS = 10;
    /** The hold must exceed the longest tick gap since the batch was sent, minus one tick, by this much (hitches). */
    static final int FLUSH_SMOOTH_MS = 20;
    /** Answers to transactions sent this close together are one batch (the server writes them in the same tick). */
    static final long FLUSH_BATCH_NANOS = 10_000_000L;
    static final int FLUSH_HOLDS = 3;
    static final int REMEMBERED = 32;
    /** Holds this long apart are not of the same fights. */
    static final int FORGET_SECONDS = 120;
    static final int SHIFTS = 100;
    static final int MIN_SHIFTS = 10;
    /** A hold belongs to a row of hits, where its chance is known, this long after one. */
    static final int ROW_MS = 500;
    /** How much of a tick {@link #FLUSH_RELEASE_MS} is, and a little more. */
    static final double RELEASE_SHARE = 0.25D;
    static final int RESEND_SLACK_MS = 3;
    static final double MIN_LOG = 5.0D;
    private static final double FLUSH_WEIGHT = 1.5D;

    private final SubCheck check;
    private final LagLine line;
    private final HeldHits heldHits;
    /** When the batch being read was sent, and whether it was answered in time: only the first late one is a hold. */
    private long batch = Stamps.NEVER;
    private boolean inTime;
    private long lastHold = Stamps.NEVER;
    private final StallOdds odds = new StallOdds(REMEMBERED);

    HitHolds(SubCheck check, LagLine line, HeldHits heldHits) {
        this.check = check;
        this.line = line;
        this.heldHits = heldHits;
    }

    /** Reads the first answer of each batch of transactions. */
    void onAnswer(PlayerContext player, long nanos, long rtt, long floor) {
        long sent = nanos - rtt;
        if (batch != Stamps.NEVER && Math.abs(sent - batch) <= FLUSH_BATCH_NANOS) {
            return;
        }
        batch = sent;
        long excess = rtt - floor;
        boolean inTimeBefore = inTime;
        inTime = excess <= FLUSH_EXCESS_MS * MS + Math.round(check.settings().margin * MS);
        // When its answer would have come: what the server wrote just before a hit reached it is held by that hit too.
        long due = sent + floor;
        long attack = line.attacks.atOrBefore(due);
        if (inTime || !inTimeBefore || attack == Stamps.NEVER || due - attack > ROW_MS * MS) {
            return;
        }
        long gap = line.maxGapSince(sent, nanos, player.skipsTicks());
        if (gap < 0 || gap > SMOOTH_GAP_MS * MS || excess <= gap - TICK_NANOS + FLUSH_SMOOTH_MS * MS) {
            return;
        }
        boolean resent = oneResend(excess);
        double byItself = byItself(due, nanos, resent);
        if (byItself != byItself) {
            return;
        }
        if (lastHold != Stamps.NEVER && nanos - lastHold > FORGET_SECONDS * SECOND) {
            odds.clear();
        }
        lastHold = nanos;
        boolean onHits = betweenHits(due, nanos, FLUSH_RELEASE_MS * MS);
        odds.add(onHits, byItself);
        if (!onHits) {
            return;
        }
        check.judged++;
        double log = odds.log10(odds.size());
        if (odds.hits >= FLUSH_HOLDS && log <= -MIN_LOG) {
            check.failWeighted(player, FLUSH_WEIGHT, excess / 1e6, String.format(
                    "incoming packets held %.0fms above the %.0fms floor from %.0fms after a hit until the next hit;"
                            + " %d of %d holds did, %.1f expected (chance 10^%.1f)", excess / 1e6, floor / 1e6,
                    (due - attack) / 1e6, odds.hits, odds.size(), odds.expected, log) + heldHits.note());
        }
    }

    /** True if hits begin a hold from {@code due} to {@code until}, and end it at most {@code release} before. */
    private boolean betweenHits(long due, long until, long release) {
        long hit = line.attacks.atOrBefore(due);
        if (hit == Stamps.NEVER || due - hit > FLUSH_AFTER_ATTACK_MS * MS) {
            return false;
        }
        long tick = line.flyings.atOrBefore(until);
        if (tick == Stamps.NEVER || until - tick > release) {
            return false;
        }
        long before = line.flyings.atOrBefore(tick - 1);
        long last = line.attacks.atOrBefore(tick);
        return before != Stamps.NEVER && last != Stamps.NEVER && last - before > 0;
    }

    /**
     * The chance that hits begin and end a hold like this by themselves, or NaN if too few clicks tell. A resend comes a
     * fixed time after the server's tick, so for minutes it may end right behind the client's; other holds end anywhere.
     */
    private double byItself(long due, long until, boolean resent) {
        int shifts = 0;
        int between = 0;
        for (int k = 1; k <= SHIFTS; k++) {
            long shift = k * TICK_NANOS;
            long hit = line.attacks.atOrBefore(due - shift);
            if (hit != Stamps.NEVER && due - shift - hit <= ROW_MS * MS) {
                shifts++;
                between += betweenHits(due - shift, until - shift, resent ? FLUSH_RELEASE_MS * MS : SMOOTH_GAP_MS * MS)
                        ? 1 : 0;
            }
        }
        double share = shifts < MIN_SHIFTS ? Double.NaN : (between + 0.5D) / (shifts + 1.0D);
        return resent ? share : share * RELEASE_SHARE;
    }

    /**
     * True if TCP sending one lost packet again holds for as long: a round trip after a later packet was written, which is
     * at once or a server tick later, and as late as this player's answers usually are.
     */
    private boolean oneResend(long excess) {
        long least = excess - line.resendLeast;
        long most = excess - line.resendMost;
        long late = Math.round(2.0D * line.usualExcess) + RESEND_SLACK_MS * MS;
        return least >= -RESEND_SLACK_MS * MS && most <= late
                || least >= TICK_NANOS - RESEND_SLACK_MS * MS && most <= TICK_NANOS + late;
    }
}
