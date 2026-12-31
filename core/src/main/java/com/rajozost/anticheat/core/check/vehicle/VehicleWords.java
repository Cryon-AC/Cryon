package com.rajozost.anticheat.core.check.vehicle;

import java.util.Arrays;

/**
 * What the server told of the steered vehicle and the client has not surely handled: motions it set, and places it put the
 * vehicle back to, each answered with that place. Network thread, bounded.
 */
final class VehicleWords {

    /** Motions followed at once; with more the next moves are not judged. */
    static final int PENDING = 4;
    /** Corrections not answered yet: the server may send one for each move, all through a round trip. */
    private static final int BACKS = 40;
    /** The client answers a correction with the position it was given; within this it does not move at all (1.21.2+). */
    private static final double ANSWER_SLACK = 1.0E-5D;

    private final long[] motionSeq = new long[PENDING];
    private final double[] motion = new double[PENDING * 3];
    private int motions;
    /** Motions up to here did not fit: no move is judged until one after the client certainly had them. */
    private long motionLostSeq = Long.MIN_VALUE;

    private final long[] backSeq = new long[BACKS];
    private final double[] back = new double[BACKS * 3];
    /** Perhaps answered by a tick's own move, or dropped by a client that did not steer or got off: no answer need follow. */
    private final boolean[] backSeen = new boolean[BACKS];
    private int backs;
    /**
     * Corrections up to here did not fit, or the server teleported the vehicle: no move is judged before the client has
     * had them all.
     */
    private long backsLostSeq = Long.MIN_VALUE;

    /** The client gets off, or onto another one: it may still answer what it was told before that. */
    void left() {
        motions = 0;
        motionLostSeq = Long.MIN_VALUE;
        Arrays.fill(backSeen, 0, backs, true);
    }

    void motion(long sent, double x, double y, double z) {
        if (motions == PENDING) {
            motionLostSeq = sent;
            return;
        }
        motionSeq[motions] = sent;
        put(motion, motions++, x, y, z);
    }

    void back(long sent, double x, double y, double z) {
        if (backs == BACKS) {
            lose(sent);
            return;
        }
        backSeq[backs] = sent;
        backSeen[backs] = false;
        put(back, backs++, x, y, z);
    }

    /** Where the vehicle is, is not known until the client has handled everything up to {@code sent}. */
    void lose(long sent) {
        backs = 0;
        backsLostSeq = sent;
    }

    boolean lost(long acked) {
        return acked <= backsLostSeq;
    }

    boolean motionsLost() {
        return motionLostSeq != Long.MIN_VALUE;
    }

    private static void put(double[] to, int i, double x, double y, double z) {
        to[i * 3] = x;
        to[i * 3 + 1] = y;
        to[i * 3 + 2] = z;
    }

    /** The correction this move may be the answer to, or -1. */
    int answered(double x, double y, double z, long acked) {
        for (int i = 0; i < backs && acked >= backSeq[i]; i++) {
            if (Math.abs(back[i * 3] - x) <= ANSWER_SLACK && Math.abs(back[i * 3 + 1] - y) <= ANSWER_SLACK
                    && Math.abs(back[i * 3 + 2] - z) <= ANSWER_SLACK) {
                return i;
            }
        }
        return -1;
    }

    void seen(int i) {
        backSeen[i] = true;
    }

    /** A tick in which the client did not steer: it drops the corrections it gets then. */
    void unsteered(long acked) {
        for (int i = 0; i < backs && acked >= backSeq[i]; i++) {
            backSeen[i] = true;
        }
    }

    /** Whether the client has surely had the oldest correction. */
    boolean overdue(long acked) {
        return backs > 0 && acked > backSeq[0];
    }

    boolean excused() {
        return backSeen[0];
    }

    void dropBacks(int n) {
        backs -= n;
        System.arraycopy(backSeq, n, backSeq, 0, backs);
        System.arraycopy(backSeen, n, backSeen, 0, backs);
        System.arraycopy(back, n * 3, back, 0, backs * 3);
    }

    /** Adds the motions the client may have taken before a move that had answered {@code acked}. */
    void copyTo(VehicleMove move, long acked) {
        for (int i = 0; i < motions && acked >= motionSeq[i]; i++) {
            System.arraycopy(motion, i * 3, move.motions, move.count * 3, 3);
            move.count++;
        }
    }

    /** Motions the client certainly had handled before this tick are part of its displacement now. */
    void settle(long acked) {
        int n = 0;
        while (n < motions && acked > motionSeq[n]) {
            n++;
        }
        if (n > 0) {
            motions -= n;
            System.arraycopy(motionSeq, n, motionSeq, 0, motions);
            System.arraycopy(motion, n * 3, motion, 0, motions * 3);
        }
        if (acked > motionLostSeq) {
            motionLostSeq = Long.MIN_VALUE;
        }
    }
}
