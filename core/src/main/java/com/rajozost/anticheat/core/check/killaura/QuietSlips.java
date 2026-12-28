package com.rajozost.anticheat.core.check.killaura;

/**
 * KillAuraI on a bot that only clicks on a player: how unlikely it is that a hand made no click beside its target since
 * the last one it made there.
 *
 * <p>A slip is a time the crosshair was just off a player in the middle of clicking: the last click hit at most {@link
 * #GAP} ticks before, the next came at most as many after it was back, and it was never more than {@link #BESIDE} blocks
 * from the player. A hand clicks on for its first {@link #REACTION} ticks, before it can react: how often it leaves so
 * long a gap after so long a wait is counted in its last {@link #KEPT} gaps between two clicks on a player. After that it
 * may have stopped, so the rest says nothing. The odds of slips in a row multiply, and one click beside a player starts
 * over. No allocation; a click after a slip reads the kept gaps once.
 */
final class QuietSlips {

    /** A failure at odds of e^10, 1 in 22,000. */
    static final double ODDS = 10.0D;
    /** The next one, which confirms, only when new slips make them e^3 longer: 1 in 440,000. */
    static final double AGAIN = 3.0D;
    /** The most one slip counts, e^2: a hand may have stopped for another reason. */
    static final double MOST = 2.0D;
    /** The ticks in which a hand cannot have reacted to a slip yet. */
    static final int REACTION = 4;
    /** Longest pause in ticks between the last click and the crosshair leaving, and between its return and the next. */
    static final int GAP = 3;
    /** Longest time between two clicks; after more the hand took a break. */
    static final int BREAK = 20;
    /** How far from a player's box, in blocks, a crosshair still follows it. */
    static final double BESIDE = 1.0D;
    /** Gaps between clicks kept. */
    static final int KEPT = 50;
    /** Slowest hand judged: its kept gaps are this many ticks together (4 clicks a second). */
    static final int SLOWEST = 250;
    /** The oldest gap kept is of the last five minutes. */
    static final int MAX_AGE = 6000;

    private static final long NONE = -1L;

    private final int[] gaps = new int[KEPT];
    private final long[] gapAt = new long[KEPT];
    private int gapCount;
    private int gapSum;

    private long lastClick = Long.MIN_VALUE / 2;
    private boolean lastHit;
    private boolean wasOn;
    /** Since the last click the crosshair was always on a player, and the right hand did nothing. */
    private boolean steady;
    private boolean busy;
    private int slot = -1;
    /** The slip since the last click: the tick it began and the tick the crosshair was back, or {@link #NONE}. */
    private long left = NONE;
    private long back = NONE;

    private double odds;
    private int slips;
    private double next = ODDS;

    /** The crosshair when {@code tick} began: on a player, or on none. Before the tick's clicks. */
    void onTick(long tick, boolean on, int heldSlot) {
        busy |= heldSlot != slot;
        slot = heldSlot;
        if (on) {
            back = left != NONE && back == NONE ? tick : back;
        } else if (wasOn) {
            left = lastHit && tick - 1L - lastClick <= GAP ? tick : NONE;
            back = NONE;
        }
        steady &= on;
        wasOn = on;
    }

    /** The crosshair is off, and so far it may be a slip. */
    boolean open() {
        return left != NONE && back == NONE;
    }

    /** It is no slip: the crosshair went elsewhere, or a click was not at a player. */
    void drop() {
        left = NONE;
        back = NONE;
        steady = false;
    }

    /** As {@link #drop}, with nothing known about the crosshair at the start of this tick. */
    void unknown() {
        drop();
        wasOn = false;
    }

    /**
     * A right click, after its tick's left clicks as in the client: while a sword blocks it drops the clicks, and any
     * other use keeps the hand busy.
     */
    void onRightClick() {
        busy = true;
    }

    /** A click next to a player; {@code off}: with the crosshair on none. */
    void onClick(long tick, boolean hit, boolean off) {
        if (off) {
            odds = 0.0D;
            slips = 0;
            next = ODDS;
        } else if (!busy && tick - lastClick <= BREAK) {
            if (steady && lastHit && tick > lastClick) {
                keep((int) (tick - lastClick), tick);
            } else if (back != NONE && tick - back <= GAP && gapCount >= KEPT && gapSum <= SLOWEST
                    && tick - gapAt[gapCount % KEPT] <= MAX_AGE) {
                odds += Math.min(MOST, odds((int) (left - lastClick), (int) (Math.min(back, left + REACTION) - lastClick)));
                slips++;
            }
        }
        left = NONE;
        back = NONE;
        steady = !off;
        busy = false;
        lastClick = tick;
        lastHit = hit;
    }

    private void keep(int gap, long tick) {
        int i = gapCount % KEPT;
        gapSum += gap - gaps[i];
        gaps[i] = gap;
        gapAt[i] = tick;
        // Stays in range: only its remainder and "at least KEPT" are read.
        gapCount = gapCount + 1 < 2 * KEPT ? gapCount + 1 : KEPT;
    }

    /** Minus the logarithm of the share of the gaps of {@code from} ticks or more that last {@code to} or more. */
    private double odds(int from, int to) {
        int waited = 1;
        int quiet = 1;
        for (int gap : gaps) {
            waited += gap >= from ? 1 : 0;
            quiet += gap >= to ? 1 : 0;
        }
        return Math.log((double) waited / quiet);
    }

    /** Whether this click fails; the next failure needs new slips. */
    boolean fails(double margin) {
        if (odds < next || slips < margin) {
            return false;
        }
        next = odds + AGAIN;
        return true;
    }

    /** Nothing held against the player. */
    boolean calm() {
        return odds < ODDS;
    }

    /** The odds against a hand, as a logarithm (research). */
    double odds() {
        return odds;
    }

    @Override
    public String toString() {
        return String.format("the crosshair slipped off a player %d times while clicking, and no click came beside it"
                + " (1 in %.0f for a hand with this rhythm)", slips, Math.exp(odds));
    }
}
