package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.check.velocity.MotionView;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Block clicks of a 1.13+ client that only the swimming pose's eye (0.4) explains: any sprinting client may swim as far
 * as its packets tell, so ScaffoldA, B and C ask the main thread for water around it ({@link MotionView#upright}), as
 * Reach and Hitbox do for their hits, and judge the click without that eye if there was none.
 *
 * <p>One writer (the network thread: {@link #add}, {@link #take}) and one answering thread ({@link #answer}, the main
 * thread's drains). A slot belongs to the network thread until its state is {@link #ASKED}, then to the main thread until
 * it is answered; the state's volatile writes hand its values over. No allocation after the constructor.
 */
final class SwimClicks {

    /** Clicks waiting at once; one more counts as a swimmer's (no detection, never a false flag). */
    static final int SIZE = 16;
    private static final int FREE = 0;
    private static final int ASKED = 1;
    private static final int SWAM = 2;
    private static final int UPRIGHT = 3;

    private final double[] feetX = new double[SIZE];
    private final double[] feetY = new double[SIZE];
    private final double[] feetZ = new double[SIZE];
    private final long[] acked = new long[SIZE];
    private final AtomicIntegerArray states = new AtomicIntegerArray(SIZE);
    private final AtomicInteger asked = new AtomicInteger();
    private int first;
    private int count;

    /** Of the click {@link #take} gave: the check it is for (0-2: A, B, C), how far off it was upright, and its block. */
    final int[] check = new int[SIZE];
    final double[] miss = new double[SIZE];
    final int[] blockX = new int[SIZE];
    final int[] blockY = new int[SIZE];
    final int[] blockZ = new int[SIZE];

    /** Network thread: the slot for a click made from feet at {@code x, y, z}, or -1 when {@link #SIZE} already wait. */
    int add(double x, double y, double z, long ackedSequence) {
        if (count == SIZE) {
            return -1;
        }
        int i = (first + count++) % SIZE;
        feetX[i] = x;
        feetY[i] = y;
        feetZ[i] = z;
        acked[i] = ackedSequence;
        return i;
    }

    /** Network thread: slot {@code i} is filled; the main thread may answer it. */
    void ask(int i) {
        states.set(i, ASKED);
        asked.incrementAndGet();
    }

    /** Network thread: the oldest click if it is answered, or -1; {@link #upright} says how. */
    int take() {
        if (count == 0 || states.get(first) == ASKED) {
            return -1;
        }
        int i = first;
        first = (first + 1) % SIZE;
        count--;
        return i;
    }

    /** Network thread, after {@link #take}: the client stood where no water was. */
    boolean upright(int i) {
        boolean upright = states.get(i) == UPRIGHT;
        states.set(i, FREE);
        return upright;
    }

    /** Any thread: whether a click waits for {@link #answer}. */
    boolean waiting() {
        return asked.get() > 0;
    }

    /** Main thread: answers every waiting click. */
    void answer(MotionView world) {
        for (int i = 0; i < SIZE; i++) {
            if (states.get(i) != ASKED) {
                continue;
            }
            boolean upright = false;
            try {
                upright = world.upright(feetX[i], feetY[i], feetZ[i], acked[i]);
            } finally {
                asked.decrementAndGet();
                states.set(i, upright ? UPRIGHT : SWAM);
            }
        }
    }
}
