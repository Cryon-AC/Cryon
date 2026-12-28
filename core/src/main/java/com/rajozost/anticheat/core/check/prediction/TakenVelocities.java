package com.rajozost.anticheat.core.check.prediction;

/**
 * The last velocities the {@link VelocityQueue} let go of, in order, with the tick that took them: the ghost of a
 * setback may still have to apply one ({@link TargetRun#project}). A ring of fixed arrays.
 */
final class TakenVelocities {

    static final int MAX = 8;
    int head;
    int size;
    final long[] serial = new long[MAX];
    final long[] arrive = new long[MAX];
    final long[] nanos = new long[MAX];
    final double[] x = new double[MAX];
    final double[] y = new double[MAX];
    final double[] z = new double[MAX];
    final boolean[] adds = new boolean[MAX];
    final long[] tick = new long[MAX];

    /** The pending velocity {@code k} of {@code queue}, taken in {@code tick}. */
    void add(VelocityQueue queue, int k, long tick) {
        int r = (head + size) % MAX;
        if (size == MAX) {
            head = (head + 1) % MAX;
        } else {
            size++;
        }
        serial[r] = queue.serial[k];
        arrive[r] = queue.arrive[k];
        nanos[r] = queue.nanos[k];
        x[r] = queue.x[k];
        y[r] = queue.y[k];
        z[r] = queue.z[k];
        adds[r] = queue.adds[k];
        this.tick[r] = tick;
    }
}
