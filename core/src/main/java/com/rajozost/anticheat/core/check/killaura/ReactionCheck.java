package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * AimJ: the yaw reacts to the target's own movement without a human reaction time. Each combat tick (an attack within
 * {@value #COMBAT_TICKS} ticks, the last attacked player {@value #MIN_DISTANCE}-{@value #MAX_DISTANCE} blocks away)
 * pairs the yaw turn with the angle the target itself moved in the ticks before (seen from the player's previous
 * position, so the player's own walking is left out). Over {@value #WINDOW} such ticks the correlation between the turn
 * and the target's motion {@code k} ticks earlier is measured for k = 0-{@value #LAGS}. A hand follows a strafing
 * target with the eye's and arm's delay: its correlation is spread over 2-6 ticks. An aim assist reads the rendered
 * position every frame and turns at once: its correlation sits at 0-1 ticks and is gone by 3. The window fails when the
 * best of lags 0-1 exceeds the best of lags 3-5 by more than {@value #LIMIT} minus {@code margin}; windows whose lags
 * 0-1 correlate under {@value #MIN_TRACKING} (no tracking at all) are not judged. Measured 2026-12-08: legit at most
 * 0.27, Vape AimAssist 0.38. Server rotations, riding, spectator, an untracked target or a target change break the run
 * of consecutive ticks; the window keeps its sums. A spike (the yaw leaves by {@value #SPIKE}+ degrees and comes back
 * within a quarter of that after 1-2 ticks: a silent flick or a hit-flick) is replaced by the straight line between its
 * ends, so turns that tell nothing of tracking cannot swamp the window; ticks are judged {@value #DELAY} ticks late for
 * that. No allocation after construction.
 */
final class ReactionCheck {

    static final int WINDOW = 400;
    static final int LAGS = 6;
    static final int COMBAT_TICKS = 20;
    static final double MIN_DISTANCE = 1.0D;
    static final double MAX_DISTANCE = 6.0D;
    static final double MIN_TRACKING = 0.3D;
    /** Largest lead of lags 0-1 over lags 3-5 that passes; legit at most 0.27 (sliding windows), Vape AimAssist 0.38. */
    static final double LIMIT = 0.30D;
    /** Smallest excursion (degrees) of a spike. */
    static final double SPIKE = 10.0D;
    /** Ticks a turn waits for a spike to show. */
    static final int DELAY = 2;
    private static final int MOTIONS = LAGS + 1 + DELAY;

    private final SubCheck check = new SubCheck(CheckType.AIM_J);
    /** The target's angular motion of the last {@value #LAGS} + 1 + {@value #DELAY} ticks, newest at {@code head}. */
    private final double[] motion = new double[MOTIONS];
    private int head;
    private int run;
    /** The yaw (unwrapped) of the run's last {@value #DELAY} + 2 ticks, oldest first; {@code yaws} of them known. */
    private final double[] yaw = new double[DELAY + 2];
    private int yaws;
    private final double[] sumY = new double[LAGS + 1];
    private final double[] sumYY = new double[LAGS + 1];
    private final double[] sumXY = new double[LAGS + 1];
    private double sumX;
    private double sumXX;
    private int pairs;

    private int target = -1;
    private int sinceAttack = Integer.MAX_VALUE;
    private boolean hasPrevious;
    private float prevYaw;
    private double prevX;
    private double prevZ;
    private double prevTargetX;
    private double prevTargetZ;

    private long judged;
    private double maxLead = Double.NEGATIVE_INFINITY;

    /**
     * Called once per tick-ending flying with the first player attacked in the tick, or -1. {@code gap}: the most ticks
     * beyond one since the last call ({@link PlayerContext#tickGap}); {@code sinceAttack} counts the most ticks, and a
     * span that may hold more than one tick breaks the run (the lags are ticks).
     */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                ViolationSink sink) {
        if (attacked >= 0) {
            if (attacked != target) {
                target = attacked;
                breakRun();
            }
            sinceAttack = 0;
        } else if (sinceAttack < Integer.MAX_VALUE) {
            sinceAttack = (int) Math.min(Integer.MAX_VALUE, sinceAttack + 1L + gap);
        }
        if (!s.enabled) {
            return;
        }
        SelfState self = player.self();
        if (sinceAttack > COMBAT_TICKS || unknown || forced || !self.hasLook() || !self.hasPosition()
                || player.selfPossiblyRiding()) {
            breakRun();
            return;
        }
        TrackedPlayer t = player.entities().get(target);
        if (t == null || t.branchCount() == 0 || t.degraded()) {
            breakRun();
            return;
        }
        double tx = t.branchX(0);
        double tz = t.branchZ(0);
        double x = self.x();
        double z = self.z();
        double dx = tx - x;
        double dz = tz - z;
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            breakRun();
            return;
        }
        if (gap > 0) {
            // A new run starts with this tick.
            breakRun();
        }
        float yawNow = self.yaw();
        if (hasPrevious) {
            double moved = Math.toDegrees(Math.atan2(tz - prevZ, tx - prevX)
                    - Math.atan2(prevTargetZ - prevZ, prevTargetX - prevX));
            moved = Math.IEEEremainder(moved, 360.0D);
            head = (head + 1) % MOTIONS;
            motion[head] = moved;
            push(yaw[yaws - 1] + Math.IEEEremainder((double) yawNow - prevYaw, 360.0D));
            if (yaws == yaw.length) {
                despike();
                // The turn into the oldest tick but one, DELAY ticks ago.
                if (++run > LAGS + DELAY) {
                    add(yaw[1] - yaw[0]);
                    if (pairs >= WINDOW) {
                        judge(player, s, sink);
                    }
                }
            }
        } else {
            yaws = 0;
            push(yawNow);
        }
        hasPrevious = true;
        prevYaw = yawNow;
        prevX = x;
        prevZ = z;
        prevTargetX = tx;
        prevTargetZ = tz;
    }

    private void breakRun() {
        hasPrevious = false;
        run = 0;
    }

    /** Appends a yaw, dropping the oldest when full. */
    private void push(double y) {
        if (yaws == yaw.length) {
            System.arraycopy(yaw, 1, yaw, 0, yaws - 1);
            yaws--;
        }
        yaw[yaws++] = y;
    }

    /**
     * Straightens a spike starting after {@code yaw[0]}: out by {@value #SPIKE}+ degrees and back within a quarter of
     * that after one tick, or held (within a quarter) one tick and back after two.
     */
    private void despike() {
        double out = yaw[1] - yaw[0];
        double size = Math.abs(out);
        if (size < SPIKE) {
            return;
        }
        double near = size / 4.0D;
        if (Math.abs(yaw[2] - yaw[0]) <= near) {
            yaw[1] = (yaw[0] + yaw[2]) / 2.0D;
        } else if (Math.abs(yaw[2] - yaw[1]) <= near && Math.abs(yaw[3] - yaw[0]) <= near) {
            yaw[1] = yaw[0] + (yaw[3] - yaw[0]) / 3.0D;
            yaw[2] = yaw[0] + 2.0D * (yaw[3] - yaw[0]) / 3.0D;
        }
    }

    private void add(double turn) {
        sumX += turn;
        sumXX += turn * turn;
        for (int k = 0; k <= LAGS; k++) {
            double m = motion[(head - DELAY - k + 2 * MOTIONS) % MOTIONS];
            sumY[k] += m;
            sumYY[k] += m * m;
            sumXY[k] += turn * m;
        }
        pairs++;
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        double early = Math.max(correlation(0), correlation(1));
        double late = Math.max(correlation(3), Math.max(correlation(4), correlation(5)));
        reset();
        if (Double.isNaN(early) || Double.isNaN(late) || early < MIN_TRACKING) {
            return;
        }
        judged++;
        double lead = early - late;
        maxLead = Math.max(maxLead, lead);
        if (lead > LIMIT - s.margin) {
            check.fail(player, s, sink, 1.0D, String.format(
                    "aim followed the target's moves %.2f more at 0-1 ticks than at 3-5 (%.2f vs %.2f) over %d ticks",
                    lead, early, late, WINDOW));
        } else {
            check.pass(s);
        }
    }

    private double correlation(int k) {
        double n = pairs;
        double vx = sumXX - sumX * sumX / n;
        double vy = sumYY[k] - sumY[k] * sumY[k] / n;
        if (vx <= 0.0D || vy <= 0.0D) {
            return Double.NaN;
        }
        return (sumXY[k] - sumX * sumY[k] / n) / Math.sqrt(vx * vy);
    }

    private void reset() {
        sumX = 0.0D;
        sumXX = 0.0D;
        for (int k = 0; k <= LAGS; k++) {
            sumY[k] = 0.0D;
            sumYY[k] = 0.0D;
            sumXY[k] = 0.0D;
        }
        pairs = 0;
    }

    SubCheck check() {
        return check;
    }

    /** Windows of {@value #WINDOW} combat ticks with tracking judged. */
    long judged() {
        return judged;
    }

    /** Largest lead of any judged window (research). */
    double maxLead() {
        return maxLead;
    }
}
