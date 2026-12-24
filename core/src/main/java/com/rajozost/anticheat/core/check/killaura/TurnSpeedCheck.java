package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;

import java.util.Arrays;

/**
 * AimH, third rule: a turning speed with a ceiling. Smoothing with a constant speed turns at most its setting per tick,
 * however far off the opponent is. A hand has no such ceiling: it turns faster the farther off the opponent is, and
 * flicks many times faster than its usual turn.
 */
final class TurnSpeedCheck {

    /** Turns judged together, and the new ones from one judgement to the next. */
    static final int WINDOW = 600;
    static final int STRIDE = 100;
    /** Degrees in a tick: less is no turn, but following a player or a shaking hand. */
    static final double MIN_TURN = 1.0D;
    static final int ATTACK_WINDOW = 20;
    /** The fast turns (all but 2 % are slower) are less than this many times the middle one. */
    static final double LIMIT = 2.5D;
    /**
     * Turns that began this many fast turns away from the opponent, at least {@link #MIN_FAR} of them: a ceiling would
     * cut them all. They are split at the middle distance.
     */
    static final double FAR = 1.5D;
    static final int MIN_FAR = 40;
    /** The farther half began at least this many times as far away as the nearer half (means). */
    static final double MIN_SPREAD = 1.6D;
    /** The farther half was less than this many times as fast as the nearer half (means). */
    static final double GROWTH = 1.1D;
    /** What a failure adds: at a threshold of 3.5 to 4 the second one confirms. */
    static final double WEIGHT = 2.25D;
    private static final int MIDDLE = WINDOW / 2;
    private static final int FAST = WINDOW * 98 / 100;
    private static final double MIN_DISTANCE = 1.0D;
    private static final double MAX_DISTANCE = 6.0D;
    private static final double UNKNOWN = -1.0D;

    private final SubCheck check = new SubCheck(CheckType.AIM_H);
    /** The last {@link #WINDOW} turns in fights, and how far off the opponent was before each (degrees). */
    private final float[] turns = new float[WINDOW];
    private final float[] angles = new float[WINDOW];
    private final float[] sorted = new float[WINDOW];
    // Of the last growth(): the turns far from the opponent, and the mean distance of the farther half of them.
    private int far;
    private double farthest;
    private long count;
    private long judged;
    private double lowest = Double.POSITIVE_INFINITY;

    private long tick;
    private long lastAttack = Long.MIN_VALUE / 2;
    /** The player attacked last. */
    private int opponent;
    private boolean havePrev;
    private float prevYaw;
    private float prevPitch;
    /** How far the opponent was off the crosshair at the end of the previous tick, or {@link #UNKNOWN}. */
    private double angle = UNKNOWN;

    /** Called once per tick-ending flying, with {@link TurnStartCheck#onTick}'s arguments. */
    void onTick(PlayerContext player, CheckSettings s, int attacked, boolean unknown, boolean forced, int gap,
                ViolationSink sink) {
        tick += 1L + gap;
        if (attacked >= 0) {
            opponent = attacked;
            lastAttack = tick;
        }
        SelfState self = player.self();
        boolean usable = s.enabled && tick - lastAttack <= ATTACK_WINDOW && self.hasLook() && self.hasPosition()
                && !unknown && !forced && !player.selfPossiblyRiding();
        float yaw = self.yaw();
        float pitch = self.pitch();
        if (usable && havePrev && angle != UNKNOWN) {
            double yawTurn = Math.IEEEremainder((double) yaw - prevYaw, 360.0D);
            double pitchTurn = (double) pitch - prevPitch;
            double turn = Math.sqrt(yawTurn * yawTurn + pitchTurn * pitchTurn);
            if (turn >= MIN_TURN) {
                add(player, s, turn, sink);
            }
        }
        havePrev = usable;
        prevYaw = yaw;
        prevPitch = pitch;
        angle = usable ? angleTo(player.entities().get(opponent), self) : UNKNOWN;
    }

    private static double angleTo(TrackedPlayer target, SelfState self) {
        if (target == null || target.branchCount() == 0 || target.degraded()) {
            return UNKNOWN;
        }
        double dx = target.branchX(0) - self.x();
        double dz = target.branchZ(0) - self.z();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < MIN_DISTANCE || distance > MAX_DISTANCE) {
            return UNKNOWN;
        }
        return Math.abs(Math.IEEEremainder(Math.toDegrees(Math.atan2(dz, dx)) - 90.0D - self.yaw(), 360.0D));
    }

    private void add(PlayerContext player, CheckSettings s, double turn, ViolationSink sink) {
        int slot = (int) (count++ % WINDOW);
        turns[slot] = (float) turn;
        angles[slot] = (float) angle;
        if (count >= WINDOW && count % STRIDE == 0) {
            judge(player, s, sink);
        }
    }

    private void judge(PlayerContext player, CheckSettings s, ViolationSink sink) {
        System.arraycopy(turns, 0, sorted, 0, WINDOW);
        Arrays.sort(sorted);
        double middle = sorted[MIDDLE];
        double fast = sorted[FAST];
        double growth = fast < LIMIT * middle ? growth(FAR * fast) : Double.NaN;
        judged++;
        if (growth < GROWTH) {
            check.failWeighted(player, s, sink, WEIGHT, GROWTH - growth, String.format("98%% of %d turns in fights were "
                    + "slower than %.1f deg per tick (half of them than %.1f), and %d turns to an opponent far off were "
                    + "no faster at %.0f deg (%.2f times the nearer half)", WINDOW, fast, middle, far, farthest, growth));
        } else {
            check.pass(s);
        }
        if (growth < lowest) {
            lowest = growth;
        }
    }

    /**
     * How many times as fast the farther half of the turns that began at least {@code from} degrees off was as the nearer
     * half; NaN if they are too few or lie too close together to say.
     */
    private double growth(double from) {
        far = 0;
        for (float a : angles) {
            if (a >= from) {
                sorted[far++] = a;
            }
        }
        if (far < MIN_FAR) {
            return Double.NaN;
        }
        Arrays.sort(sorted, 0, far);
        float split = sorted[far / 2];
        double nearAngles = 0.0D;
        double nearTurns = 0.0D;
        double farAngles = 0.0D;
        double farTurns = 0.0D;
        int near = 0;
        for (int i = 0; i < WINDOW; i++) {
            if (angles[i] >= split) {
                farAngles += angles[i];
                farTurns += turns[i];
            } else if (angles[i] >= from) {
                nearAngles += angles[i];
                nearTurns += turns[i];
                near++;
            }
        }
        if (near == 0) {
            return Double.NaN;
        }
        double weight = (double) near / (far - near);
        farthest = farAngles / (far - near);
        return farAngles * weight >= MIN_SPREAD * nearAngles ? farTurns * weight / nearTurns : Double.NaN;
    }

    SubCheck check() {
        return check;
    }

    /** Windows of turns judged. */
    long judged() {
        return judged;
    }

    /** How little the speed grew with the distance in any window with a ceiling (research), or infinity. */
    double lowest() {
        return lowest;
    }
}
