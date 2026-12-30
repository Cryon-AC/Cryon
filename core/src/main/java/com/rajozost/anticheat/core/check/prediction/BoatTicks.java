package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.StillWater;
import com.rajozost.anticheat.core.tracking.Boats;
import com.rajozost.anticheat.core.tracking.SolidBoxes;

/**
 * The boats near a client in each of its queued ticks ({@link TickQueue}), as {@link Boats} had them then, or on a
 * modern server those at rest: written on the network thread, read on the main thread, both under the ring's lock.
 * Storage only once a boat came near.
 */
final class BoatTicks {

    /** Boats kept for a tick, the nearest ones; of the others only how near the first one is. */
    static final int PER_TICK = 8;
    /** How near a boat's place counts: half its width and the player's, a tick's move, and room. */
    private static final double NEAR = 6.0D;
    /** How far one whose place is lost may be from the server's. */
    private static final double LOST_REACH = 1.0D;
    /** min and max x, y, z of its box, then of its path. */
    private static final int BOX = 12;

    private static final int EXACT = 1;
    private static final int LOST = 2;
    /** {@link #EXACT}, but for rounding. */
    private static final int MOVING = 3;

    private int[] count;
    private int[] ids;
    private int[] kind;
    private double[] boxes;
    /** How near the nearest boat not kept was. */
    private double[] others;
    private final double[] far = new double[PER_TICK];
    private final double[] box = new double[6];

    // Of the tick read last.
    private int read;
    private final int[] near = new int[PER_TICK];
    private final int[] nearKind = new int[PER_TICK];
    private double nearOther;
    private final double[] nearBox = new double[PER_TICK * BOX];
    /** Of those, the ones whose place on the client is known. */
    private final int[] placed = new int[PER_TICK];
    private BoxList solids;

    /** Notes the boats near {@code x, y, z} for the tick in slot {@code i}. */
    void write(int i, SolidBoxes boats, double x, double y, double z) {
        if (count == null) {
            if (!boats.any()) {
                return;
            }
            count = new int[TickQueue.MAX_QUEUED];
            others = new double[TickQueue.MAX_QUEUED];
            ids = new int[TickQueue.MAX_QUEUED * PER_TICK];
            kind = new int[TickQueue.MAX_QUEUED * PER_TICK];
            boxes = new double[TickQueue.MAX_QUEUED * PER_TICK * BOX];
        }
        int n = 0;
        double other = Double.POSITIVE_INFINITY;
        for (int s = boats.next(0, x, y, z, NEAR); s >= 0; s = boats.next(s + 1, x, y, z, NEAR)) {
            boats.copyBox(s, box, 0);
            double d = Math.max(Math.max(gap(x, 0), gap(y, 1)), gap(z, 2));
            int k = n;
            if (n == PER_TICK) {
                k = farthest();
                other = Math.min(other, Math.max(d, far[k]));
                if (d >= far[k]) {
                    continue;
                }
            } else {
                n++;
            }
            far[k] = d;
            int at = i * PER_TICK + k;
            ids[at] = boats.id(s);
            kind[at] = boats.exact(s) ? boats.moves(s) ? MOVING : EXACT : boats.lost(s) ? LOST : 0;
            System.arraycopy(box, 0, boxes, at * BOX, 6);
            boats.copyPath(s, boxes, at * BOX + 6);
        }
        count[i] = n;
        others[i] = other;
    }

    /** How far {@code at} is from {@link #box} along an axis. */
    private double gap(double at, int axis) {
        return Math.max(0.0D, Math.max(box[axis] - at, at - box[axis + 3]));
    }

    private int farthest() {
        int last = 0;
        for (int k = 1; k < PER_TICK; k++) {
            last = far[k] > far[last] ? k : last;
        }
        return last;
    }

    /** Takes the tick in slot {@code i} over to the main thread. */
    void load(int i) {
        read = count == null ? 0 : count[i];
        if (read > 0) {
            nearOther = others[i];
            System.arraycopy(ids, i * PER_TICK, near, 0, read);
            System.arraycopy(kind, i * PER_TICK, nearKind, 0, read);
            System.arraycopy(boxes, i * PER_TICK * BOX, nearBox, 0, read * BOX);
        }
    }

    /**
     * Gives the tick the boats whose place is known ({@link ClientTick#solids}), and tells the world which ones it need
     * not look for ({@link PredictionWorld#knownBoats}). True if another may be where the box from {@code minX} on is.
     */
    boolean meets(ClientTick t, PredictionWorld world, double minX, double minY, double minZ, double maxX, double maxY,
                  double maxZ) {
        t.solids = null;
        int known = 0;
        // Both hold the tick's place, so a boat this far from it is out of the box; one that is lost may be nearer.
        boolean meets = read > 0 && nearOther - LOST_REACH < Math.max(maxX - minX, Math.max(maxY - minY, maxZ - minZ));
        for (int k = 0; k < read; k++) {
            int b = k * BOX;
            double[] v = nearBox;
            if (nearKind[k] == LOST || !StillWater.still(world, v[b + 6], v[b + 7], v[b + 8], v[b + 9], v[b + 10],
                    v[b + 11])) {
                // The world has the server's; the client may still have one that is gone there.
                meets |= in(v, b, LOST_REACH, minX, minY, minZ, maxX, maxY, maxZ);
                continue;
            }
            if (nearKind[k] == EXACT || nearKind[k] == MOVING) {
                stands(t, b);
                if (nearKind[k] == MOVING) {
                    t.solids.markMoving();
                }
            } else {
                meets |= in(v, b, 0.0D, minX, minY, minZ, maxX, maxY, maxZ);
            }
            placed[known++] = near[k];
        }
        world.knownBoats(placed, known);
        return meets;
    }

    /** Gives the tick a modern client's boats at rest. True if there were too many to know them all. */
    boolean resting(ClientTick t) {
        for (int k = 0; k < read; k++) {
            stands(t, k * BOX);
        }
        return read > 0 && nearOther < Double.POSITIVE_INFINITY;
    }

    private void stands(ClientTick t, int b) {
        if (t.solids == null) {
            t.solids = solids != null ? solids : (solids = new BoxList());
            t.solids.clear();
        }
        double[] v = nearBox;
        t.solids.add(v[b], v[b + 1], v[b + 2], v[b + 3], v[b + 4], v[b + 5]);
    }

    private static boolean in(double[] v, int b, double grow, double minX, double minY, double minZ, double maxX,
                              double maxY, double maxZ) {
        return maxX > v[b] - grow && minX < v[b + 3] + grow && maxY > v[b + 1] - grow && minY < v[b + 4] + grow
                && maxZ > v[b + 2] - grow && minZ < v[b + 5] + grow;
    }
}
