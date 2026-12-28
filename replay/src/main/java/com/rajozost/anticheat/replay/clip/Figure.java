package com.rajozost.anticheat.replay.clip;

import java.util.Arrays;

/** One player in a {@link FightClip}: where it was, where it looked and what it did in each frame. */
public final class Figure {

    /** It is there in this frame. */
    public static final int SHOWN = 1;
    public static final int SWING = 2;
    public static final int HURT = 4;
    /** The flagged player attacked it. */
    public static final int ATTACKED = 8;

    /** The trace's entity id; -1 for the flagged player. */
    public final int id;
    private double[] x = new double[256];
    private double[] y = new double[256];
    private double[] z = new double[256];
    private float[] yaw = new float[256];
    private float[] pitch = new float[256];
    private byte[] what = new byte[256];
    /** The entity's watcher flags: 2 sneaking, 8 sprinting, 16 using an item. */
    private byte[] pose = new byte[256];

    Figure(int id) {
        this.id = id;
    }

    void put(int frame, double px, double py, double pz, float toYaw, float toPitch, int did, int posed) {
        room(frame + 1);
        x[frame] = px;
        y[frame] = py;
        z[frame] = pz;
        yaw[frame] = toYaw;
        pitch[frame] = toPitch;
        what[frame] = (byte) did;
        pose[frame] = (byte) posed;
    }

    private void room(int frames) {
        if (frames <= x.length) {
            return;
        }
        int n = Math.max(frames, x.length * 2);
        x = Arrays.copyOf(x, n);
        y = Arrays.copyOf(y, n);
        z = Arrays.copyOf(z, n);
        yaw = Arrays.copyOf(yaw, n);
        pitch = Arrays.copyOf(pitch, n);
        what = Arrays.copyOf(what, n);
        pose = Arrays.copyOf(pose, n);
    }

    /** The look of frames before the first known one: a player who stands still sends none. */
    void lookBefore(int end, float toYaw, float toPitch) {
        room(end);
        Arrays.fill(yaw, 0, end, toYaw);
        Arrays.fill(pitch, 0, end, toPitch);
    }

    /** Only frames {@code from} to {@code to} (exclusive), counted from 0. */
    Figure cut(int from, int to) {
        room(to);
        Figure f = new Figure(id);
        f.x = Arrays.copyOfRange(x, from, to);
        f.y = Arrays.copyOfRange(y, from, to);
        f.z = Arrays.copyOfRange(z, from, to);
        f.yaw = Arrays.copyOfRange(yaw, from, to);
        f.pitch = Arrays.copyOfRange(pitch, from, to);
        f.what = Arrays.copyOfRange(what, from, to);
        f.pose = Arrays.copyOfRange(pose, from, to);
        return f;
    }

    /** How many frames from {@code from} to {@code to} (exclusive) have {@code bit}. */
    int count(int bit, int from, int to) {
        int n = 0;
        for (int i = from; i < Math.min(to, what.length); i++) {
            n += (what[i] & bit) != 0 ? 1 : 0;
        }
        return n;
    }

    public boolean has(int frame, int bit) {
        return frame < what.length && (what[frame] & bit) != 0;
    }

    public double x(int frame) {
        return x[frame];
    }

    public double y(int frame) {
        return y[frame];
    }

    public double z(int frame) {
        return z[frame];
    }

    public float yaw(int frame) {
        return yaw[frame];
    }

    public float pitch(int frame) {
        return pitch[frame];
    }

    public int pose(int frame) {
        return pose[frame] & 0xFF;
    }

    /** The least horizontal distance to {@code other}, squared, while both are there; infinite if they never are. */
    double nearest(Figure other, int from, int to) {
        double least = Double.POSITIVE_INFINITY;
        for (int i = from; i < to; i++) {
            if (has(i, SHOWN) && other.has(i, SHOWN)) {
                double dx = x[i] - other.x[i];
                double dz = z[i] - other.z[i];
                least = Math.min(least, dx * dx + dz * dz);
            }
        }
        return least;
    }
}
