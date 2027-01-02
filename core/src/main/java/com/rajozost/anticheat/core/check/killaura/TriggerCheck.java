package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.Clicks;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * TriggerBotA (triggerbot): a player who only clicks when the crosshair is on somebody. See
 * {@code docs/checks/triggerbot.md}.
 * <ul>
 *   <li>The last {@link #WINDOW} left clicks made next to a player all hit, some of them while the crosshair was off
 *   every player, which it left at least {@code margin} times in that span (an aura).</li>
 *   <li>The crosshair kept slipping off while the player was clicking, and not one click came beside the target
 *   ({@link QuietSlips}: a triggerbot, also one that misses on purpose: its misses are swings still on target).</li>
 * </ul>
 *
 * <p>A miss is exact: the client sends an attack with its swing only when its own mouse-over is a player, and a click
 * on a block is a miss too. The crosshair's state is the mouse-over at the start of a tick, where that tick's clicks
 * look: from the eye at the end of the tick before, against every candidate box then, with this tick's pitch and either
 * yaw, from every eye height the pose allows and as far as the client may have moved without saying so. All of them
 * count for "on", so off is off for every client.
 *
 * <p>A time off the crosshair counts only while the player was clicking ({@link #settle}): who stops, looks around and
 * starts again on the target paused. Not judged: a span that may hold ticks without a flying packet, whose clicks may
 * have come from any of them. O(players in range) per tick, no allocation.
 */
final class TriggerCheck {

    static final int WINDOW = 50;
    /** Longest span of the window in ticks (20 s); older clicks belong to another fight. */
    static final int MAX_SPAN_TICKS = 400;
    /** Fewest ticks in the window with a player next to the eye but not under the crosshair. */
    static final int MIN_OFF_TICKS = 5;
    /** Clicks between two failures. */
    static final int FAIL_EVERY = 10;
    /** Longest pause in ticks between the last click and the crosshair leaving, and between its return and the next. */
    static final int GAP = 3;

    /** Running totals, or what they were when a click was made. */
    private static final class Totals {
        long tick;
        /** Times off the crosshair that count, and their ticks. */
        long exits;
        long offTicks;
        /** Clicks next to a player that hit nothing, and those made while the crosshair was off every player. */
        long misses;
        long offClicks;
    }

    private final SubCheck check;
    private final Crosshair crosshair;

    private final Totals total = new Totals();
    /** The totals just before each of the last clicks next to a player. */
    private final Totals[] before = new Totals[WINDOW];
    private final QuietSlips quiet = new QuietSlips();
    private long clicks;
    private long nextFail;
    private long lastClick = Long.MIN_VALUE / 2;

    /** {@link #mayMeet}. */
    private boolean mayMeet = true;

    // Crosshair state at the end of the previous tick.
    private boolean prevKnown;
    private boolean prevNear;
    /** ... or within a block of it. */
    private boolean prevAbout;
    private boolean prevOn;
    /** The span off the crosshair since it last left a player: none, off, counted and off, back but no click yet. */
    private int span;
    private long spanOff;
    private long spanBack;
    private boolean spanClicking;
    private static final int NONE = 0;
    private static final int OFF = 1;
    private static final int COUNTED = 2;
    private static final int BACK = 3;

    /** {@code crosshair}: scanned here at the end of every tick it can be. */
    TriggerCheck(SubCheck check, Crosshair crosshair) {
        this.check = check;
        this.crosshair = crosshair;
        for (int i = 0; i < WINDOW; i++) {
            before[i] = new Totals();
        }
    }

    /**
     * {@code oneTick}: the span was one tick; {@code blockClick}: it had a C07 START, the attack key on a block;
     * {@code rightClick}: it had a C08; {@code mobHits}: its attacks on anything but a player.
     */
    void onTick(AimTick t, boolean oneTick, boolean blockClick, boolean rightClick, int mobHits) {
        total.tick++;
        mayMeet = true;
        if (!t.usable || !oneTick || !crosshair.knowsEyes()) {
            prevKnown = false;
            prevOn = false;
            span = NONE;
            quiet.unknown();
            return;
        }
        if (prevKnown) {
            float before = crosshair.scannedYaw();
            boolean on = prevNear && (crosshair.overflowed() || crosshair.on(before, t.pitch)
                    || crosshair.on(t.yaw, t.pitch) || crosshair.onWithItem(before, t.pitch));
            mayMeet = on;
            track(total.tick - 1, on);
            follow(t, on);
            if (prevAbout) {
                clicks(t.player, blockClick, !on, mobHits);
            }
            if (rightClick) {
                quiet.onRightClick();
            }
        }
        crosshair.scan(t);
        prevKnown = true;
        prevNear = crosshair.nearSomebody();
        prevAbout = crosshair.nearSomebody(QuietSlips.BESIDE);
    }

    /** Tells {@link QuietSlips} where the crosshair is: on a player, just beside one or elsewhere. */
    private void follow(AimTick t, boolean on) {
        if (!prevAbout) {
            quiet.unknown();
            return;
        }
        boolean beside = on;
        if (!on) {
            crosshair.grow(QuietSlips.BESIDE);
            beside = crosshair.on(crosshair.scannedYaw(), t.pitch) || crosshair.on(t.yaw, t.pitch);
        }
        quiet.onTick(total.tick, on, beside, t.player.hand().heldSlot(),
                Protocols.newerThan18(t.player.protocol()));
    }

    /** A click that hit a mob says nothing about players: it is left out, and so is the span off them it came in. */
    private void clicks(PlayerContext player, boolean blockClick, boolean off, int mobHits) {
        Clicks made = player.clicks();
        int c = Math.max(0, made.clicksThisTick() - mobHits);
        if (mobHits > 0) {
            span = NONE;
            quiet.drop();
        }
        if (prevNear && (c > 0 || blockClick)) {
            settle();
        }
        int hits = Math.min(c, made.attacksThisTick() - mobHits);
        for (int k = 0; k < c; k++) {
            click(player, k >= hits, off);
        }
        if (blockClick && c == hits) {
            // Its swing was not counted.
            click(player, true, off);
        }
    }

    /**
     * Follows the span off the crosshair with the state of tick {@code t}: a player next to the eye but under no
     * interpretation of the crosshair opens or extends it.
     */
    private void track(long t, boolean on) {
        if (prevNear && !on) {
            if (prevOn) {
                // Left the crosshair: evidence only while the player was clicking.
                span = OFF;
                spanClicking = t - lastClick <= GAP;
                spanOff = 0;
            }
            if (span == OFF) {
                spanOff++;
            } else if (span == COUNTED) {
                total.offTicks++;
            } else {
                span = NONE;
            }
        } else if (on && span == OFF) {
            span = BACK;
            spanBack = t;
        } else if (span != BACK || !on) {
            span = NONE;
        }
        prevOn = on;
    }

    /**
     * A click next to a player decides the open span: a click while the crosshair is off (the player kept clicking),
     * or within {@link #GAP} ticks after it came back, makes it an exit; a later click is a pause, not evidence.
     */
    private void settle() {
        if (span == OFF || span == BACK && spanClicking && total.tick - 1 - spanBack <= GAP) {
            total.exits++;
            total.offTicks += spanOff;
        }
        span = span == OFF || span == COUNTED ? COUNTED : NONE;
        lastClick = total.tick;
    }

    private void click(PlayerContext player, boolean miss, boolean off) {
        quiet.onClick(total.tick, !miss, off);
        if (quiet.settle() > 0) {
            check.fail(player, 1.0D, quiet.toString());
        }
        if (!prevNear) {
            return;
        }
        Totals now = before[(int) (clicks % WINDOW)];
        now.tick = total.tick;
        now.exits = total.exits;
        now.offTicks = total.offTicks;
        now.misses = total.misses;
        now.offClicks = total.offClicks;
        total.misses += miss ? 1L : 0L;
        total.offClicks += off ? 1L : 0L;
        clicks++;
        if (clicks < WINDOW) {
            return;
        }
        check.judged++;
        Totals since = before[(int) (clicks % WINDOW)];
        if (allHit(since)) {
            if (clicks >= nextFail) {
                nextFail = clicks + FAIL_EVERY;
                check.fail(player, 1.0D, hits(since));
            }
        } else if (quiet.evidence() == 0.0D) {
            check.pass();
        }
    }

    /** First rule, on the clicks since {@code s}. */
    private boolean allHit(Totals s) {
        return total.misses == s.misses && total.offClicks != s.offClicks && leftOften(s)
                && total.tick - s.tick <= MAX_SPAN_TICKS;
    }

    private String hits(Totals s) {
        long offHits = total.offClicks - s.offClicks;
        return String.format("%d clicks next to a player in %.1f s all hit, while the crosshair left it %d times"
                + " (%d ticks off, %d hit%s while off)", WINDOW, Math.max(1L, total.tick - s.tick) / 20.0D,
                total.exits - s.exits, total.offTicks - s.offTicks, offHits, offHits == 1L ? "" : "s");
    }

    private boolean leftOften(Totals s) {
        return total.exits - s.exits >= check.settings().margin && total.offTicks - s.offTicks >= MIN_OFF_TICKS;
    }

    /** The clicks of this tick may have been on a player within reach; so may those of a tick that is not judged. */
    boolean mayMeet() {
        return mayMeet;
    }

    /** What the edges say against a hand, in the units of {@link com.rajozost.anticheat.core.check.Evidence}. */
    double evidence() {
        return quiet.evidence();
    }
}
