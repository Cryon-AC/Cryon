package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static com.rajozost.anticheat.core.check.lag.LagLine.SECOND;
import static com.rajozost.anticheat.core.check.lag.LagLine.TICK_NANOS;

import com.rajozost.anticheat.core.util.Chance;

/**
 * BacktrackA's equal holds: a cheat holds for its delay every time, a bad connection for whatever the loss costs. When
 * the last {@value #ROW} combat holds had {@value #MIN_ANSWERS}+ answers each and about the same excess, they only need
 * to come {@value #RATIO} times as often as such holds do at rest. A stream on the same line holds as evenly, but it does
 * not stop with the fight. At rest the window may be in the background, and answers in slow frames say less about how long
 * a hold was. O({@value #REMEMBERED}) per hold of such a row, no allocation.
 */
final class SteadyHolds {

    static final int ROW = 6;
    static final int MIN_ANSWERS = 3;
    /** So many holds of the row must be seen to have waited in the game: a slow computer hardly ever shows one. */
    static final int SHOWN = 2;
    static final long SPREAD_MS = 15L;
    static final double RATIO = 1.5D;
    /** At rest counts as if there had been one such hold more, in this many seconds more. */
    static final double PRIOR_SECONDS = 10.0D;
    /** So long without an attack is a rest: a cheat may go on holding for a moment after the last hit. */
    static final long REST_NANOS = 5L * SECOND;
    /** And so long before the first hit is none: a cheat holds as soon as a target is near. */
    static final long LEAD_NANOS = 2L * SECOND;
    /** Rest needed before chance can be told; with less, and no such hold in it, the prior stands in for it. */
    static final int MIN_REST_SECONDS = 10;
    /** The last seconds of fighting, and of rest, that count, however long ago. */
    static final int WINDOW_SECONDS = 120;
    static final long RESEND_SLACK_MS = 3L;
    /** A sender that hears of nothing behind a lost packet sends it again after this (Linux), and the line's round trip. */
    static final long TIMEOUT_MS = 200L;
    /** With too little rest, this share of at least this many holds as long as a lost packet's must be alike. */
    static final double ALIKE_SHARE = 0.75D;
    static final int ALIKE_HOLDS = 12;
    /** And this share of those a tick longer than that, which a line that loses packets mixes with others. */
    static final double ALL_ALIKE = 0.9D;
    /** Answers this much later than in the fight: slower frames. */
    static final long SLOWER_NANOS = 5L * MS;
    /** A hold let go at once: its answers arrive within this (a frame, and what the line splits). */
    static final long AT_ONCE_MS = 25L;
    private static final int REMEMBERED = 128;

    /** The holds of one kind of time, by how much of it had gone when they came. */
    private static final class Kind {
        final double[] at = new double[REMEMBERED];
        final long[] excess = new long[REMEMBERED];
        final double[] usual = new double[REMEMBERED];
        final boolean[] coarse = new boolean[REMEMBERED];
        final long[] start = new long[REMEMBERED];
        double seconds;
        int added;

        /** {@code usually}: how late the answers that nothing held came then. {@code inTicks}: every frame ran a tick. */
        void add(long began, long held, double usually, boolean inTicks) {
            int slot = added++ % REMEMBERED;
            at[slot] = seconds;
            excess[slot] = held;
            usual[slot] = usually;
            coarse[slot] = inTicks;
            start[slot] = began;
        }

        /** Forgets the holds that began at {@code from} or later. */
        void dropSince(long from) {
            for (int left = Math.min(added, REMEMBERED); left > 0 && start[(added - 1) % REMEMBERED] >= from; left--) {
                at[--added % REMEMBERED] = Double.NEGATIVE_INFINITY;
            }
        }

        double known() {
            return Math.min(seconds, WINDOW_SECONDS);
        }

        /**
         * How many of the last seconds' holds were at most {@code spread} longer or shorter. One from frames slower than
         * now, whose other answers came later than {@code usually}, may be a tick off, and one from frames that all ran a
         * tick may have been of any length.
         */
        int like(long held, long spread, double usually) {
            int n = 0;
            for (int k = 0; k < Math.min(added, REMEMBERED); k++) {
                long off = Math.abs(excess[k] - held) - (usual[k] - usually > SLOWER_NANOS ? TICK_NANOS : 0L);
                n += seconds - at[k] <= WINDOW_SECONDS && (coarse[k] || off <= spread) ? 1 : 0;
            }
            return n;
        }
    }

    private final LagLine line;
    private final Kind fight = new Kind();
    private final Kind rest = new Kind();
    private final long[] excess = new long[ROW];
    private final int[] answers = new int[ROW];
    private final long[] span = new long[ROW];
    private final boolean[] unread = new boolean[ROW];
    private int combatHolds;
    private boolean resting;
    /** The rest known when this one began. */
    private double restBefore;

    SteadyHolds(LagLine line) {
        this.line = line;
    }

    /** Time went by until {@code nanos}; {@code seconds} of it could have shown a hold. */
    void addTime(long nanos, double seconds) {
        if (line.attackedSince(nanos - FightHolds.COMBAT_LEAD_NANOS)) {
            if (resting) {
                resting = false;
                rest.dropSince(line.lastAttack - LEAD_NANOS);
                rest.seconds = Math.max(restBefore, rest.seconds - (double) LEAD_NANOS / SECOND);
            }
            fight.seconds += seconds;
        } else if (!line.attackedSince(nanos - REST_NANOS)) {
            if (!resting) {
                resting = true;
                restBefore = rest.seconds;
            }
            rest.seconds += seconds;
        }
    }

