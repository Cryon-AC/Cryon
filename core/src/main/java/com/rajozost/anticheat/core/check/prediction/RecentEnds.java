package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.MovementPredictor;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

/** The predicted end of the last few ticks, by tick. */
final class RecentEnds {

    private static final int STATES = 4;
    private final long[] tick = {-1L, -1L, -1L, -1L};
    private final double[] x = new double[STATES];
    private final double[] y = new double[STATES];
    private final double[] z = new double[STATES];
    private final double[] motionX = new double[STATES];
    private final double[] motionY = new double[STATES];
    private final double[] motionZ = new double[STATES];
    private final boolean[] ground = new boolean[STATES];

    /** Tick {@code j} ended as {@code p} predicted. */
    void keep(long j, MovementPredictor p) {
        int i = (int) (j % STATES);
        tick[i] = j;
        x[i] = p.predictedX();
        y[i] = p.predictedY();
        z[i] = p.predictedZ();
        motionX[i] = p.predictedMotionX();
        motionY[i] = p.predictedMotionY();
        motionZ[i] = p.predictedMotionZ();
        ground[i] = p.predictedOnGround();
    }

    /** The model does not know where tick {@code j} ended. */
    void forget(long j) {
        tick[(int) (j % STATES)] = -1L;
    }

    /** Puts {@code g} where tick {@code j} ended. False if that is not known. */
    boolean restore(long j, PlayerPhysics g) {
        int i = (int) (j % STATES);
        if (j < 0L || tick[i] != j) {
            return false;
        }
        g.x = x[i];
        g.y = y[i];
        g.z = z[i];
        g.motionX = motionX[i];
        g.motionY = motionY[i];
        g.motionZ = motionZ[i];
        g.onGround = ground[i];
        return true;
    }
}
