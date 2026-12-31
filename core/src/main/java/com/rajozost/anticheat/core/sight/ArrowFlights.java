package com.rajozost.anticheat.core.sight;

import java.util.Arrays;

/**
 * The arrows a client was last told of, flown as it flies them (0.99 of the speed kept and 0.05 of a fall added a tick), so
 * that the arrow path blocker's cube is never in the way of one: they bounce off it on that client's screen. Blocks are
 * not looked at. One thread; allocates nothing.
 */
public final class ArrowFlights {

    private static final int ARROWS = 32;
    private static final int FIELDS = 6;
    /** The client may read a packet this many ticks later than the arrow's spawn, compared with the server's ticks. */
    private static final int LATE = 3;
    /** An arrow that meets the cube within this many ticks is in its way. */
    private static final int AHEAD = 10;
    /** By then an arrow is stuck, or far away. */
    private static final int OLD = 60;
    private static final int SAMPLES = 4;
    /** Half an arrow, vanilla's 0.3 around what it hits, and what the server rounds off its speed. */
    private static final double NEAR = 1D;

    /** Position and speed of each. */
    private final double[] at = new double[ARROWS * FIELDS];
    private final int[] age = new int[ARROWS];
    private int next;
    private int flying;

    public ArrowFlights() {
        clear();
    }

    public void clear() {
        Arrays.fill(age, OLD);
        flying = 0;
    }

    /** The oldest gives way to it. */
    public void add(double x, double y, double z, double speedX, double speedY, double speedZ) {
        int i = next * FIELDS;
        flying += age[next] == OLD ? 1 : 0;
        age[next] = 0;
        next = (next + 1) % ARROWS;
        at[i] = x;
        at[i + 1] = y;
        at[i + 2] = z;
        at[i + 3] = speedX;
        at[i + 4] = speedY;
        at[i + 5] = speedZ;
    }

    /** A server tick passed. */
    public void tick() {
        for (int a = 0; flying > 0 && a < ARROWS; a++) {
            if (age[a] == OLD) {
                continue;
            }
            int i = a * FIELDS;
            if (++age[a] > LATE) {
                at[i] += at[i + 3];
                at[i + 1] += at[i + 4];
                at[i + 2] += at[i + 5];
                at[i + 3] *= 0.99D;
                at[i + 4] = at[i + 4] * 0.99D - 0.05D;
                at[i + 5] *= 0.99D;
            }
            flying -= age[a] == OLD ? 1 : 0;
        }
    }

    /** Whether one of them may meet {@code cube} soon. */
    public boolean meet(PathCube cube) {
        for (int a = 0; flying > 0 && a < ARROWS; a++) {
            if (age[a] < OLD && meets(a * FIELDS, cube)) {
                return true;
            }
        }
        return false;
    }

    private boolean meets(int i, PathCube cube) {
        double x = at[i];
        double y = at[i + 1];
        double z = at[i + 2];
        double dx = at[i + 3];
        double dy = at[i + 4];
        double dz = at[i + 5];
        for (int tick = 0; tick < LATE + AHEAD; tick++) {
            for (int s = 0; s < SAMPLES; s++) {
                if (cube.near(x, y, z, NEAR)) {
                    return true;
                }
                x += dx / SAMPLES;
                y += dy / SAMPLES;
                z += dz / SAMPLES;
            }
            dx *= 0.99D;
            dy = dy * 0.99D - 0.05D;
            dz *= 0.99D;
        }
        return false;
    }
}
