package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.util.Chance;

/**
 * VelocityI's evidence: in how many of the last {@link #WINDOW} knockback ticks the player jumped, against the ticks
 * right beside them. A hand can only anticipate the hit, and misses the tick about as often as it finds it; a module
 * adds a spike in exactly that tick. The longer a knockback tick had for the keys against those beside it ({@link
 * InputTime}), the more often a hand finds it ({@link #ease}). Fixed arrays, no allocation.
 * <ul>
 * <li>By positions (every client up to 1.21.1): exact jumps from standing, against the tick before the knockback. A
 * press that comes late finds the player in the air and is not seen.</li>
 * <li>By keys (1.21.2+, {@code KeyInput}): presses of the jump key, against the tick before and the tick after. The
 * tick after comes too soon for a reaction as well, so a press there is anticipation that came late.</li>
 * </ul>
 */
final class JumpTiming {

    /** Placed knockbacks kept. */
    static final int WINDOW = 100;
    /** Knockback ticks, and ticks beside them, that a judgement needs. */
    static final int MIN_TICKS = 20;
    static final int MIN_BESIDE = 10;
    /**
     * By positions: how much more often a human may jump in the knockback tick than in the tick before. A very good
     * jump-resetter (60 % in the tick, 20 % one tick early, 20 % late: {@code JumpTimingTest}) has 3.75; 4 is the
     * smallest whole step above it.
     */
    static final double PEAK = 4.0D;
    /**
     * By keys, where late presses count too: a hand that always aims at the middle of the tick and errs by 25 ms (one
     * standard deviation) has 3.0. Assumed to be the best a player does: hits that come a tick sooner or later than the
     * last one make even that hand's error 35 ms ({@code JumpKeyTimingTest}).
     */
    static final double KEYED_PEAK = 3.0D;
    /** The most time for the keys a judged knockback tick has. Two frames at 25 fps are 80 ms. */
    static final long LONGEST_NANOS = 85_000_000L;
    private static final double TICK_NANOS = 50_000_000.0D;
    private static final byte UNKNOWN = -1;

    private boolean keyed;
    /**
     * Each {@link #UNKNOWN}, 0 (could have jumped, did not) or 1 (jumped): this tick if it is a knockback's, and this
     * tick and the last one as the tick beside a knockback.
     */
    private byte now = UNKNOWN;
    private byte beside = UNKNOWN;
    private byte besideBefore = UNKNOWN;
    /** The time for the keys of this tick, the last one and the {@link #open} knockback's ({@link InputTime}). */
    private long time;
    private long timeBefore;
    private long timeOpen;
    /** The knockback whose next tick is still to come, or -1. */
    private int open = -1;
    private final byte[] before = new byte[WINDOW];
    private final byte[] tick = new byte[WINDOW];
    private final byte[] after = new byte[WINDOW];
    /** The time of those knockback ticks and of the ticks beside them, 0 where they do not count, and their sums. */
    private final long[] tickTime = new long[WINDOW];
    private final long[] besideTime = new long[WINDOW];
    private long tickTimes;
    private long besideTimes;
    private int count;
    private int next;
    private int ticks;
    private int jumps;
    private int besides;
    private int besideJumps;

    /** A client tick by positions: {@link #UNKNOWN} unless it stood on the ground for the two moves before it. */
    void onTick(boolean judged, boolean jumped, long nanos) {
        if (!advance(nanos)) {
            return;
        }
        now = judged ? (byte) (jumped ? 1 : 0) : UNKNOWN;
        beside = now;
    }

    /**
     * A client tick by keys.
     *
     * @param judged   the tick is usable and the jump key was up in the last one
     * @param grounded on the ground before the tick
     * @param landed   on the ground after it
     * @param jumped   the jump key went down in it, or it jumped without the key
     */
    void onKeyedTick(boolean judged, boolean grounded, boolean landed, boolean jumped, long nanos) {
        if (!keyed) {
            clear();
            keyed = true;
        }
        if (!advance(nanos)) {
            return;
        }
        byte seen = (byte) (jumped ? 1 : 0);
        now = judged && grounded ? seen : UNKNOWN;
        beside = judged && (grounded || landed) ? seen : UNKNOWN;
        if (open >= 0) {
            if (judged && enough(time, timeOpen)) {
                after[open] = seen;
                besides++;
                besideJumps += seen;
                besideTime[open] += time;
                besideTimes += time;
            }
            open = -1;
        }
    }

