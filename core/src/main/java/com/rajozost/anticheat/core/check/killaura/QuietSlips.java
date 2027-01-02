package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.Evidence;

/**
 * TriggerBotA on a bot that only clicks on a player: how seldom the hand clicks beside its target, where a hand cannot help it.
 *
 * <p>A slip is a time the crosshair was just off a player in the middle of its clicks: the last one hit at most {@value
 * #GAP} ticks before, and it was never more than {@link #BESIDE} blocks from the player. For {@value #REACTION} ticks the
 * hand cannot have seen that, and clicks on. How often a hand of this rhythm leaves so long a gap after so long a wait is
 * counted in the last {@value #KEPT} times it was on a player after a hit, until its next click or until something else
 * ended that wait (Kaplan and Meier's estimate): counted in the finished ones alone, a hand that waits for its weapon to
 * charge has the rhythm of its few double clicks. It may also have stopped for a reason of its own: seldom when it hits
 * again right after the slip ({@link #PAUSES}), often when it does not ({@link #STOPS}), and the longer it has made no click,
 * the more often that is why. A hand that then turns away from its opponent nearly always had: that slip says nothing.
 *
 * <p>The ticks of a slip are judged together, and the last two and the last one on their own as well ({@link #FROM}): what
 * came before only says how long the hand has waited. Not so for a client whose weapons charge: its hand times every hit,
 * and foresees by then that its opponent will be out of the crosshair.
 *
 * <p>Each is a likelihood ratio of a bot to such a hand, so {@link Evidence} says when a hand is ruled out, and a click of
 * the player's own beside its target does not wipe out all the bot has shown. No allocation; a slip reads the kept waits at
 * most {@value #LONGEST} times.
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
    /** Waits for a click kept, and as many that ended with it as say something. */
    private static final int KEPT = 100;
    private static final int ENOUGH = 25;
    /** Slowest hand judged: this many ticks on a player for every click (4 clicks a second). */
    private static final double SLOWEST = 5.0D;
    /** The ticks of a slip that are judged, each kind from this one on. */
    private static final int[] FROM = {1, 3, REACTION};
    /**
     * How often a hand stops by itself after a click, whatever its rhythm, for each of them: more than any measured
     * (docs/checks/killaura.md). In the last tick half of the quickest hands may have seen it already.
     */
    private static final double[] PAUSES = {0.15D, 0.2D, 0.6D};
    private static final double[] STOPS = {0.6D, 0.6D, 0.85D};
    /** {@link #PAUSES} of a hand whose weapon charges. */
    private static final double TIMED = 0.25D;
    /** How often a bot makes no click there. */
    private static final double BOT = 0.98D;
    /** Longest wait a slip asks about, from the last click before it. */
    private static final int LONGEST = GAP + REACTION;

    private final Evidence evidence = new Evidence(FROM.length);
    /** Ticks from a hit to the next click, or minus the ticks it was seen to make none. */
    private final int[] waits = new int[KEPT];
    private int waitCount;
    private int clicked;
    private int ticks;

    private long lastClick = Long.MIN_VALUE / 2;
    private boolean lastHit;
    private boolean wasOn;
    /** Since the last click, a hit, the crosshair was always on a player, and the right hand did nothing. */
    private boolean waiting;
    /** The last tick told of. */
    private long seen;
    private boolean busy;
    private int slot = -1;
    private boolean charges;

    /** The open slip: ticks off the player, 0 for none, and ticks on it again since. */
    private int off;
    private int back;
    /** Ticks from the last click to it, and the ticks of it with a click beside the player: bit 0 is the first. */
    private int waited;
    private int beside;

    /** How often a hand makes no click for so many ticks: filled for the slip that is judged. */
    private final double[] silent = new double[LONGEST + 1];
    private boolean said;
    private final int[] quiet = new int[FROM.length];
    private final int[] loud = new int[FROM.length];

    /**
     * The crosshair when {@code tick} began: on a player, or on none but {@code near} one. Before the tick's clicks.
     * {@code charges}: this client's weapons do (1.9+).
     */
    void onTick(long tick, boolean on, boolean near, int heldSlot, boolean charges) {
        this.charges = charges;
        busy |= heldSlot != slot;
        slot = heldSlot;
        seen = tick;
        if (!on || busy || tick - lastClick > BREAK) {
            stops(tick - 1L);
        }
        if (on) {
            if (off > 0 && ++back > GAP + 1) {
                ends();
            }
        } else if (!near) {
            // Elsewhere: a hand that turns away stops first.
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
        wasOn = on;
    }

    /** No hit came soon after the slip. */
    private void ends() {
        judge(false);
        close();
    }

    private void close() {
        off = 0;
        back = 0;
        beside = 0;
    }

    /** The crosshair went elsewhere, or a click of this tick was not at a player. */
    void drop() {
        close();
        stops(seen - 1L);
    }

    /** As {@link #drop}, with nothing known about the crosshair at the start of this tick. */
    void unknown() {
        stops(seen);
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
            beside |= off > 0 ? 1 << (off - 1) : 0;
        } else {
            if (waiting && tick > lastClick) {
                keep((int) (tick - lastClick), 1);
            }
            if (!busy && off > 0) {
                judge(hit);
            }
            close();
        }
        waiting = hit && !miss;
        busy = false;
        lastClick = tick;
        lastHit = hit;
    }

    /** It waited for a click until the end of tick {@code last}, and then no longer on a player. */
    private void stops(long last) {
        if (waiting) {
            keep((int) (lastClick - last), 0);
            waiting = false;
        }
    }

    /** {@code clicks}: 1 for a wait that ended with a click, 0 for one ended by something else. */
    private void keep(int wait, int clicks) {
        int i = waitCount % KEPT;
        ticks += Math.abs(wait) - Math.abs(waits[i]);
        clicked += clicks - (waits[i] > 0 ? 1 : 0);
        waits[i] = wait;
        // Stays in range: only its remainder and how many there are count.
        waitCount = waitCount + 1 < 2 * KEPT ? waitCount + 1 : KEPT;
    }

    /** The slip is over; {@code again}: with a hit right after it. After a long one the fight was over. */
    private void judge(boolean again) {
        if (off > BREAK || clicked < ENOUGH || ticks > SLOWEST * clicked) {
            return;
        }
        rhythm();
        int clicks = again ? beside : beside & (1 << REACTION) - 1;
        for (int kind = 0; kind < (charges ? 1 : FROM.length); kind++) {
            if (Math.min(off, REACTION) >= FROM[kind]) {
                judge(kind, again, clicks);
            }
        }
    }

    private void judge(int kind, boolean again, int clicks) {
        int from = FROM[kind] - 1;
        // The last click before the ticks judged: in the slip, or the hit before it.
        int last = Integer.SIZE - Integer.numberOfLeadingZeros(clicks & (1 << from) - 1);
        int wait = last > 0 ? from - last : waited - 1 + from;
        double own = !again ? STOPS[kind] : charges ? TIMED : PAUSES[kind];
        own /= own + (1.0D - own) * silent[wait];
        double hand = own + (1.0D - own) * silent[wait + Math.min(off, REACTION) - from] / silent[wait];
        if (hand >= BOT) {
            return;
        }
        boolean none = clicks >> from == 0;
        quiet[kind] += none ? 1 : 0;
        loud[kind] += none ? 0 : 1;
        if (!evidence.add(kind, none ? Math.log(BOT / hand) : Math.log((1.0D - BOT) / (1.0D - hand)))) {
            quiet[kind] = 0;
            loud[kind] = 0;
        }
        said = true;
    }

    /** Fills {@link #silent} from the kept waits. */
    private void rhythm() {
        silent[0] = 1.0D;
        for (int tick = 1; tick <= LONGEST; tick++) {
            int still = 1;
            int now = 0;
            for (int wait : waits) {
                still += Math.abs(wait) >= tick ? 1 : 0;
                now += wait == tick ? 1 : 0;
            }
            silent[tick] = silent[tick - 1] * (still - now) / still;
        }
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
        int kind = evidence.strongest();
        return String.format("the crosshair slipped off a player %d times while clicking, and only %d times a click came"
                + " beside it%s", quiet[kind] + loud[kind], loud[kind],
                kind == 0 ? "" : " " + (FROM[kind] - 1) * 50 + " ms or more later");
    }
}
