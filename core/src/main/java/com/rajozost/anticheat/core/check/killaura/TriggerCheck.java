package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Consumer;

/**
 * KillAuraI (triggerbot): the last {@link #WINDOW} left clicks made next to a player all hit (every swing carried an
 * attack), although the crosshair left every player at least {@code margin} times in that span, for at least
 * {@link #MIN_OFF_TICKS} ticks. A hand that keeps clicking while the target slips out of the crosshair swings into the
 * air now and then; a triggerbot (or an aura) only clicks when the crosshair is on a player. Either a click hit while the
 * crosshair was off every player (an aura), or none came there although the window's click rate puts at least
 * {@value #MIN_EXPECTED_OFF_CLICKS} clicks into those ticks (a triggerbot; from 2026-12-21: the live test's scripted
 * hand hit 50 in a row with 3 slips of 6 ticks, 2.6 clicks expected, issue #191). Every rule-1 window of the bundled
 * auras has hits while off (2-47).
 *
 * <p>A miss is exact: the client sends an attack ({@code C02}) with its swing only when its own mouse-over is a player,
 * so a swing without an attack is a click on nothing. A click on a block ({@code C07 START}: the floor or a wall behind
 * the player) is a miss too, although its swing counts as digging ({@link PlayerContext#clicksThisTick}). The crosshair
 * state is the client's mouse-over at the start of a tick, where that tick's clicks look: from the eye at the end of
 * the tick before, against every candidate box of every tracked player then (grown by the collision border and the
 * branch radius), with the tick's own pitch and either yaw (vanilla aims with the previous tick's yaw, a mouse delay
 * fix with the tick's own). "Next to" is the eye within 3 blocks of a box; "on" is either ray entering a box within 3
 * blocks, so off is off for both clients.
 *
 * <p>A time off the crosshair counts as an exit only while the player was clicking: a click came while it was off
 * (a hit there is the aura's own evidence; a miss ends the streak anyway), or the last click came at most {@link #GAP}
 * ticks before it left and the next at most {@link #GAP} ticks after it came back. A player who stops clicking, looks
 * around (jumps, turns) and starts again on the target paused; that is no evidence (2026-11-23: an autoclicker on an
 * NPC with pauses had 4 exits counted).
 *
 * <p>Second rule, for a triggerbot that injects misses: the last {@link #LONG_WINDOW} clicks next to a player (within
 * {@link #LONG_MAX_SPAN_TICKS} ticks) had not one click while the crosshair was off every player, although it left
 * at least {@code margin} times while clicking ({@link #MIN_OFF_TICKS}+ ticks off), and the window's click rate puts
 * at least {@value #MIN_EXPECTED_OFF_CLICKS} clicks into those ticks. A hand whose target slips out clicks into the
 * air off it now and then; a bot's fake misses are swings while still on target. Measured on all traces (2026-12-06):
 * no legit window of 100 clicks had even one such exit without an off-target click. A scripted hand in the live test
 * (2026-12-20) had one: 4 short slips, 9 ticks off at 0.4 clicks a tick (3.6 expected).
 *
 * <p>Measured on all traces (2026-11-22): humans with 50 hits in a row did so on still targets (the crosshair left the
 * target at most 2 times, at most 3 ticks off); every other human window of 50 has a miss. Auras and Vape AimAssist
 * with 50 hits in a row lost the target 4-18 times. Not judged: spectator, camera on another entity, riding, unknown
 * look or position. O(players in range) per tick, no allocation.
 *
 * <p>1.9+ clients ({@link #version}): the release's pick (no collision border, its look formula), every eye height
 * its pose allows (standing, sneaking, and swimming from 1.13), and for a client that skips idle ticks the boxes grown
 * by the move such a tick hides (the eye may be that far from the reported position). Every one of them counts for
 * "on", so off is off for all of them. A span that may hold ticks without a flying packet is not judged
 * ({@code unknown}): its clicks may have come from any of them. A 1.21.11+ client holding an item picks first with
 * its attack range ({@code AttackGeometry.itemHitDistance}): with the previous tick's yaw, into the box grown by 0.1,
 * its hit point within 3.1; that is on too. On a modern server the reach, the player's scale and the others' poses and
 * scales are the ones it sent; a pose with a low eye, or a scale on its way, is not judged.
 */