    /**
     * False for a tick after another one of the same frame: it reads no keys, so the first one goes on standing for the
     * frame. A client that skips idle ticks shows such a tick only after a jump: left out just then, the jumps of a hand
     * on slow frames would hide.
     */
    private boolean advance(long nanos) {
        if (nanos < InputTime.SAME_FRAME_NANOS && time > 0L) {
            now = UNKNOWN;
            return false;
        }
        besideBefore = beside;
        timeBefore = time;
        time = nanos;
        return true;
    }

    /**
     * The tick beside a knockback had time enough for its keys to say something. Half the knockback tick's will do (one
     * frame against two, from 20 to 40 fps): at 30 fps every tick before a knockback may be the short one.
     */
    private static boolean enough(long beside, long knockback) {
        return beside >= (knockback >> 3) * 3L;
    }

    /** The knockback came in this tick, certainly. True if it can be judged. */
    boolean onKnockback() {
        if (time > LONGEST_NANOS) {
            now = UNKNOWN;
        }
        if (!enough(timeBefore, time)) {
            besideBefore = UNKNOWN;
        }
        // For a knockback in the next tick this one is no tick without a knockback.
        beside = UNKNOWN;
        if (now < 0 && besideBefore < 0) {
            return false;
        }
        if (count == WINDOW) {
            forget();
        } else {
            count++;
        }
        before[next] = besideBefore;
        tick[next] = now;
        after[next] = UNKNOWN;
        tickTime[next] = now >= 0 ? time : 0L;
        besideTime[next] = besideBefore >= 0 ? timeBefore : 0L;
        tickTimes += tickTime[next];
        besideTimes += besideTime[next];
        if (keyed && now == 0) {
            open = next;
            timeOpen = time;
        }
        next = (next + 1) % WINDOW;
        if (now >= 0) {
            ticks++;
            jumps += now;
        }
        if (besideBefore >= 0) {
            besides++;
            besideJumps += besideBefore;
        }
        return now >= 0 && ticks >= MIN_TICKS && besides >= MIN_BESIDE;
    }

    /** The oldest knockback leaves the window. */
    private void forget() {
        tickTimes -= tickTime[next];
        besideTimes -= besideTime[next];
        if (tick[next] >= 0) {
            ticks--;
            jumps -= tick[next];
        }
        if (before[next] >= 0) {
            besides--;
            besideJumps -= before[next];
        }
        if (after[next] >= 0) {
            besides--;
            besideJumps -= after[next];
        }
    }

    private void clear() {
        count = 0;
        next = 0;
        ticks = 0;
        jumps = 0;
        besides = 0;
        besideJumps = 0;
        tickTimes = 0L;
        besideTimes = 0L;
        open = -1;
        now = UNKNOWN;
        beside = UNKNOWN;
    }

    /** Jumped in this knockback tick. */
    boolean jumpedNow() {
        return now == 1;
    }

    /** The chance (log10) that anticipation explains this many jumps in the knockback ticks. */
    double log10Chance() {
        double tick = (double) tickTimes / ticks;
        double beside = (double) besideTimes / besides;
        double longer = beside > 0.0D ? Math.max(1.0D, tick / beside * ease(0.5D * (tick + beside))) : 1.0D;
        return Chance.log10Binomial(ticks, jumps,
                allowance(besideJumps, besides, (keyed ? KEYED_PEAK : PEAK) * longer));
    }

    /**
     * How many times more often than with the 50 ms of a tick a hand that aims at the knockback finds the {@code nanos}
     * around it instead of those before: with an error of 35 to 50 ms, 1.4 to 1.6 times at 67 ms and 1.7 to 2.0 at 77.
     */
    static double ease(double nanos) {
        double ticks = nanos / TICK_NANOS;
        return Math.max(1.0D, ticks * Math.sqrt(ticks));
    }

    /**
     * The highest jump rate a human's anticipation allows in the knockback tick: the rate beside it (with one jump and
     * one miss added, so that a short count of either is not certainty), raised by two standard errors, times
     * {@code peak}.
     */
    static double allowance(int jumps, int ticks, double peak) {
        double p = (jumps + 1.0D) / (ticks + 2.0D);
        return Math.min(1.0D, peak * (p + 2.0D * Math.sqrt(p * (1.0D - p) / (ticks + 2.0D))));
    }

    /** For the alert (allocates). */
    String detail(double log) {
        return String.format(keyed
                ? "pressed jump in the knockback tick %d of %d times on the ground, in the ticks right before and after "
                        + "%d of %d (1 in 10^%.1f for anticipation)"
                : "jumped in the knockback tick %d of %d times on the ground, in the tick before %d of %d "
                        + "(1 in 10^%.1f for anticipation)", jumps, ticks, besideJumps, besides, -log);
    }
}
