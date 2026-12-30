package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.version.SwimPose;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;

/**
 * Block clicks and digs of a 1.9+ client that only the eye of a lower pose than its packets say explains ({@link
 * SwimPose}): as far as those tell, any sprinting 1.13+ client may swim, and where a block leaves no room a 1.14+ one
 * crouches or lies by itself and an older one stays as low as it was. The check asks the main thread what stood around the player and judges the click without that
 * eye if the pose was not possible, as Reach and Hitbox do for their hits.
 *
 * <p>One writer (the network thread: {@link #add}, {@link #take}) and one answering thread ({@link #answer}, the main
 * thread's drains). A slot belongs to the network thread until its state is {@link #ASKED}, then to the main thread until
 * it is answered; the state's volatile writes hand its values over. No allocation after the constructor.
 */
public final class PoseClicks {

    /** The blocks around the player. */
    public interface World {
        /** {@link SwimPose#lowest} on the blocks the client had at {@code ackedSequence}. */
        int lowestPose(double x, double y, double z, boolean maySwim, double slack, long ackedSequence);

        /** The same for an attack, of which a modern server's blocks ask more. */
        default int lowestPose(Stance s) {
            return lowestPose(s.x, s.y, s.z, s.maySwim, s.slack, s.ackedSequence);
        }
    }

    /** Clicks waiting at once; one more is not judged (no detection, never a false flag). */
    public static final int SIZE = 16;
    private static final int FREE = 0;
    private static final int ASKED = 1;
    private static final int POSSIBLE = 2;
    private static final int IMPOSSIBLE = 3;

    private final double[] feetX = new double[SIZE];
    private final double[] feetY = new double[SIZE];
    private final double[] feetZ = new double[SIZE];
    private final double[] slack = new double[SIZE];
    private final boolean[] maySwim = new boolean[SIZE];
    private final int[] pose = new int[SIZE];
    private final long[] acked = new long[SIZE];
    /** An attack's, or null. */
    private final Stance[] stances = new Stance[SIZE];
    private final AtomicIntegerArray states = new AtomicIntegerArray(SIZE);
    private final AtomicInteger asked = new AtomicInteger();
    private int first;
    private int count;

    /** Of the click {@link #take} gave: the check it is for, how far off it was from the poses the packets say, its block. */
    public final int[] check = new int[SIZE];
    public final double[] miss = new double[SIZE];
    public final int[] blockX = new int[SIZE];
    public final int[] blockY = new int[SIZE];
    public final int[] blockZ = new int[SIZE];
    public final int[] face = new int[SIZE];
    /** What the violation says, or null. */
    public final String[] detail = new String[SIZE];

    /**
     * Network thread: the slot for a click from feet at {@code x, y, z}, at most {@code slack} off, that needs {@code
     * pose}; or -1 when {@link #SIZE} already wait. Fill the slot, then {@link #ask}.
     */
    public int add(double x, double y, double z, double slack, int pose, boolean maySwim, long ackedSequence) {
        if (count == SIZE) {
            return -1;
        }
        int i = (first + count++) % SIZE;
        feetX[i] = x;
        feetY[i] = y;
        feetZ[i] = z;
        this.slack[i] = slack;
        this.pose[i] = pose;
        this.maySwim[i] = maySwim;
        acked[i] = ackedSequence;
        stances[i] = null;
        return i;
    }

    /** {@link #add} for an attack from there. */
    public int add(Stance from, int pose) {
        int i = add(from.x, from.y, from.z, from.slack, pose, from.maySwim, from.ackedSequence);
        if (i >= 0) {
            stances[i] = from;
        }
        return i;
    }

    /** Network thread: slot {@code i} is filled; the main thread may answer it. */
    public void ask(int i) {
        states.set(i, ASKED);
        asked.incrementAndGet();
    }

    /** Network thread: the oldest click if it is answered, or -1; {@link #possible} says how. */
    public int take() {
        if (count == 0 || states.get(first) == ASKED) {
            return -1;
        }
        int i = first;
        first = (first + 1) % SIZE;
        count--;
        return i;
    }

    /** Network thread, after {@link #take}: the client can have had the lower pose. */
    public boolean possible(int i) {
        boolean possible = states.get(i) == POSSIBLE;
        states.set(i, FREE);
        return possible;
    }

    /** Any thread: whether a click waits for {@link #answer}. */
    public boolean waiting() {
        return asked.get() > 0;
    }

    /** Main thread: answers every waiting click; {@code world} null: not known any more, each pose was possible. */
    public void answer(World world) {
        for (int i = 0; i < SIZE; i++) {
            if (states.get(i) != ASKED) {
                continue;
            }
            boolean possible = true;
            try {
                possible = world == null || lowest(world, i) >= pose[i];
            } finally {
                asked.decrementAndGet();
                states.set(i, possible ? POSSIBLE : IMPOSSIBLE);
            }
        }
    }

    private int lowest(World world, int i) {
        return stances[i] != null ? world.lowestPose(stances[i])
                : world.lowestPose(feetX[i], feetY[i], feetZ[i], maySwim[i], slack[i], acked[i]);
    }
}
