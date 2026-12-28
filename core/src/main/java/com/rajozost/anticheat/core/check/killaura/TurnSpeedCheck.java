package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.check.SubCheck;

import java.util.Arrays;

/**
 * AimH, third rule: a turning speed with a ceiling. Smoothing with a constant speed turns at most its setting per tick,
 * however far off the opponent is. A hand has no such ceiling: it turns faster the farther off the opponent is, and
 * flicks many times faster than its usual turn.
 */
final class TurnSpeedCheck {

    /** Turns judged together, and the new ones from one judgement to the next; after a failure all of them are new. */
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

    private final SubCheck check;
    /** The last {@link #WINDOW} turns in fights, and how far off the opponent was before each (degrees). */
    private final float[] turns = new float[WINDOW];
    private final float[] angles = new float[WINDOW];
    private final float[] sorted = new float[WINDOW];
    // Of the last growth(): the turns far from the opponent, and the mean distance of the farther half of them.
    private int far;
    private double farthest;
    private long count;
    private double lowest = Double.POSITIVE_INFINITY;

    TurnSpeedCheck(SubCheck check) {
        this.check = check;
    }

    void onTick(AimTick t) {
        AimTick before = t.before();
        if (!t.turned() || !t.fighting(ATTACK_WINDOW) || !before.fighting(ATTACK_WINDOW) || !before.inRange()) {
            return;
        }
        double turn = Math.sqrt(t.yawTurn * t.yawTurn + t.pitchTurn * t.pitchTurn);
        if (turn < MIN_TURN) {
            return;
        }
        int slot = (int) (count++ % WINDOW);
        turns[slot] = (float) turn;
        angles[slot] = (float) Math.abs(before.offset);
        if (count >= WINDOW && count % STRIDE == 0) {
            judge(t);
        }
    }

    private void judge(AimTick t) {
        System.arraycopy(turns, 0, sorted, 0, WINDOW);
        Arrays.sort(sorted);
        double middle = sorted[MIDDLE];
        double fast = sorted[FAST];
        double growth = fast < LIMIT * middle ? growth(FAR * fast) : Double.NaN;
        check.judged++;
        if (growth < GROWTH) {
            check.failWeighted(t.player, WEIGHT, GROWTH - growth, String.format("98%% of %d turns in fights were"
                    + " slower than %.1f deg per tick (half of them than %.1f), and %d turns to an opponent far off"
                    + " were no faster at %.0f deg (%.2f times the nearer half)", WINDOW, fast, middle, far, farthest,
                    growth));
            count = 0L; // the next one needs turns of its own
        } else {
            check.pass();
        }
        if (growth < lowest) {
            lowest = growth;
        }
    }

    /**
     * How many times as fast the farther half of the turns that began at least {@code from} degrees off was as the
     * nearer half; NaN if they are too few or lie too close together to say.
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

    /** How little the speed grew with the distance in any window with a ceiling (tests), or infinity. */
    double lowest() {
        return lowest;
    }
}
