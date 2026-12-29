package com.rajozost.anticheat.core.tracking;

import static com.rajozost.anticheat.core.tracking.QueueRows.COUNT;
import static com.rajozost.anticheat.core.tracking.QueueRows.FLAGS;
import static com.rajozost.anticheat.core.tracking.QueueRows.FRESH;
import static com.rajozost.anticheat.core.tracking.QueueRows.OFF_PATH;
import static com.rajozost.anticheat.core.tracking.QueueRows.SLACK;
import static com.rajozost.anticheat.core.tracking.QueueRows.SR;
import static com.rajozost.anticheat.core.tracking.QueueRows.SX;
import static com.rajozost.anticheat.core.tracking.QueueRows.SY;
import static com.rajozost.anticheat.core.tracking.QueueRows.SZ;
import static com.rajozost.anticheat.core.tracking.QueueRows.UNSEEN;
import static com.rajozost.anticheat.core.tracking.WeightRows.ERROR;
import static com.rajozost.anticheat.core.tracking.WeightRows.HOLDS;
import static com.rajozost.anticheat.core.tracking.WeightRows.LEAST;
import static com.rajozost.anticheat.core.tracking.WeightRows.LEFT;
import static com.rajozost.anticheat.core.tracking.WeightRows.TICKS;
import static com.rajozost.anticheat.core.tracking.WeightRows.TOTAL;

/**
 * {@code startImmediately} of a 26.4+ server's steps, for {@link WeightRows}: true for an entity that was hit or pushed
 * since the last update ({@code Entity.needsSync}). The client drops what it has not walked and goes on from where it
 * shows the entity ({@code SteppedInterpolationHandler.startInterpolating}). So all clients of a row have the same
 * timing again; what may differ is where each of them starts.
 */
final class Restarts {

    /**
     * Flag of a row whose clients start their first step from anywhere in the ball: it closes on that step's end as the
     * step is walked.
     */
    static final int CLOSING = 8;

    private Restarts() {
    }

    static boolean closing(double[] w, int o) {
        return ((int) w[o + FLAGS] & CLOSING) != 0;
    }

    /** The first step is walked {@code a} further: whether the row's ball goes along, smaller then. */
    static boolean closes(double[] w, int o, double a) {
        if (!closing(w, o)) {
            return false;
        }
        w[o + SR] *= 1.0D - a;
        return true;
    }

    /** {@code cancel}: the steps are gone, and the next one starts where each client is. */
    static void startOver(QueueRows.Scratch s, int o) {
        double[] w = s.work;
        int flags = (int) w[o + FLAGS];
        if ((flags & UNSEEN) != 0) {
            WeightRows.anyTiming(w, o);
        }
        if ((flags & OFF_PATH) == 0 && (w[o + SR] >= 0.0D || !WeightRows.exact(w, o))) {
            WeightRows.shown(w, o, s.ball);
            System.arraycopy(s.ball, 0, w, o + SX, 4);
            flags |= CLOSING;
        }
        w[o + FLAGS] = flags;
        w[o + COUNT] = 0.0D;
        w[o + ERROR] = 0.0D;
        w[o + HOLDS] = 0.0D;
        timing(w, o, 0.0D, 0.0D, 0.0D);
    }

    /**
     * Updates {@code u} to {@code last} are such a packet that ends where the row's clients are headed already: some
     * ignore it, others start over, with its steps or with one. All of it is fog until that end.
     */
    static void inFog(UpdateQueue queue, QueueRows.Scratch s, int o, long u, long last, int n) {
        double[] w = s.work;
        double[] ball = s.ball;
        QueueRows.ball(ball, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]));
        WeightRows.pathInto(ball, w, o, (int) w[o + COUNT]);
        ball[3] += w[o + ERROR];
        float ticks = 0.0F;
        for (long v = u; v <= last; v++) {
            QueueRows.grow(ball, queue.updateX(v), queue.updateY(v), queue.updateZ(v), 0.0D);
            ticks += queue.updateTicks(v);
        }
        System.arraycopy(ball, 0, w, o + SX, 4);
        double most = Math.max(w[o + TOTAL], Math.max(ticks, n));
        QueueRows.step(w, o, 0, queue.updateX(last), queue.updateY(last), queue.updateZ(last), most);
        w[o + COUNT] = 1.0D;
        w[o + ERROR] = 0.0D;
        w[o + HOLDS] = 0.0D;
        w[o + FLAGS] = (int) w[o + FLAGS] & ~(CLOSING | FRESH | OFF_PATH);
        timing(w, o, most, TICKS, w[o + LEFT] == 0.0D ? TICKS : w[o + LEAST]);
    }

    /** Clients with up to {@code total} left to walk, in {@code least} to {@code left} ticks. */
    private static void timing(double[] w, int o, double total, double left, double least) {
        w[o + TOTAL] = total;
        w[o + SLACK] = total;
        w[o + LEFT] = left;
        w[o + LEAST] = least;
    }
}
