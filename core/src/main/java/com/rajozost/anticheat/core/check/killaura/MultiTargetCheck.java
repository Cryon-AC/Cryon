package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.util.Angles;

/**
 * KillAuraM (multi aura over several ticks): {@code 3 + margin} different players attacked within {@link #WINDOW}
 * ticks, every attack with its own arm swing and on a player the client knew, by a player who turns between its hits
 * for longer than a hand keeps it up.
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
    /** The share of its time that a hand turns between its hits at most, over seconds. */
    static final double TURNING_SHARE = 0.5D;
    /** Reached by three seconds of turning without a pause. */
    static final double OWED_LIMIT = 30.0D;
    /** Attacks kept; a window holds at most this many (more are clicks on the same few targets). */
    private static final int KEEP = 32;
    private static final double SQRT_2 = Math.sqrt(2.0D);

    private final SubCheck check;

    /** The last attacks: their tick ({@link AimTick#clock}) and target. */
    private final long[] attackTick = new long[KEEP];
    private final int[] attackTarget = new int[KEEP];
    private long attacks;
    /** The first attack that counts, and those since the last {@link #onTick}, stamped there. */
    private long first;
    private int unstamped;
    /** Tick of the last failure: one failure per window. */
    private long failedAt = Long.MIN_VALUE / 2;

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
    /** Since when hits were owed, and the ticks a hand needs for the way to all hits since then. */
    private long owedSince;
    private double turned;

    MultiTargetCheck(SubCheck check) {
        this.check = check;
    }

    /** An attack of the current tick, judged when {@link #onTick} closes the tick. */
    void onAttack(PlayerContext player, AttackResult a) {
        if (!a.swung || a.status != AttackResult.Status.OK) {
            return;
        }
        attackTarget[(int) (attacks++ % KEEP)] = a.targetId;
        unstamped = Math.min(KEEP, unstamped + 1);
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
            double yaw = near + Angles.wrap(Angles.bearing(dx, dz) - near);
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

    /** Closes a tick; one whose look is not the client's own clears the window. */
    void onTick(AimTick t) {
        // The attacks since the last call are this tick's. Its clock counts the most ticks, so the window holds only
        // attacks surely within WINDOW ticks.
        for (int k = 1; k <= unstamped; k++) {
            attackTick[(int) ((attacks - k) % KEEP)] = t.clock;
        }
        if (!t.look) {
            first = attacks;
            from = Double.NaN;
            swingSign = 0.0D;
            owed = 0.0D;
        } else if (unstamped > 0) {
            owe(needed - TURNING_SHARE * (t.clock - hitTick));
            hitTick = t.clock;
            judge(t);
        }
        unstamped = 0;
        needed = 0.0D;
    }

    private void owe(double ticks) {
        if (owed <= 0.0D) {
            owedSince = hitTick;
            turned = 0.0D;
        }
        turned += needed;
        owed = Math.max(0.0D, owed + ticks);
        mostOwed = Math.max(mostOwed, owed);
        // Full: an aura that goes on fails in every window, one that stops is square within three seconds.
        owed = Math.min(OWED_LIMIT, owed);
    }

    private void judge(AimTick t) {
        check.judged++;
        int distinct = 0;
        long oldest = t.clock;
        for (long i = attacks - 1L; i >= Math.max(first, attacks - KEEP); i--) {
            int slot = (int) (i % KEEP);
            if (t.clock - attackTick[slot] > WINDOW) {
                break;
            }
            if (lastOn(i)) {
                distinct++;
                oldest = attackTick[slot];
            }
        }
        if (distinct < TARGETS + (int) Math.max(0.0D, check.settings().margin) || owed < OWED_LIMIT) {
            check.pass();
        } else if (t.clock - failedAt > WINDOW) {
            failedAt = t.clock;
            double ticks = t.clock - owedSince;
            check.fail(t.player, 1.0D, String.format("attacked %d different players within %d ticks; turning to"
                    + " its hits takes a hand %.0f %% of the last %.1f s", distinct, t.clock - oldest,
                    100.0D * turned / ticks, ticks / 20.0D));
        }
    }

    /** No later attack was on the same target as attack {@code i}. */
    private boolean lastOn(long i) {
        for (long j = i + 1L; j < attacks; j++) {
            if (attackTarget[(int) (j % KEEP)] == attackTarget[(int) (i % KEEP)]) {
                return false;
            }
        }
        return true;
    }

    /** The most ticks owed (research). */
    double mostOwed() {
        return mostOwed;
    }
}
