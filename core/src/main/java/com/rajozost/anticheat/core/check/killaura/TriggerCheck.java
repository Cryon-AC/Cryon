package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.Clicks;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.combat.ItemPick;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Consumer;

/**
 * KillAuraI (triggerbot): a player who only clicks when the crosshair is on somebody. See
 * {@code docs/checks/killaura.md}.
 * <ul>
 *   <li>The last {@link #WINDOW} left clicks made next to a player all hit, although the crosshair left every player at
 *   least {@code margin} times in that span. Either some of them hit while it was off (an aura), or none came then
 *   although the window's own click rate puts {@value #MIN_EXPECTED_OFF_CLICKS} there (a triggerbot).</li>
 *   <li>For a bot that injects misses: none of the last {@link #LONG_WINDOW} clicks came while the crosshair was off,
 *   under the same conditions. A hand whose target slips out clicks into the air off it now and then; fake misses are
 *   swings still on target.</li>
 * </ul>
 *
 * <p>A miss is exact: the client sends an attack with its swing only when its own mouse-over is a player, and a click
 * on a block is a miss too. The crosshair's state is the mouse-over at the start of a tick, where that tick's clicks
 * look: from the eye at the end of the tick before, against every candidate box then, with this tick's pitch and either
 * yaw, from every eye height the pose allows. All of them count for "on", so off is off for every client.
 *
 * <p>A time off the crosshair counts only while the player was clicking ({@link #settle}): who stops, looks around and
 * starts again on the target paused. Not judged: a span that may hold ticks without a flying packet, whose clicks may
 * have come from any of them. O(players in range) per tick, no allocation.
 */
final class TriggerCheck implements Consumer<TrackedPlayer> {

    static final int WINDOW = 50;
    static final int LONG_WINDOW = 100;
    /** Longest span of the windows in ticks (20 and 40 s); older clicks belong to another fight. */
    static final int MAX_SPAN_TICKS = 400;
    static final int LONG_MAX_SPAN_TICKS = 800;
    /** Fewest ticks in the window with a player next to the eye but not under the crosshair. */
    static final int MIN_OFF_TICKS = 5;
    /** With none of this many expected there, a hand clicking at that rate (Poisson) does so once in 3,000 windows. */
    static final double MIN_EXPECTED_OFF_CLICKS = 8.0D;
    /** Clicks between two failures. */
    static final int FAIL_EVERY = 10;
    static final double NEAR = 3.0D;
    /** Players farther away than the reach and this (their width, a branch's radius) are not looked at. */
    private static final double SCAN_MARGIN = 3.0D;
    /** Longest pause in ticks between the last click and the crosshair leaving, and between its return and the next. */
    static final int GAP = 3;
    /** Candidate boxes kept from one tick's scan for the next tick's rays; more than this counts as on target. */
    static final int MAX_BOXES = 32;

    /** Running totals, or what they were when a click was made. */
    private static final class Totals {
        long tick;
        /** Times off the crosshair that count, and their ticks. */
        long exits;
        long offTicks;
        /** Clicks next to a player that hit nothing, and those made while the crosshair was off every player. */
        long misses;
        long offClicks;

        void set(Totals o) {
            tick = o.tick;
            exits = o.exits;
            offTicks = o.offTicks;
            misses = o.misses;
            offClicks = o.offClicks;
        }
    }

    private final SubCheck check;

    private final Totals total = new Totals();
    /** The totals just before each of the last clicks next to a player. */
    private final Totals[] before = new Totals[LONG_WINDOW];
    private long clicks;
    private long nextFail;
    private long lastClick = Long.MIN_VALUE / 2;
    /** The totals at the last failure: what it judged is no evidence again. */
    private final Totals judged = new Totals();

    // Crosshair state at the end of the previous tick.
    private boolean prevKnown;
    private boolean prevNear;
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

    // The scan at the end of the previous tick: eyes, look and every candidate box (grown), for the next tick's rays.
    private final Vec3 look = new Vec3();
    private final Aabb grown = new Aabb();
    private final Aabb[] boxes = new Aabb[MAX_BOXES];
    /** Per scanned box: grown by nothing but the release's border, so the item pick's hit point is exact there. */
    private final boolean[] boxExact = new boolean[MAX_BOXES];
    private int boxCount;
    private boolean boxOverflow;
    private final double[] eyes = new double[3];
    private int eyeCount;
    private AimTick scan;
    private double nearest;

