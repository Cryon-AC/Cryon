package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * KillAuraM (multi aura over several ticks): {@code 3 + margin} different players attacked within {@link #WINDOW}
 * ticks, every attack with its own arm swing and on a player the client knew, faster than a hand turns between them.
 * KillAuraB catches two targets in one tick; a switch aura with a short switch delay spreads them over a few ticks
 * instead.
 *
 * <p>A hand in a crowd hits three players within half a second too: they stand side by side, or walk into its
 * crosshair. What it cannot do is swing back and forth between them without time. Every hit says where the crosshair
 * was: on that player's box, so within an interval of yaws seen from the eye. The shortest way through the intervals in
 * the order of the hits only moves when it must, so its swings (stretches one way, of {@value #SWING_MIN}+ degrees) and
 * its length are the least any hand did. A hand needs {@value #SWING_TICKS} ticks for each swing, to stop and turn back,
 * and one more per {@value #DEGREES_PER_TICK} degrees. {@link #owed} adds up the ticks the hits left it short of, and
 * time without a swing pays them back; at {@value #OWED_LIMIT} ticks no hand made them.
 *
 * <p>Measured 2026-12-22 (docs/checks/killaura.md): simulated hands amid 2-6 players, also ones that switch after every
 * hit, are short of 4.3 ticks at most; until then three players within the window were enough, and those hands failed.
 * Ticks with a camera on another entity, spectator mode or a forced rotation clear the window. O(window) per attack, no
 * allocation.
 */
final class MultiTargetCheck {

    /** Span in ticks (0.5 s) within which the attacks are judged together. */
    static final int WINDOW = 10;
    /** Distinct targets that fail with margin 0. */
    static final int TARGETS = 3;
    /** Degrees between two players' boxes from which a swing counts as one: less is a small correction. */
    static final double SWING_MIN = 10.0D;
    /**
     * What a swing takes at least, with the stop that ends it: 150 ms. Tapping back and forth between targets as far
     * apart as they are wide takes 180 ms a move (Fitts 1954), and here a click has to follow.
     */
    static final double SWING_TICKS = 3.0D;
    static final double DEGREES_PER_TICK = 40.0D;
    static final double OWED_LIMIT = 8.0D;
    /** Attacks kept; a window holds at most this many (more are clicks on the same few targets). */
    private static final int KEEP = 32;
    private static final double SQRT_2 = Math.sqrt(2.0D);

    private final SubCheck check = new SubCheck(CheckType.KILLAURA_M);

    private long tick;
    private final long[] attackTick = new long[KEEP];
    private final int[] attackTarget = new int[KEEP];
    private int head;
    private int size;
    /** Tick of the last failure: one failure per window. */
    private long failedAt = Long.MIN_VALUE / 2;
    private long judged;
    private boolean pending;
    /** Attacks added since the last {@link #onTick}, stamped there. */
    private int unstamped;
    // Scratch for the distinct count, no allocation.
    private final int[] distinct = new int[KEEP];

    // The shortest way of the crosshair through the hits: the yaws it may stand at after the last one (NaN: no hit).
    private double from = Double.NaN;
    private double to;
    /** The swing under way: its direction, and how far it has come. */
    private double swingSign;
    private double swing;
    /** Ticks a hand needs for the way to the hits of this tick. */
    private double needed;
    private long hitTick;
    private double owed;
    private double mostOwed;

    /** An attack of the current tick, judged when {@link #onTick} closes the tick. */
    void onAttack(PlayerContext player, AttackResult a) {
        if (!a.swung || a.status != AttackResult.Status.OK) {
            return;
        }
        attackTarget[head] = a.targetId;
        head = (head + 1) % KEEP;
        if (size < KEEP) {
            size++;
        }
        if (unstamped < KEEP) {
            unstamped++;
        }
        pending = true;
        TrackedPlayer target = player.entities().get(a.targetId);
        if (target != null && target.branchCount() > 0) {
            follow(target, a);
        }
    }

    /** Moves the crosshair's shortest way on to the yaws at which it is on the attacked player's box. */
    private void follow(TrackedPlayer target, AttackResult a) {
        double corner = (target.halfWidth() + a.targetBorder()) * SQRT_2 + a.eyeSlack;
        double near = Double.isNaN(from) ? 0.0D : 0.5D * (from + to);
        double low = Double.POSITIVE_INFINITY;
        double high = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < target.branchCount(); i++) {
            double dx = target.branchX(i) - a.eyeX;
            double dz = target.branchZ(i) - a.eyeZ;
            double distance = Math.sqrt(dx * dx + dz * dz);
            double reach = corner + target.branchRadius(i);
            if (!(distance > reach)) {
                // The eye may be over the box: any yaw hits it.
                return;
            }
            double half = Math.toDegrees(Math.asin(reach / distance));
            double yaw = near + Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - near, 360.0D);
            low = Math.min(low, yaw - half);
            high = Math.max(high, yaw + half);
        }
        if (Double.isNaN(from)) {
            from = low;
            to = high;
        } else if (low > to) {
            turn(1.0D, low - to);
            from = low;
            to = low;
        } else if (high < from) {
            turn(-1.0D, from - high);
            from = high;
            to = high;
        } else {
            from = Math.max(from, low);
            to = Math.min(to, high);
        }
    }

    private void turn(double sign, double degrees) {
        if (sign != swingSign) {
            swingSign = sign;
            swing = 0.0D;
        }
        if (swing < SWING_MIN && swing + degrees >= SWING_MIN) {
            needed += SWING_TICKS;
        }
        swing += degrees;
        needed += degrees / DEGREES_PER_TICK;
    }

    /**
     * Closes a tick; a tick whose rotation or camera is unknown clears the window. {@code gap}: the most ticks beyond
     * one since the last call ({@link PlayerContext#tickGap}); {@link #tick} counts the most ticks, so the window holds
     * only attacks surely within {@link #WINDOW} ticks.
     */
    void onTick(PlayerContext player, CheckConfig cfg, boolean unknown, boolean forced, int gap, ViolationSink sink) {
        tick += gap;
        // The attacks since the last call are this tick's: stamped once its gap is known.
        for (int k = 1; k <= unstamped; k++) {
            attackTick[Math.floorMod(head - k, KEEP)] = tick;
        }
        unstamped = 0;
        boolean attacked = pending;
        pending = false;
        if (unknown || forced) {
            size = 0;
            from = Double.NaN;
            swingSign = 0.0D;
            owed = 0.0D;
        } else if (attacked) {
            owed = Math.max(0.0D, owed + needed - (tick - hitTick));
            mostOwed = Math.max(mostOwed, owed);
            hitTick = tick;
            judge(player, cfg.get(CheckType.KILLAURA_M), sink);
        }
        needed = 0.0D;
        tick++;
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        if (!s.enabled) {
            return;
        }
        judged++;
        int n = 0;
        long oldest = tick;
        for (int k = 1; k <= size; k++) {
            int i = Math.floorMod(head - k, KEEP);
            if (tick - attackTick[i] > WINDOW) {
                break;
            }
            int t = attackTarget[i];
            boolean seen = false;
            for (int j = 0; j < n; j++) {
                if (distinct[j] == t) {
                    seen = true;
                    break;
                }
            }
            if (!seen) {
                distinct[n++] = t;
                oldest = attackTick[i];
            }
        }
        int limit = TARGETS + (int) Math.max(0.0D, s.margin);
        if (n < limit || owed < OWED_LIMIT) {
            check.pass(s);
        } else if (tick - failedAt > WINDOW) {
            failedAt = tick;
            check.fail(player, s, sink, 1.0D, String.format(
                    "attacked %d different players within %d ticks, %.1f ticks faster than a hand turns between them",
                    n, tick - oldest, owed));
            owed = 0.0D;
        }
    }

    SubCheck check() {
        return check;
    }

    /** Ticks with swung attacks on known players judged. */
    long judged() {
        return judged;
    }

    /** The most ticks the hits were faster than a hand (research). */
    double mostOwed() {
        return mostOwed;
    }
}
