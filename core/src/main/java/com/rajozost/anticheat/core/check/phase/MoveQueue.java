package com.rajozost.anticheat.core.check.phase;

import java.util.Arrays;

/** The positions sent, in a fixed ring: the network thread writes, the main thread reads. No allocation per tick. */
final class MoveQueue {
    private static final int MAX_QUEUED = 256;

    // Guarded by the ring itself.
    private final double[] qx = new double[MAX_QUEUED];
    private final double[] qy = new double[MAX_QUEUED];
    private final double[] qz = new double[MAX_QUEUED];
    private final long[] qAcked = new long[MAX_QUEUED];
    private final long[] qNanos = new long[MAX_QUEUED];
    private final long[] qSentAcked = new long[MAX_QUEUED];
    private final long[] qSentNanos = new long[MAX_QUEUED];
    private final int[] qFlags = new int[MAX_QUEUED];
    /** With {@link SentMove#BACK} or {@link SentMove#SENT}; null for a client that is never put back. */
    private double[] qBack;
    /** A modern server's: the box is scaled, the step another height; null on 1.8.8. */
    private float[] qScale;
    private float[] qStep;
    private int head;
    private int size;
    private boolean overflowed;

    /** Network thread. {@code scale} and {@code step}: the client's in this tick. */
    synchronized void push(double x, double y, double z, long acked, long nanos, long sentAcked, long sentNanos,
                           int flags, double backX, double backY, double backZ, float scale, float step) {
        if (size == MAX_QUEUED) {
            // The main thread fell behind: start over from the next position.
            overflowed = true;
            size = 0;
        }
        int i = (head + size) % MAX_QUEUED;
        qx[i] = x;
        qy[i] = y;
        qz[i] = z;
        qAcked[i] = acked;
        qNanos[i] = nanos;
        qSentAcked[i] = sentAcked;
        qSentNanos[i] = sentNanos;
        qFlags[i] = overflowed ? flags | SentMove.RESET : flags;
        if ((flags & (SentMove.BACK | SentMove.SENT)) != 0) {
            if (qBack == null) {
                qBack = new double[3 * MAX_QUEUED];
            }
            qBack[3 * i] = backX;
            qBack[3 * i + 1] = backY;
            qBack[3 * i + 2] = backZ;
        }
        if (scale != 1.0F || step != 0.6F || qScale != null) {
            if (qScale == null) {
                qScale = new float[MAX_QUEUED];
                qStep = new float[MAX_QUEUED];
                Arrays.fill(qScale, 1.0F);
                Arrays.fill(qStep, 0.6F);
            }
            qScale[i] = scale;
            qStep[i] = step;
        }
        overflowed = false;
        size++;
    }

    /** Main thread: the oldest position, into {@code move}; false if there is none. */
    synchronized boolean take(SentMove move) {
        if (size == 0) {
            return false;
        }
        move.at(qx[head], qy[head], qz[head]);
        move.acked = qAcked[head];
        move.nanos = qNanos[head];
        move.sentAcked = qSentAcked[head];
        move.sentNanos = qSentNanos[head];
        move.flags = qFlags[head];
        move.passed();
        if (move.has(SentMove.BACK | SentMove.SENT)) {
            move.backX = qBack[3 * head];
            move.backY = qBack[3 * head + 1];
            move.backZ = qBack[3 * head + 2];
        }
        if (qScale != null) {
            move.scale = qScale[head];
            move.step = qStep[head];
        }
        head = (head + 1) % MAX_QUEUED;
        size--;
        return true;
    }

    /** Main thread: {@link SentMove#sentAcked} of the oldest position, as {@link MoveReader#answeredBefore}. */
    synchronized long answeredBefore(long now) {
        return size == 0 || now - qSentNanos[head] > MoveReader.HIDES_NANOS ? Long.MAX_VALUE : qSentAcked[head];
    }

    synchronized boolean isEmpty() {
        return size == 0;
    }
}