    // The client's release: 1.8.9's pick by default.
    private boolean modern;
    private double border = Aabb.COLLISION_BORDER;
    private int formula = LookVector.FORMULA_LEGACY;
    private double skipped;
    private double sneakEye;
    private boolean swimEye;
    private boolean itemPick;
    /** How far the client may hit a player: {@link #NEAR}, more in creative, or what a modern server tells it. */
    private double near = NEAR;
    /** A modern server's scale of the player, times its eye heights; NaN while it is on its way. */
    private double eyeScale = 1.0D;

    TriggerCheck(SubCheck check) {
        this.check = check;
        for (int i = 0; i < MAX_BOXES; i++) {
            boxes[i] = new Aabb();
        }
        for (int i = 0; i < LONG_WINDOW; i++) {
            before[i] = new Totals();
        }
    }

    /**
     * {@code oneTick}: the span was one tick; {@code blockClick}: it had a C07 START, the attack key on a block;
     * {@code mobHits}: its attacks on mobs.
     */
    void onTick(AimTick t, boolean oneTick, boolean blockClick, int mobHits) {
        total.tick++;
        version(t.player);
        if (!t.usable || !oneTick || eyeScale != eyeScale) {
            prevKnown = false;
            prevOn = false;
            span = NONE;
            return;
        }
        if (prevKnown) {
            boolean on = prevNear && (boxOverflow || on(scan.yaw, t.pitch, false) || on(t.yaw, t.pitch, false)
                    || itemPick && on(scan.yaw, t.pitch, true));
            track(total.tick - 1, on);
            if (prevNear) {
                clicks(t.player, blockClick, !on, mobHits);
            }
        }
        scan(t);
        prevKnown = true;
        prevNear = nearest <= near;
    }

