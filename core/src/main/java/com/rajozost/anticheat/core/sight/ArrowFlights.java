package com.rajozost.anticheat.core.sight;

import java.util.Arrays;

/**
 * The arrows a client was last told of, flown as it flies them (0.99 of the speed kept and 0.05 of a fall added a tick), so
 * that the arrow path blocker's cube is never in the way of one: they bounce off it on that client's screen. Blocks are
 * not looked at. Each is where the client has flown it for certain: it starts with the first tick after the client's answer
 * to a transaction written behind the arrow, so a game that stands still keeps it where it is. One thread; allocates nothing.
 */
public final class ArrowFlights {

    private static final int ARROWS = 32;
    private static final int FIELDS = 6;
    /** By then an arrow is stuck, or far away. */
    private static final int OLD = 60;
    private static final int SAMPLES = 4;
    /** Half an arrow, vanilla's 0.3 around what it hits, and what the server rounds off its speed. */
    private static final double NEAR = 1D;

    /** Position and speed of each. */
    private final double[] at = new double[ARROWS * FIELDS];
    private final int[] age = new int[ARROWS];
    /** The last transaction written before it. */
    private final long[] sent = new long[ARROWS];
    private int next;
    private int flying;

    public ArrowFlights() {
        clear();
    }

    public void clear() {
        Arrays.fill(age, OLD);
        flying = 0;
    }

    /** The oldest gives way to it. {@code sequence}: the last transaction written before it. */
    public void add(long sequence, double x, double y, double z, double speedX, double speedY, double speedZ) {
        int i = next * FIELDS;
        flying += age[next] == OLD ? 1 : 0;
        age[next] = 0;
        sent[next] = sequence;
        next = (next + 1) % ARROWS;
        at[i] = x;
        at[i + 1] = y;
        at[i + 2] = z;
        at[i + 3] = speedX;
        at[i + 4] = speedY;
        at[i + 5] = speedZ;
    }

    /** The client ran a tick after it answered {@code acked}. */
    public void tick(long acked) {
        for (int a = 0; flying > 0 && a < ARROWS; a++) {
            if (age[a] == OLD || acked <= sent[a]) {
                continue;
            }
            int i = a * FIELDS;
            age[a]++;
            at[i] += at[i + 3];
            at[i + 1] += at[i + 4];
            at[i + 2] += at[i + 5];
            at[i + 3] *= 0.99D;
            at[i + 4] = at[i + 4] * 0.99D - 0.05D;
            at[i + 5] *= 0.99D;
            flying -= age[a] == OLD ? 1 : 0;
        }
    }

    /** Whether one of them may meet {@code cube} in its next {@code ticks}. */
    public boolean meet(PathCube cube, int ticks) {
        for (int a = 0; flying > 0 && a < ARROWS; a++) {
            if (age[a] < OLD && meets(a * FIELDS, cube, ticks)) {
                return true;
            }
        }
        return false;
    }

    private boolean meets(int i, PathCube cube, int ticks) {
        double x = at[i];
        double y = at[i + 1];
        double z = at[i + 2];
        double dx = at[i + 3];
        double dy = at[i + 4];
        double dz = at[i + 5];
        for (int tick = 0; tick < ticks; tick++) {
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