    /** A hold that began at {@code start}, out of combat. {@code inTicks}: every frame of the client ran a tick. */
    void addCalm(long start, long held, boolean inTicks) {
        if (!line.attackedSince(start - REST_NANOS)) {
            rest.add(start, held, line.usualExcess, inTicks);
        }
    }

    /**
     * A combat hold that began at {@code start}: its last answer came {@code spanNanos} after its first one. {@code
     * ranWithout}: {@link UnreadTicks#ranWithout} of one of its packets.
     */
    void addCombat(long start, long held, int heldAnswers, long spanNanos, boolean ranWithout) {
        int slot = combatHolds++ % ROW;
        excess[slot] = held;
        answers[slot] = heldAnswers;
        span[slot] = spanNanos;
        unread[slot] = ranWithout;
        fight.add(start, held, 0.0D, false);
    }

    /** True if the last {@link #ROW} combat holds were long and equal, and neither lost packets nor jitter give that. */
    boolean row(long floor) {
        long min = Long.MAX_VALUE;
        long max = Long.MIN_VALUE;
        for (int k = 0; k < ROW; k++) {
            if (answers[k] < MIN_ANSWERS) {
                return false;
            }
            min = Math.min(min, excess[k]);
            max = Math.max(max, excess[k]);
        }
        return max - min <= SPREAD_MS * MS && !jitterHolds() && (inGame() || !lostPackets(floor));
    }

    /**
     * True if holds as long as those of the row come clearly more often while fighting than at rest. How often they come at
     * rest is only known from a few, so their number in a fight is negative binomial: a short rest proves little.
     * With hardly any, holds as long as a lost packet's must also look like none ({@link #neverLost}).
     */
    boolean tooOften(long floor) {
        long usual = mean();
        int count = fight.like(usual, SPREAD_MS * MS, 0.0D);
        int atRest = rest.like(usual, SPREAD_MS * MS, line.usualExcess);
        double restSeconds = rest.known() + PRIOR_SECONDS;
        double fightSeconds = RATIO * fight.known();
        if (atRest == 0 && rest.known() < MIN_REST_SECONDS) {
            int all = fight.like(usual, Long.MAX_VALUE, 0.0D);
            return count >= fightSeconds / restSeconds && 3 * count > all && neverLost(usual, count, all, floor);
        }
        return Chance.negativeBinomial(count, atRest + 1.0D, restSeconds / (restSeconds + fightSeconds))
                < FightHolds.CHANCE;
    }

    /**
     * True if {@code count} of {@code all} holds, {@code usual} long, are no lost packets, on a line of which nothing else
     * is known. One that loses many holds often, and evenly where each tick is one packet; but some of its holds end at
     * once, and one loss that runs into the next makes the others of all lengths, a tick more at most when they are even.
     * Nearly all of a fixed delay's are alike, whether it lets go at once or not.
     */
    private boolean neverLost(long usual, int count, int all, long floor) {
        boolean many = all >= ALIKE_HOLDS;
        if (inGame() || many && atOnce() == 0 && count >= ALIKE_SHARE * all) {
            return true;
        }
        return !resent(usual, floor) && (!resent(usual - TICK_NANOS, floor) || many && count >= ALL_ALIKE * all);
    }

    /** True if the client's ticks show that its game kept packets of the row that its machine had: no line does that. */
    private boolean inGame() {
        int shown = 0;
        for (boolean without : unread) {
            shown += without ? 1 : 0;
        }
        return shown >= SHOWN;
    }

    /** True if the usual answer comes nearer to a hold than to the floor: the longest of many then hold by themselves. */
    private boolean jitterHolds() {
        return 2.0D * line.meanExcess > InboundHolds.INBOUND_EXCESS_MS * MS;
    }

    /**
     * True if one lost packet per hold explains a row of steady ones. TCP sends it again a round trip after a later one
     * was written, at once or a tick later, so every loss holds for about the same time and then lets everything go at
     * once. The resend took the line's round trip (at least the floor, usually {@link LagLine#usualExcess} more), and its
     * answer came as late as this player's usually do. Where too little follows the lost one, it waits for its timeout.
     */
    private boolean lostPackets(long floor) {
        return 2 * atOnce() > ROW && resent(mean(), floor);
    }

    /** True if a hold as long as {@code held} may be one lost packet's: sent again a round trip or a timeout later. */
    private boolean resent(long held, long floor) {
        long late = floor + Math.round(2.0D * line.usualExcess) + TICK_NANOS;
        return held >= line.resendLeast && held <= late + RESEND_SLACK_MS * MS
                || held >= TIMEOUT_MS * MS - TICK_NANOS / 2 && held <= late + TIMEOUT_MS * MS;
    }

    /** How many of the row let everything go at once. */
    private int atOnce() {
        int atOnce = 0;
        for (long held : span) {
            atOnce += held <= AT_ONCE_MS * MS ? 1 : 0;
        }
        return atOnce;
    }

    private long mean() {
        long sum = 0;
        for (long held : excess) {
            sum += held;
        }
        return sum / ROW;
    }
}
