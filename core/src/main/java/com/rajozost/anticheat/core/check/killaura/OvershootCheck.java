package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimF: the crosshair settles on players and never crosses through them (AimAssist). A hand that moves the crosshair
 * towards a player's centre now and then carries on past it; an aim assist pulls towards the centre while the
 * crosshair is near, so it slides in and stays on its own side.
 *
 * <p>An approach: in combat (an attack within {@value #COMBAT_TICKS} ticks) the attacked player is 1-6 blocks away and
 * the yaw is at least {@value #FAR} degrees off its centre (at close range that is still inside the hitbox). It ends
 * within {@value #APPROACH_TICKS} ticks when the yaw is within the hitbox ({@code atan(0.4 / distance)} of the centre)
 * or has crossed the centre. Only slow ends are judged: the yaw turned by less than {@value #SLOW_ENTRY} hitbox
 * half-widths in that tick (a fast flick crosses for anyone, so it tells nothing). The approach crosses through if, in
 * that tick or the {@value #WATCH_TICKS} after it, the yaw lies more than {@value #PAST} hitbox half-widths past the
 * centre on the other side. A server rotation, another target or an unusable tick drops the approach.
 *
 * <p>Of the last {@value #WINDOW} judged approaches, at most {@value #LIMIT} that cross through fail (then the window
 * starts over); otherwise each new one passes. Measured 2026-12-19 on 83 traces without aim cheats: a good tracker
 * (alfa) crosses through in 14.5 % of slow approaches, Vape AimAssist in 2.7-2.8 %. Windows of 30 could not tell them
 * apart (see {@code docs/checks/aim.md}).
 */
final class OvershootCheck {

    static final int COMBAT_TICKS = 20;
    static final double FAR = 4.0D;
    static final int APPROACH_TICKS = 11;
    static final int WATCH_TICKS = 7;
    static final double SLOW_ENTRY = 0.5D;
    static final double HALF_WIDTH = 0.4D;
    /** How far past the centre, in hitbox half-widths, the yaw must go to cross through. */
    static final double PAST = 0.5D;
    static final int WINDOW = 150;
    /** Legit traces: at least 14.5 % of slow approaches cross through (22 of 150); Vape AimAssist 2.8 % (4 of 150). */
    static final int LIMIT = 4;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;

    private final SubCheck check = new SubCheck(CheckType.AIM_F);

    private long tick;
    private long lastAttackTick = Long.MIN_VALUE / 2;
    private int target = -1;

    private boolean havePrev;
    private float prevYaw;

    private long farTick = Long.MIN_VALUE / 2;
    private int farSide;
    private int farTarget = -1;

    /** Ticks left to watch after an entry; 0 when not watching. */
    private int watch;
    private int watchSide;
    private int watchTarget;
    private double watchHalfWidth;
    private boolean overshot;

    private final boolean[] window = new boolean[WINDOW];
    private int count;
    private int next;
    private int overshoots;

    private long judged;

    void onAttack(int targetId) {
        target = targetId;
    }

    /**
     * {@code gap}: the most ticks beyond one since the last call ({@link PlayerContext#tickGap}); {@link #tick} counts
     * the most ticks, so combat and the approach count only what surely lies within their ticks. The tick that enters
     * the box and the ticks watched after it must each be one tick: in a tick without a flying packet the yaw stood
     * still while the target moved, so a crossing could have come and gone unseen.
     */
    void onTick(PlayerContext player, CheckSettings s, boolean attacked, boolean unknown, boolean forced, int gap,
                ViolationSink sink) {
        tick += 1L + gap;
        if (attacked) {
            lastAttackTick = tick;
        }
        SelfState self = player.self();
        boolean usable = self.hasLook() && self.hasPosition() && !unknown && !forced && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        double dYaw = Math.IEEEremainder((double) yaw - (double) prevYaw, 360.0D);
        boolean turnKnown = havePrev;
        havePrev = usable;
        prevYaw = yaw;
        TrackedPlayer t = usable && tick - lastAttackTick <= COMBAT_TICKS && target >= 0
                ? player.entities().get(target) : null;
        if (t == null || t.branchCount() == 0 || t.degraded() || !turnKnown) {
            drop();
            return;
        }
        double dx = t.branchX(0) - self.x();
        double dz = t.branchZ(0) - self.z();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            drop();
            return;
        }
        double targetYaw = Math.toDegrees(Math.atan2(dz, dx)) - 90.0D;
        double error = Math.IEEEremainder(targetYaw - yaw, 360.0D);
        double halfWidth = Math.toDegrees(Math.atan(KillAuraChecks.crosshairHalfWidth(player, t, HALF_WIDTH) / distance));

        if (watch > 0) {
            if (target != watchTarget || gap > 0) {
                drop();
                return;
            }
            if (error * watchSide < -PAST * watchHalfWidth) {
                overshot = true;
            }
            if (--watch == 0) {
                record(player, s, sink);
            }
            return;
        }
        int side = error > 0.0D ? 1 : -1;
        boolean entered = tick - farTick <= APPROACH_TICKS && farTarget == target
                && (Math.abs(error) <= halfWidth || side != farSide);
        if (entered) {
            farTick = Long.MIN_VALUE / 2;
            if (Math.abs(dYaw) < SLOW_ENTRY * halfWidth && gap == 0) {
                watch = WATCH_TICKS;
                watchSide = farSide;
                watchTarget = target;
                watchHalfWidth = halfWidth;
                overshot = error * farSide < -PAST * halfWidth;
            }
            return;
        }
        if (Math.abs(error) >= FAR) {
            farTick = tick;
            farSide = side;
            farTarget = target;
        }
    }

    private void record(PlayerContext player, CheckSettings s, ViolationSink sink) {
        judged++;
        if (count == WINDOW) {
            if (window[next]) {
                overshoots--;
            }
        } else {
            count++;
        }
        window[next] = overshot;
        if (overshot) {
            overshoots++;
        }
        next = (next + 1) % WINDOW;
        if (!s.enabled || count < WINDOW) {
            return;
        }
        if (overshoots <= LIMIT) {
            check.fail(player, s, sink, LIMIT + 1 - overshoots, String.format(
                    "crosshair crossed through the target in only %d of %d slow approaches (legit: at least %d)",
                    overshoots, WINDOW, LIMIT + 1));
            count = 0;
            next = 0;
            overshoots = 0;
        } else {
            check.pass(s);
        }
    }

    /** Ends any approach or watch: a server rotation, another target or an unusable tick breaks the sequence. */
    private void drop() {
        watch = 0;
        farTick = Long.MIN_VALUE / 2;
    }

    SubCheck check() {
        return check;
    }

    long judged() {
        return judged;
    }
}
