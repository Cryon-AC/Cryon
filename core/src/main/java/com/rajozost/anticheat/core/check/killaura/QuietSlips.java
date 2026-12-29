package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * KillAuraI on a bot that only clicks on a player: how seldom the hand clicks beside its target, where a hand cannot help it.
 *
 * <p>A slip is a time the crosshair was just off a player in the middle of its clicks: the last one hit at most {@value
 * #GAP} ticks before, and it was never more than {@link #BESIDE} blocks from the player. For {@value #REACTION} ticks the
 * hand cannot have seen that, and clicks on. How often a hand of this rhythm leaves so long a gap after so long a wait is
 * counted in its last {@value #KEPT} gaps between two clicks on a player. It may also have stopped for a reason of its own:
 * seldom when it hits again right after the slip ({@link #PAUSES}), often when it does not ({@link #STOPS}).
 *
 * <p>Each slip is a likelihood ratio of a bot to such a hand, so {@link Evidence} says when a hand is ruled out, and a click
 * of the player's own beside its target does not wipe out all the bot has shown. No allocation; a slip reads the kept gaps
 * once.
 */
final class QuietSlips {

    /** A hand sees its crosshair off after so many ticks. */
    private static final int REACTION = 4;
    /** Longest pause in ticks between the last click and the crosshair leaving, and between its return and the next hit. */
    private static final int GAP = 3;
    /** Longest time between two clicks that still belong to one rhythm, and off the player with the hand still at it. */
    private static final int BREAK = 20;
    /** How far from a player's box, in blocks, a crosshair still follows it. */
    static final double BESIDE = 1.0D;
    /** Gaps between clicks kept, and as many as say something. */
    private static final int KEPT = 50;
    private static final int ENOUGH = 25;
    /** Slowest hand judged: this many ticks between two clicks (4 clicks a second). */
    private static final double SLOWEST = 5.0D;
    /** How often a hand makes no click by itself, whatever its rhythm: more than any measured (docs/checks/killaura.md). */
    private static final double PAUSES = 0.25D;
    private static final double STOPS = 0.6D;
    /** How often a bot makes no click there. */
    private static final double BOT = 0.98D;

    private final Evidence evidence = new Evidence(1);
    private final int[] gaps = new int[KEPT];
    private int gapCount;
    private int gapSum;

    private long lastClick = Long.MIN_VALUE / 2;
    private boolean lastHit;
    private boolean wasOn;
    /** Since the last click the crosshair was always on a player, and the right hand did nothing. */
    private boolean steady;
    private boolean busy;
    private int slot = -1;

    /** The open slip: ticks off the player, 0 for none, and ticks on it again since. */
    private int off;
    private int back;
    /** Ticks from the last click to it, a click beside the player in it, and one before the hand could see it. */
    private int waited;
    private boolean beside;
    private boolean late;

    private boolean said;
    private int quiet;
    private int loud;

    /**
     * The crosshair when {@code tick} began: on a player, or on none but {@code near} one. Before the tick's clicks.
     */
    void onTick(long tick, boolean on, boolean near, int heldSlot) {
        busy |= heldSlot != slot;
        slot = heldSlot;
        if (on) {
            if (off > 0 && ++back > GAP + 1) {
                ends();
            }
        } else if (!near) {
            // Elsewhere: a hand that turns away stops first.
            if (off >= REACTION) {
                ends();
            }
            drop();
        } else {
            if (back > 0) {
                ends();
            }
            if (off > 0) {
                off = Math.min(off, BREAK) + 1;
            } else if (wasOn && lastHit && !busy && tick - 1L - lastClick <= GAP) {
                off = 1;
                waited = (int) (tick - lastClick);
            }
        }
        steady &= on;
        wasOn = on;
    }

    /** No hit came soon after the slip. */
    private void ends() {
        judge(STOPS, !late);
        close();
    }

    private void close() {
        off = 0;
        back = 0;
        beside = false;
        late = false;
    }

    /** The crosshair went elsewhere, or a click was not at a player. */
    void drop() {
        close();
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
        close();
    }

    /** A click next to a player; {@code miss}: with the crosshair on none. */
    void onClick(long tick, boolean hit, boolean miss) {
        if (miss) {
            beside |= off > 0;
            late |= off > 0 && off <= REACTION;
        } else {
            if (!busy && steady && lastHit && tick > lastClick && tick - lastClick <= BREAK) {
                keep((int) (tick - lastClick));
            }
            if (!busy && off > 0) {
                if (hit && off <= BREAK) {
                    judge(PAUSES, !beside);
                } else {
                    judge(STOPS, !late);
                }
            }
            close();
        }
        steady = !miss;
        busy = false;
        lastClick = tick;
        lastHit = hit;
    }

    private void keep(int gap) {
        int i = gapCount % KEPT;
        gapSum += gap - gaps[i];
        gaps[i] = gap;
        // Stays in range: only its remainder and how many there are count.
        gapCount = gapCount + 1 < 2 * KEPT ? gapCount + 1 : KEPT;
    }

    /** The slip is over; {@code none}: no click came in it. A hand makes none by itself with {@code own}. */
    private void judge(double own, boolean none) {
        int kept = Math.min(gapCount, KEPT);
        if (kept < ENOUGH || gapSum > SLOWEST * kept) {
            return;
        }
        double hand = own + (1.0D - own) * rhythm(kept);
        if (hand >= BOT) {
            return;
        }
        quiet += none ? 1 : 0;
        loud += none ? 0 : 1;
        if (!evidence.add(0, none ? Math.log(BOT / hand) : Math.log((1.0D - BOT) / (1.0D - hand)))) {
            quiet = 0;
            loud = 0;
        }
        said = true;
    }

    /** The share of the kept gaps as long as the wait before the slip that go on until the hand can see it, or it ends. */
    private double rhythm(int kept) {
        int waiting = 1;
        int silent = 1;
        int until = waited + Math.min(off, REACTION);
        for (int i = 0; i < kept; i++) {
            waiting += gaps[i] >= waited ? 1 : 0;
            silent += gaps[i] >= until ? 1 : 0;
        }
        return (double) silent / waiting;
    }

    /** After a click: as {@link Evidence#settle()}. */
    int settle() {
        boolean now = said;
        said = false;
        return now ? evidence.settle() : 0;
    }

    /** The evidence against a hand. */
    double evidence() {
        return evidence.value();
    }

    @Override
    public String toString() {
        return String.format("the crosshair slipped off a player %d times while clicking, and only %d times a click came"
                + " beside it", quiet + loud, loud);
    }
}