    /** A click that hit a mob says nothing about players: it is left out, and so is the span off them it came in. */
    private void clicks(PlayerContext player, boolean blockClick, boolean off, int mobHits) {
        Clicks made = player.clicks();
        int c = Math.max(0, made.clicksThisTick() - mobHits);
        if (mobHits > 0) {
            span = NONE;
        }
        if (c > 0 || blockClick) {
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
        before[(int) (clicks % LONG_WINDOW)].set(total);
        total.misses += miss ? 1L : 0L;
        total.offClicks += off ? 1L : 0L;
        clicks++;
        if (clicks < WINDOW) {
            return;
        }
        Totals since = before[(int) ((clicks - WINDOW) % LONG_WINDOW)];
        if (total.tick - since.tick > MAX_SPAN_TICKS) {
            return;
        }
        check.judged++;
        String detail = allHit(since);
        if (detail == null && clicks >= LONG_WINDOW) {
            detail = noneOff(before[(int) (clicks % LONG_WINDOW)]);
        }
        if (detail == null) {
            check.pass();
        } else if (clicks >= nextFail) {
            nextFail = clicks + FAIL_EVERY;
            judged.set(total);
            check.fail(player, 1.0D, detail);
        }
    }

    /** First rule, on the clicks since {@code s}: the alert, or null. */
    private String allHit(Totals s) {
        long offHits = total.offClicks - Math.max(s.offClicks, judged.offClicks);
        if (total.misses != s.misses || !leftOften(s)
                || offHits == 0L && expected(s, WINDOW) < MIN_EXPECTED_OFF_CLICKS) {
            return null;
        }
        return String.format("%d clicks next to a player in %.1f s all hit, while the crosshair left it %d times"
                + " (%d ticks off, %s)", WINDOW, ticksSince(s) / 20.0D, exits(s), offTicks(s),
                offHits > 0 ? offHits + " hit" + (offHits == 1 ? "" : "s") + " while off"
                : String.format("%.1f clicks expected there, none came", expected(s, WINDOW)));
    }

    /** Second rule, on the clicks since {@code s}: the alert, or null. */
    private String noneOff(Totals s) {
        if (ticksSince(s) > LONG_MAX_SPAN_TICKS || total.offClicks != s.offClicks || !leftOften(s)
                || expected(s, LONG_WINDOW) < MIN_EXPECTED_OFF_CLICKS) {
            return null;
        }
        return String.format("%d clicks next to a player in %.1f s, none while the crosshair was off it,"
                + " though it left %d times (%d ticks off, %.1f clicks expected there; %d misses on target)",
                LONG_WINDOW, ticksSince(s) / 20.0D, exits(s), offTicks(s),
                expected(s, LONG_WINDOW), total.misses - s.misses);
    }

    private boolean leftOften(Totals s) {
        return exits(s) >= check.settings().margin && offTicks(s) >= MIN_OFF_TICKS;
    }

    /** Since {@code s}, but not counting what a failure since then was made of. */
    private long exits(Totals s) {
        return total.exits - Math.max(s.exits, judged.exits);
    }

    private long offTicks(Totals s) {
        return total.offTicks - Math.max(s.offTicks, judged.offTicks);
    }

    private long ticksSince(Totals s) {
        return Math.max(1L, total.tick - s.tick);
    }

    /** Clicks the window's own rate would have put into its ticks off. */
    private double expected(Totals s, int window) {
        return (double) offTicks(s) * window / ticksSince(s);
    }

    /**
     * The release's pick ({@link Protocols}): border, look formula, eye heights, and the move a skipped tick hides.
     * O(1), read every tick, as a proxy may name the version late.
     */
    private void version(PlayerContext player) {
        int protocol = player.protocol();
        modern = Protocols.newerThan18(protocol);
        border = Protocols.pickBorder(protocol);
        formula = Protocols.lookFormula(protocol);
        sneakEye = Protocols.sneakEyeHeight(protocol);
        swimEye = Protocols.swims(protocol);
        near = player.gameMode().possibly(GameModeTracker.CREATIVE) ? AttackResult.CREATIVE_REACH : NEAR;
        skipped = player.skipsTicks() ? Protocols.movementThreshold(protocol) : 0.0D;
        itemPick = Protocols.picksWithItemRange(protocol);
        ModernSelf self = player.modernSelf();
        if (self != null) {
            // Its own items have no attack range (ViaVersion gives 1.8's one).
            itemPick = false;
            near = self.entityRange(-1L);
            eyeScale = self.eyeScale(player.latency().sentSequence());
        }
    }

    /**
     * True if this look from a scanned eye enters a scanned box within {@link #near}. {@code item}: if the 1.21.11+
     * item pick sends an attack on one, its hit point within {@link ItemPick#LIMIT}; on a box that stands
     * for several positions, the box's nearest point.
     */
    private boolean on(float yaw, float pitch, boolean item) {
        LookVector.variant(formula, 0, yaw, pitch, look);
        for (int i = 0; i < boxCount; i++) {
            Aabb box = boxes[i];
            for (int e = 0; e < eyeCount; e++) {
                double d = item
                        ? ItemPick.hitDistance(scan.x, eyes[e], scan.z, look.x, look.y, look.z, box, grown)
                        : Intersections.rayEntryDistance(scan.x, eyes[e], scan.z, look.x, look.y, look.z, box);
                if (item && d != Intersections.MISS && !boxExact[i]) {
                    d = Intersections.pointDistance(scan.x, eyes[e], scan.z, box);
                }
                if (d <= (item ? ItemPick.LIMIT : near)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void scan(AimTick t) {
        scan = t;
        eyeCount = 2;
        if (modern) {
            // The pose follows a tick late and a 1.14+ ceiling may keep a player crouched: every height is possible.
            double feet = t.player.self().y();
            eyes[0] = feet + (double) 1.62F * eyeScale;
            eyes[1] = feet + sneakEye * eyeScale;
            if (swimEye) {
                eyes[eyeCount++] = feet + (double) 0.4F * eyeScale;
            }
        } else {
            // The reported pose's eye, and the other sneak state's while the eye height is uncertain.
            eyes[0] = t.player.self().eyeY();
            eyes[1] = t.player.self().otherEyeY();
            eyeCount = eyes[1] == eyes[0] ? 1 : 2;
        }
        nearest = Double.POSITIVE_INFINITY;
        boxCount = 0;
        boxOverflow = false;
        t.player.entities().forEach(this);
    }

    /** Scans one tracked player during {@link #onTick}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (!target.spawnedOnClient(scan.player.latency().ackedSequence()) || target.degraded()) {
            return;
        }
        double range = near + SCAN_MARGIN;
        for (int b = 0; b < target.branchCount(); b++) {
            double dx = target.branchX(b) - scan.x;
            double dz = target.branchZ(b) - scan.z;
            if (dx * dx + dz * dz > range * range) {
                continue;
            }
            boolean full = boxCount == MAX_BOXES;
            Aabb box = target.branchBox(b, full ? grown : boxes[boxCount])
                    .expand(border + skipped + target.branchRadius(b));
            for (int e = 0; e < eyeCount; e++) {
                nearest = Math.min(nearest, Intersections.pointDistance(scan.x, eyes[e], scan.z, box));
            }
            if (full) {
                boxOverflow = true;
            } else {
                boxExact[boxCount++] = skipped == 0.0D && target.branchRadius(b) == 0.0D;
            }
        }
    }
}
