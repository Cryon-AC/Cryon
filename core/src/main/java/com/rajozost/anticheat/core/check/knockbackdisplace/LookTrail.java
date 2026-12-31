package com.rajozost.anticheat.core.check.knockbackdisplace;

import com.rajozost.anticheat.core.util.Angles;

/** The looks the player's last ticks ended with; 0 is the tick that just ended. Not thread-safe; no allocation. */
final class LookTrail {

    /** A power of two. */
    private static final int SIZE = 16;
    /** Two ticks whose packets come closer together than this may be one frame's. */
    private static final long APART = 25_000_000L;
    /** Ticks for which such a pair speaks of the frame rate: at 19 fps every 20th tick is one. */
    private static final int SLOW_KEPT = 40;

    private final float[] yaws = new float[SIZE];
    private final float[] pitches = new float[SIZE];
    private final long[] arrivals = new long[SIZE];
    /** The most ticks up to each packet since the one before it: 1 unless the client leaves out idle ticks. */
    private final int[] spans = new int[SIZE];
    /** The look was the player's own: not the server's, nor through another entity. */
    private final boolean[] own = new boolean[SIZE];
    private long ticks;
    /** The tick that last may have been the second of one frame. */
    private long lastPair = -SLOW_KEPT;

    void add(float yaw, float pitch, long nanos, int span, boolean ownLook) {
        int i = (int) (ticks++ & (SIZE - 1));
        yaws[i] = yaw;
        pitches[i] = pitch;
        arrivals[i] = nanos;
        spans[i] = span;
        own[i] = ownLook;
        if (known(1) && nanos - arrivals[at(1)] < APART && yaw == yaw(1) && pitch == pitch(1)) {
            lastPair = ticks;
        }
    }

    private int at(int back) {
        return (int) (ticks - 1L - back) & (SIZE - 1);
    }

    private boolean known(int back) {
        return back < SIZE && back < ticks;
    }

    /** True if the look of {@code back} ticks ago is known and the player's own. */
    boolean own(int back) {
        return known(back) && own[at(back)];
    }

    float yaw(int back) {
        return yaws[at(back)];
    }

    float pitch(int back) {
        return pitches[at(back)];
    }

    int span(int back) {
        return spans[at(back)];
    }

    /** How far tick {@code back} turned to the side, the short way round. */
    double turn(int back) {
        return Angles.wrap((double) yaw(back) - (double) yaw(back + 1));
    }

    /** Nanoseconds between the packets of tick {@code back} and of the one two before it, infinite if not known. */
    double sinceTwoBefore(int back) {
        return known(back + 2) ? arrivals[at(back)] - arrivals[at(back + 2)] : Double.POSITIVE_INFINITY;
    }

    /**
     * True if the client may run at under 20 fps: two of its last ticks came together and with the same look, as those of
     * one frame do. Any flick is one step then.
     */
    boolean slowFrames() {
        return ticks - lastPair <= SLOW_KEPT;
    }
}
