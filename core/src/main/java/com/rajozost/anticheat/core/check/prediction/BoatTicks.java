package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.ClientTick;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.StillWater;
import com.rajozost.anticheat.core.tracking.Boats;

/**
 * The boats near a 1.8 client in each of its queued ticks ({@link TickQueue}), as {@link Boats} had them then: written on
 * the network thread, read on the main thread, both under the ring's lock. Storage only once a boat came near.
 */
final class BoatTicks {

    /** Boats kept for a tick: beyond them, only where the server has them counts. */
    private static final int PER_TICK = 4;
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

    // Of the tick read last.
    private int read;
    private final int[] near = new int[PER_TICK];
    private final int[] nearKind = new int[PER_TICK];
    private final double[] nearBox = new double[PER_TICK * BOX];
    /** Of those, the ones whose place on the client is known. */
    private final int[] placed = new int[PER_TICK];
    private BoxList solids;

    /** Notes the boats near {@code x, y, z} for the tick in slot {@code i}. */
    void write(int i, Boats boats, double x, double y, double z) {
        if (count == null) {
            if (!boats.any()) {
                return;
            }
            count = new int[TickQueue.MAX_QUEUED];
            ids = new int[TickQueue.MAX_QUEUED * PER_TICK];
            kind = new int[TickQueue.MAX_QUEUED * PER_TICK];
            boxes = new double[TickQueue.MAX_QUEUED * PER_TICK * BOX];
        }
        int n = 0;
        for (int s = boats.next(0, x, y, z, NEAR); s >= 0 && n < PER_TICK; s = boats.next(s + 1, x, y, z, NEAR)) {
            int at = i * PER_TICK + n++;
            ids[at] = boats.id(s);
            kind[at] = boats.exact(s) ? boats.moves(s) ? MOVING : EXACT : boats.lost(s) ? LOST : 0;
            boats.copyBox(s, boxes, at * BOX);
            boats.copyPath(s, boxes, at * BOX + 6);
        }
        count[i] = n;
    }

    /** Takes the tick in slot {@code i} over to the main thread. */
    void load(int i) {
        read = count == null ? 0 : count[i];
        if (read > 0) {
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
        boolean meets = false;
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
                if (t.solids == null) {
                    t.solids = solids != null ? solids : (solids = new BoxList());
                    t.solids.clear();
                }
                t.solids.add(v[b], v[b + 1], v[b + 2], v[b + 3], v[b + 4], v[b + 5]);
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

    private static boolean in(double[] v, int b, double grow, double minX, double minY, double minZ, double maxX,
                              double maxY, double maxZ) {
        return maxX > v[b] - grow && minX < v[b + 3] + grow && maxY > v[b + 1] - grow && minY < v[b + 4] + grow
                && maxZ > v[b + 2] - grow && minZ < v[b + 5] + grow;
    }
}
