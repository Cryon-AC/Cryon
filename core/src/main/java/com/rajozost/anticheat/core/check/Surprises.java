package com.rajozost.anticheat.core.check;

import java.util.Arrays;

/**
 * A client is dealt something that looks right to its player and wrong to a program, at a moment drawn anew each time:
 * uniformly from {@link #SPAN} ticks. Whoever answers it soon, time after time, sees it. Two things speak against the
 * player, and a report needs {@link Evidence#FIRST} of both:
 *
 * <ul>
 *   <li><b>It answers.</b> What a hand does cannot depend on a moment it knows nothing of: however it plays, its next action
 *       comes in a given tick after the deal one time in {@link #SPAN} at most. The ticks a program takes are learned from its
 *       answers so far, before the next one is looked at. Nothing is assumed about hands, only that they cannot see it: on
 *       average one needs a million deals. A program with a fixed delay is known after seven.</li>
 *   <li><b>No player it is told to answers like that.</b> A mod may tell its player what only a program sees (a warning
 *       while the off hand holds no totem). That hand still needs more than {@value #FAST_MS} ms, never takes the same number
 *       of ticks each time, and misses one in five. Fewer than one player in a hundred has such a mod and goes by it, so this
 *       starts at ln 100.</li>
 * </ul>
 *
 * <p>Not thread-safe; no allocation but for the report.
 */
public final class Surprises {

    /** The deal comes this many ticks after the client was ready for it, at most; every one as likely. */
    public static final int SPAN = 20;
    /** An answer comes less than so many ticks after the deal, or not at all. */
    public static final int LONGEST = 21;
    /** Instead of the ticks: it acted before there was anything to answer, and it did not act. */
    public static final int EARLY = -1;
    public static final int NEVER = -2;

    /** How often a program answers in time, does nothing, and acts for reasons of its own. */
    private static final double ANSWERS = 0.95D;
    private static final double MISSES = Math.log(0.03D);
    private static final double ASTRAY = Math.log(0.02D);
    /** What is known of its delays before the first answer: every one alike, worth so many answers. */
    private static final double PRIOR = 1.0D;

    /** Sooner than any hand that is told, and how often its key comes then by chance. */
    private static final int FAST_TICKS = 3;
    static final long FAST_MS = 140L;
    private static final double CHANCE = (double) FAST_TICKS / SPAN;
    /** In time for a hand that is told in a fight: up to so many ticks, and how often it is. */
    private static final int TOLD_TICKS = 14;
    private static final double TOLD = 0.75D;
    /** ... and in the same tick after the deal as most times before. */
    private static final double TOLD_SAME = TOLD * 0.65D;
    private static final double STEADY = 0.97D;
    private static final double FEW = Math.log(100D);
    private static final int FAST = 0;
    private static final int SAME = 1;
    private static final int SURE = 2;

    private final Evidence sees = new Evidence(1);
    private final Evidence told = new Evidence(3);
    /** Answers by their ticks, since nothing spoke for a program. */
    private final int[] ticks = new int[LONGEST];
    private int answers;
    private int deals;
    private int usual;
    private long all;

    /** How many ticks until the next deal, from something no player can know. */
    public static int draw(long random) {
        return (int) ((random * 0x9E3779B97F4A7C15L >>> 1) % SPAN);
    }

    /**
     * A deal is over: answered after so many ticks and nanoseconds, or {@link #EARLY}, or {@link #NEVER}; as {@link
     * Evidence#settle()}.
     */
    public int deal(int after, long nanos) {
        all++;
        deals++;
        double says = after == EARLY ? ASTRAY : after < 0 || after >= LONGEST ? MISSES
                : Math.log(SPAN * ANSWERS * (ticks[after] + PRIOR / LONGEST) / (answers + PRIOR));
        if (after != EARLY) {
            told(after, nanos);
        }
        if (after >= 0 && after < LONGEST) {
            answers++;
            usual = ++ticks[after] >= ticks[usual] ? after : usual;
        }
        if (!sees.add(0, says) && after < 0) {
            Arrays.fill(ticks, 0);
            answers = 0;
            deals = 0;
        }
        return sees.settle(evidence());
    }

    private void told(int after, long nanos) {
        boolean fast = after >= 0 && after < FAST_TICKS && nanos <= FAST_MS * 1_000_000L;
        told.add(FAST, odds(fast, CHANCE));
        told.add(SURE, odds(after >= 0 && after < TOLD_TICKS, TOLD));
        if (answers > 0) {
            told.add(SAME, odds(after == usual, TOLD_SAME));
        }
    }

    private static double odds(boolean does, double hand) {
        return does ? Math.log(STEADY / hand) : Math.log((1D - STEADY) / (1D - hand));
    }

    /** Whether more deals can still tell: something speaks for a program, and it is not yet certain. */
    public boolean undecided() {
        return answers > 0 && evidence() < Evidence.FIRST + 2D * Evidence.NEXT;
    }

    /** The weaker of the two: reported from {@link Evidence#FIRST} on. */
    public double evidence() {
        return Math.min(sees.value(), FEW + told.value());
    }

    /** {@code 12 of 13 times, mostly 3 ticks later}. */
    public String counts() {
        return answers + " of " + deals + " times, mostly " + usual + " ticks later";
    }

    /** Deals so far. */
    public long deals() {
        return all;
    }
}