final class TriggerCheck implements Consumer<TrackedPlayer> {

    /** Clicks next to a player judged at once. */
    static final int WINDOW = 50;
    /** Fewest ticks in the window with a player next to the eye but not under the crosshair. */
    static final int MIN_OFF_TICKS = 5;
    /** Longest span of a window in ticks (20 s); older clicks belong to another fight. */
    static final int MAX_SPAN_TICKS = 400;
    /** Clicks judged at once by the second rule (misses on target allowed, none off it). */
    static final int LONG_WINDOW = 100;
    /** Longest span of a long window in ticks (40 s). */
    static final int LONG_MAX_SPAN_TICKS = 800;
    /**
     * Fewest clicks a window's own click rate puts into its ticks off when none of its clicks came there (the second
     * rule, and the first without a hit while off): with none of them there, a hand clicking at that rate (Poisson) does
     * so less than once in 3,000 windows.
     */
    static final double MIN_EXPECTED_OFF_CLICKS = 8.0D;
    /** Clicks between two failures. */
    static final int FAIL_EVERY = 10;
    static final double NEAR = 3.0D;
    /** Players farther away than the reach and this (their width, a branch's radius) are not looked at. */
    private static final double SCAN_MARGIN = 3.0D;
    /**
     * Longest pause in ticks between the last click and the crosshair leaving, and between its return and the next
     * click, for a span off the crosshair without clicks to count: a player who stopped clicking before looking away
     * (or started again only after looking back) paused; a triggerbot's clicking stops and starts with the crosshair.
     */
    static final int GAP = 3;
    /** Candidate boxes kept from one tick's scan for the next tick's rays; more than this counts as on target. */
    static final int MAX_BOXES = 32;

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_I);

    // Crosshair state at the end of the previous tick.
    private boolean prevKnown;
    private boolean prevNear;
    private boolean prevOn;
    private long tick;
    /** Running counts of exits that count (see {@link #settle}) and their ticks near a player but off every one. */
    private long exits;
    private long offTicks;
    /** Tick of the last click next to a player (clicks are judged with the previous tick's state). */
    private long lastClick = Long.MIN_VALUE / 2;
    /** The span off the crosshair since it last left a player: none, off, counted and off, back but no click yet. */
    private int span;
    private long spanOff;
    private long spanBack;
    private boolean spanClicking;
    private static final int NONE = 0;
    private static final int OFF = 1;
    private static final int COUNTED = 2;
    private static final int BACK = 3;

    // Ring of the last LONG_WINDOW clicks next to a player: tick, miss, and the running counts when it was made.
    private final long[] clickTick = new long[LONG_WINDOW];
    private final long[] clickMisses = new long[LONG_WINDOW];
    private final long[] clickExits = new long[LONG_WINDOW];
    private final long[] clickOff = new long[LONG_WINDOW];
    private final long[] clickOffClicks = new long[LONG_WINDOW];
    /** Clicks next to a player made while the crosshair was off every player (running count). */
    private long offClicks;
    /** Clicks next to a player that hit nothing (running count). */
    private long missTotal;
    private long clicks;
    private long nextFail;
    private long judged;

    // The scan at the end of the previous tick: eye, look and every candidate box (grown), for the next tick's rays.
    private final Vec3 look = new Vec3();
    private final Aabb box = new Aabb();
    private final double[] boxes = new double[MAX_BOXES * 6];
    /** Per scanned box: grown by nothing but the release's border, so the item pick's hit point is exact there. */
    private final boolean[] boxExact = new boolean[MAX_BOXES];
    private final Aabb itemGrown = new Aabb();
    private boolean itemPick;
    private int boxCount;
    private boolean boxOverflow;
    private double scan;
    private double eyeX;
    private double eyeZ;
    private float scanYaw;
    private long scanAcked;
    private double nearest;
    /** How far the client may hit a player: {@link #NEAR}, or what a modern server tells it. */
    private double near = NEAR;
    /** A modern server's scale of the player, times its eye heights. */
    private double eyeScale = 1.0D;

    // The client's release (version): 1.8.9's pick by default.
    private boolean modern;
    private double border = Aabb.COLLISION_BORDER;
    private int formula = LookVector.FORMULA_LEGACY;
    private double grow;
    private double sneakEye;
    private boolean swimEye;
    /**
     * Eye heights the scan looks from: the reported pose's for 1.8 (and the other sneak state's while it is uncertain),
     * every possible one for 1.9+. On from any of them is on.
     */
    private final double[] eyes = new double[3];
    private int eyeCount;

    /** {@code blockClick}: the tick had a C07 START, the attack key on a block. */
    void onTick(PlayerContext player, CheckConfig cfg, boolean unknown, boolean forced, boolean blockClick,
                ViolationSink sink) {
        tick++;
        version(player);
        boolean usable = player.self().hasLook() && player.self().hasPosition() && !unknown
                && !player.selfPossiblyRiding() && eyeScale == eyeScale;
        if (!usable || forced) {
            prevKnown = false;
            prevOn = false;
            span = NONE;
            return;
        }
        if (prevKnown) {
            // The previous tick's state, decided now: the mouse-over at the start of this tick (its clicks) looks
            // from the eye at the end of the previous tick at the boxes then, with this tick's pitch and either yaw.
            boolean on = prevNear && (crosshairOn(scanYaw, player.self().pitch())
                    || crosshairOn(player.self().yaw(), player.self().pitch())
                    || itemPick && itemOn(scanYaw, player.self().pitch()));
            track(tick - 1, prevNear, on);
            if (prevNear) {
                int c = player.clicksThisTick();
                if (c > 0 || blockClick) {
                    settle();
                }
                int hits = Math.min(c, player.attacksThisTick());
                for (int k = 0; k < c; k++) {
                    click(player, cfg, sink, k >= hits, !on);
                }
                if (blockClick && c == hits) {
                    // Its swing was not counted.
                    click(player, cfg, sink, true, !on);
                }
            }
        }
        scan(player);
        prevKnown = true;
        prevNear = nearest <= near;
    }

    /**
     * Follows the span off the crosshair with the state of tick {@code t}: a player next to the eye but under no
     * interpretation of the crosshair opens or extends it.
     */
    private void track(long t, boolean near, boolean on) {
        if (near && !on) {
            if (prevOn) {
                // Left the crosshair: evidence only while the player was clicking.
                span = OFF;
                spanClicking = t - lastClick <= GAP;
                spanOff = 0;
            }
            if (span == OFF) {
                spanOff++;
            } else if (span == COUNTED) {
                offTicks++;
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
        grow = player.skipsTicks() ? Protocols.movementThreshold(protocol) : 0.0D;
        itemPick = Protocols.picksWithItemRange(protocol);
        ModernSelf self = player.modernSelf();
        if (self != null) {
            // Its own items have no attack range (ViaVersion gives 1.8's one).
            itemPick = false;
            near = self.ranged() ? self.entityRange(-1L) : NEAR;
            eyeScale = self.eyeScale(player.latency().sentSequence());
        }
    }

    /**
     * True if the 1.21.11+ item pick along this look sends an attack on a scanned box: its hit point within
     * {@link AttackGeometry#ITEM_LIMIT}; on a box that stands for several positions (grown by a skipped tick's move or
     * a branch radius), the box's nearest point within it and the look into the box grown by the margin.
     */
    private boolean itemOn(float yaw, float pitch) {
        if (boxOverflow) {
            return true;
        }
        LookVector.variant(formula, 0, yaw, pitch, look);
        for (int i = 0; i < boxCount; i++) {
            int o = i * 6;
            box.set(boxes[o], boxes[o + 1], boxes[o + 2], boxes[o + 3], boxes[o + 4], boxes[o + 5]);
            for (int e = 0; e < eyeCount; e++) {
                double d = AttackGeometry.itemHitDistance(eyeX, eyes[e], eyeZ, look.x, look.y, look.z, box, itemGrown);
                if (d != Intersections.MISS && !boxExact[i]) {
                    d = Intersections.pointDistance(eyeX, eyes[e], eyeZ, box);
                }
                if (d <= AttackGeometry.ITEM_LIMIT) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * True if the look ray from a scanned eye enters a scanned box within {@link #near}; overflow counts as on.
     */
    private boolean crosshairOn(float yaw, float pitch) {
        if (boxOverflow) {
            return true;
        }
        LookVector.variant(formula, 0, yaw, pitch, look);
        for (int i = 0; i < boxCount; i++) {
            int o = i * 6;
            box.set(boxes[o], boxes[o + 1], boxes[o + 2], boxes[o + 3], boxes[o + 4], boxes[o + 5]);
            for (int e = 0; e < eyeCount; e++) {
                if (Intersections.rayEntryDistance(eyeX, eyes[e], eyeZ, look.x, look.y, look.z, box) <= near) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A click next to a player decides the open span: a click while the crosshair is off (the player kept clicking),
     * or within {@link #GAP} ticks after it came back, makes it an exit; a later click is a pause, not evidence.
     */
    private void settle() {
        if (span == OFF) {
            exits++;
            offTicks += spanOff;
            span = COUNTED;
        } else if (span == BACK) {
            if (spanClicking && tick - 1 - spanBack <= GAP) {
                exits++;
                offTicks += spanOff;
            }
            span = NONE;
        }
        lastClick = tick;
    }

    private void click(PlayerContext player, CheckConfig cfg, ViolationSink sink, boolean miss, boolean off) {
        // Running totals before this click, so a window's counts include its oldest click.
        int slot = (int) (clicks % LONG_WINDOW);
        clickTick[slot] = tick;
        clickExits[slot] = exits;
        clickOff[slot] = offTicks;
        clickMisses[slot] = missTotal;
        clickOffClicks[slot] = offClicks;
        if (miss) {
            missTotal++;
        }
        if (off) {
            offClicks++;
        }
        clicks++;
        if (clicks < WINDOW) {
            return;
        }
        int oldest = (int) ((clicks - WINDOW) % LONG_WINDOW);
        if (tick - clickTick[oldest] > MAX_SPAN_TICKS) {
            return;
        }
        judged++;
        CheckSettings s = cfg.get(CheckType.KILLAURA_I);
        if (!s.enabled) {
            return;
        }
        long windowExits = exits - clickExits[oldest];
        long windowOff = offTicks - clickOff[oldest];
        long windowOffHits = offClicks - clickOffClicks[oldest];
        long windowSpan = Math.max(1L, tick - clickTick[oldest]);
        double windowExpected = (double) windowOff * WINDOW / windowSpan;
        String detail = null;
        if (missTotal == clickMisses[oldest] && windowExits >= s.margin && windowOff >= MIN_OFF_TICKS
                && (windowOffHits > 0 || windowExpected >= MIN_EXPECTED_OFF_CLICKS)) {
            detail = String.format("%d clicks next to a player in %.1f s all hit, while the crosshair left it %d times"
                    + " (%d ticks off, %s)", WINDOW, windowSpan / 20.0D, windowExits, windowOff, windowOffHits > 0
                    ? windowOffHits + " hit" + (windowOffHits == 1 ? "" : "s") + " while off"
                    : String.format("%.1f clicks expected there, none came", windowExpected));
        } else if (clicks >= LONG_WINDOW) {
            int first = (int) (clicks % LONG_WINDOW);
            long longExits = exits - clickExits[first];
            long longOff = offTicks - clickOff[first];
            long span = Math.max(1L, tick - clickTick[first]);
            // Clicks the window's own rate would have put into the ticks off: none of them is evidence only if
            // that is several (a hand clicking 8 times a second misses 3-4 short slips by chance now and then).
            double expected = (double) longOff * LONG_WINDOW / span;
            if (span <= LONG_MAX_SPAN_TICKS && offClicks == clickOffClicks[first] && longExits >= s.margin
                    && longOff >= MIN_OFF_TICKS && expected >= MIN_EXPECTED_OFF_CLICKS) {
                detail = String.format("%d clicks next to a player in %.1f s, none while the crosshair was off it,"
                        + " though it left %d times (%d ticks off, %.1f clicks expected there; %d misses on target)",
                        LONG_WINDOW, span / 20.0D, longExits, longOff, expected, missTotal - clickMisses[first]);
            }
        }
        if (detail == null) {
            check.pass(s);
        } else if (clicks >= nextFail) {
            nextFail = clicks + FAIL_EVERY;
            check.fail(player, s, sink, 1.0D, detail);
        }
    }

    private void scan(PlayerContext player) {
        eyeX = player.self().x();
        eyeZ = player.self().z();
        if (modern) {
            // The pose follows a tick late and a 1.14+ ceiling may keep a player crouched: every height is possible.
            double feet = player.self().y();
            eyes[0] = feet + (double) 1.62F * eyeScale;
            eyes[1] = feet + sneakEye * eyeScale;
            eyeCount = 2;
            if (swimEye) {
                eyes[eyeCount++] = feet + (double) 0.4F * eyeScale;
            }
        } else {
            // The reported pose's eye, and the other sneak state's while the eye height is uncertain.
            eyes[0] = player.self().eyeY();
            eyeCount = 1;
            double other = player.self().otherEyeY();
            if (other != eyes[0]) {
                eyes[eyeCount++] = other;
            }
        }
        scanYaw = player.self().yaw();
        scanAcked = player.latency().ackedSequence();
        nearest = Double.POSITIVE_INFINITY;
        scan = near + SCAN_MARGIN;
        boxCount = 0;
        boxOverflow = false;
        player.entities().forEach(this);
    }

    /** Scans one tracked player during {@link #onTick}; no allocation. */
    @Override
    public void accept(TrackedPlayer target) {
        if (!target.spawnedOnClient(scanAcked) || target.degraded()) {
            return;
        }
        for (int b = 0; b < target.branchCount(); b++) {
            double dx = target.branchX(b) - eyeX;
            double dz = target.branchZ(b) - eyeZ;
            if (dx * dx + dz * dz > scan * scan) {
                continue;
            }
            target.branchBox(b, box);
            box.expand(border + grow + target.branchRadius(b));
            for (int e = 0; e < eyeCount; e++) {
                nearest = Math.min(nearest, Intersections.pointDistance(eyeX, eyes[e], eyeZ, box));
            }
            if (boxCount == MAX_BOXES) {
                boxOverflow = true;
                continue;
            }
            boxExact[boxCount] = grow == 0.0D && target.branchRadius(b) == 0.0D;
            int o = boxCount++ * 6;
            boxes[o] = box.minX;
            boxes[o + 1] = box.minY;
            boxes[o + 2] = box.minZ;
            boxes[o + 3] = box.maxX;
            boxes[o + 4] = box.maxY;
            boxes[o + 5] = box.maxZ;
        }
    }

    SubCheck check() {
        return check;
    }

    /** Windows of {@value #WINDOW} clicks next to a player judged. */
    long judged() {
        return judged;
    }
}
