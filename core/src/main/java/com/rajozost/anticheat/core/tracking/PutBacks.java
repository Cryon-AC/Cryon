package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.self.SelfState;

/**
 * Where a 1.19+ client may be put back. It changes a block it digs or a door it opens at once and keeps the server's
 * state and its own position at that moment ({@code BlockStatePredictionHandler.retainKnownServerState}). When the
 * server's answer ends the prediction and the block is another ({@code ClientLevel.syncBlockState}), the block comes
 * back, and a player inside it is moved to that position ({@code absMoveTo}): its motion and on-ground go on, and no
 * packet but the next move tells it. Digging down where the server refuses it does that with every block.
 *
 * <p>Written and read on the connection's network thread; arrays only, bounded by {@link #SIZE}.
 */
public final class PutBacks {

    /** As many blocks as a player changes while the server hangs for some seconds: it answers them all at once. */
    private static final int SIZE = 64;
    /**
     * The transactions the client has answered since the action when none of its answers can be left: the server handles
     * it in its next tick, ViaVersion answers two ticks after that, a proxy somewhere in between.
     */
    private static final int WINDOW = 12;
    /** Half the player's width, and its standing height (the largest pose). */
    private static final double HALF = 0.3D;
    private static final double HEIGHT = 1.8D;
    /** How far the client may be from the last position it sent (one left out is within its move threshold). */
    private static final double LEFT_OUT = 2.0E-4D;
    /** The farthest a client changes a block from its eyes, 0.4 to 1.62 up, unless the server sets it. */
    public static final double RANGE = 5.0D;
    /** Room for a left-out move. */
    private static final double RANGE_SLACK = 0.1D;
    private static final double LOWEST_EYE = 0.4D;
    private static final double EYE = 1.62D;
    /**
     * How far (squared) the tick after it may lead from there, beyond the motion so far: a jump (Jump Boost too) and a
     * sprinting step; with a knockback, whatever that is.
     */
    private static final double STEP = 0.5D;
    private static final double HIT = 25.0D;
    /** A tick that fits both within this (squared) was one of a client put back. */
    private static final double LIKELY = 0.01D;
    /** A tick that goes on this evenly (squared) was not: nothing about it is out of the ordinary. */
    private static final double EVEN = 1.0E-4D;

    private final int[] cellX = new int[SIZE];
    private final int[] cellY = new int[SIZE];
    private final int[] cellZ = new int[SIZE];
    /** The cells above and below that change with it (the other half of a door). */
    private final int[] reach = new int[SIZE];
    /** How high they reach above their cell's floor: fences, walls and gates half a block further. */
    private final double[] height = new double[SIZE];
    /** Dug, so the server held a block there; else clicked, which may have changed nothing. */
    private final boolean[] dug = new boolean[SIZE];
    private final double[] atX = new double[SIZE];
    private final double[] atY = new double[SIZE];
    private final double[] atZ = new double[SIZE];
    private final long[] sent = new long[SIZE];
    /** Changed since the last flying packet: from where that one left the client, or from where it was put back since. */
    private final boolean[] fresh = new boolean[SIZE];
    private int size;

    private double lastX;
    private double lastY;
    private double lastZ;
    private double movedX;
    private double movedY;
    private double movedZ;
    private boolean moved;

    private boolean possible;
    private boolean closer;
    private double x;
    private double y;
    private double z;
    private boolean fromDug;
    private boolean loose;
    private double fromX;
    private double fromY;
    private double fromZ;
    private long count;

    /**
     * The client changed the block at {@code cx, cy, cz}, up to {@code height} high (and {@code reach} cells above and
     * below it), itself: {@code dug} a block the server held there, or clicked at whatever it is. {@code range}: {@link #RANGE}, or what a
     * modern server lets it reach ({@code block_interaction_range}).
     */
    public void changed(int cx, int cy, int cz, int reach, double height, boolean dug, SelfState self,
            double range, long sentSequence) {
        if (!self.hasPosition()) {
            return;
        }
        double dx = Math.max(Math.abs(cx + 0.5D - self.x()) - 0.5D, 0.0D);
        double dy = Math.max(Math.max(cy - self.y() - EYE, self.y() + LOWEST_EYE - cy - 1.0D), 0.0D);
        double dz = Math.max(Math.abs(cz + 0.5D - self.z()) - 0.5D, 0.0D);
        double farthest = range + RANGE_SLACK;
        if (!(dx * dx + dy * dy + dz * dz <= farthest * farthest)) {
            return;
        }
        put(cx, cy, cz, reach, height, dug, true, self.x(), self.y(), self.z(), sentSequence);
        if (dug) {
            placedHere(cx, cy, cz, reach, height, sentSequence);
        }
    }

    /**
     * The client digs a block that one of its clicks may have placed. If the server has not answered that click, the
     * client holds on to where it stood then: only the first change of a cell keeps its place.
     */
    private void placedHere(int cx, int cy, int cz, int reach, double height, long sentSequence) {
        for (int i = size - 1; i >= 0; i--) {
            if (!dug[i] && Math.abs(cellX[i] - cx) + Math.abs(cellY[i] - cy) + Math.abs(cellZ[i] - cz) == 1) {
                put(cx, cy, cz, reach, height, true, false, atX[i], atY[i], atZ[i], sentSequence);
            }
        }
    }

    private void put(int cx, int cy, int cz, int reach, double height, boolean dug, boolean fresh, double x, double y,
            double z, long sentSequence) {
        for (int i = 0; i < size; i++) {
            if (this.dug[i] == dug && cellX[i] == cx && cellY[i] == cy && cellZ[i] == cz && atX[i] == x && atY[i] == y
                    && atZ[i] == z) {
                sent[i] = sentSequence;
                this.reach[i] = Math.max(this.reach[i], reach);
                this.height[i] = Math.max(this.height[i], height);
                return;
            }
        }
        if (size == SIZE) {
            remove(0);
        }
        add(cx, cy, cz, reach, height, dug, fresh, x, y, z, sentSequence);
    }

    private void add(int cx, int cy, int cz, int reach, double height, boolean dug, boolean fresh, double x, double y,
            double z, long sentSequence) {
        cellX[size] = cx;
        cellY[size] = cy;
        cellZ[size] = cz;
        this.reach[size] = reach;
        this.height[size] = height;
        this.dug[size] = dug;
        this.fresh[size] = fresh;
        atX[size] = x;
        atY[size] = y;
        atZ[size] = z;
        sent[size++] = sentSequence;
    }

    private void remove(int i) {
        size--;
        for (int k = i; k < size; k++) {
            cellX[k] = cellX[k + 1];
            cellY[k] = cellY[k + 1];
            cellZ[k] = cellZ[k + 1];
            reach[k] = reach[k + 1];
            height[k] = height[k + 1];
            dug[k] = dug[k + 1];
            fresh[k] = fresh[k + 1];
            atX[k] = atX[k + 1];
            atY[k] = atY[k + 1];
            atZ[k] = atZ[k + 1];
            sent[k] = sent[k + 1];
        }
    }

    /**
     * A flying packet of a tick, before {@code self} takes it. {@code answered} if a teleport was answered since the last
     * one: the client moved from there; {@code hit} if the client may just have taken a knockback; {@code loose} if it
     * may have moved since the last position it sent.
     */
    public void beforeTick(SelfState self, boolean hasPos, double px, double py, double pz, long acked,
            boolean answered, boolean hit, boolean loose) {
        possible = false;
        closer = false;
        judge(self, hasPos, px, py, pz, acked, answered, hit, loose);
        for (int i = 0, n = size; i < n && closer; i++) {
            if (!fresh[i]) {
                continue;
            }
            if (loose && size < SIZE) {
                // It may have changed it in a tick it did not send, before it was put back: from either.
                add(cellX[i], cellY[i], cellZ[i], reach[i], height[i], dug[i], true, x, y, z, sent[i]);
            } else {
                // Put back first, then the next change: it stood there already.
                atX[i] = x;
                atY[i] = y;
                atZ[i] = z;
            }
        }
        for (int i = 0; i < size; i++) {
            fresh[i] = false;
        }
    }

    /**
     * Whether the client may be at {@code toX, toZ} because it was put back from {@code px, py, pz}, the last position it
     * sent, and moved up to {@code most} from there.
     */
    public boolean mayLeave(double px, double py, double pz, double toX, double toZ, double most) {
        for (int i = 0; i < size; i++) {
            double dx = toX - atX[i];
            double dz = toZ - atZ[i];
            if (dx * dx + dz * dz <= most * most && inside(i, px, py, pz, LEFT_OUT)
                    && (atX[i] != px || atY[i] != py || atZ[i] != pz)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the client, last at {@code px, py, pz}, may have been put back to {@code toX, toY, toZ} since. */
    public boolean mayStandAt(double px, double py, double pz, double toX, double toY, double toZ) {
        for (int i = 0; i < size; i++) {
            if (Math.abs(toX - atX[i]) <= LEFT_OUT && Math.abs(toY - atY[i]) <= LEFT_OUT
                    && Math.abs(toZ - atZ[i]) <= LEFT_OUT && inside(i, px, py, pz, LEFT_OUT)) {
                return true;
            }
        }
        return false;
    }

    /** Whether the client, last at {@code px, py, pz}, may stand elsewhere because it was put back since. */
    public boolean mayLeave(double px, double py, double pz) {
        for (int i = 0; i < size; i++) {
            if (inside(i, px, py, pz, LEFT_OUT) && (atX[i] != px || atY[i] != py || atZ[i] != pz)) {
                return true;
            }
        }
        return false;
    }

    private void judge(SelfState self, boolean hasPos, double px, double py, double pz, long acked, boolean answered,
            boolean hit, boolean loose) {
        for (int i = size - 1; i >= 0; i--) {
            if (acked > sent[i] + WINDOW) {
                remove(i);
            }
        }
        if (!hasPos || !self.hasPosition()) {
            moved = false;
            return;
        }
        fromX = self.x();
        fromY = self.y();
        fromZ = self.z();
        this.loose = loose;
        // What it moved in the tick before, if that one was reported.
        boolean motion = moved && !answered && fromX == lastX && fromY == lastY && fromZ == lastZ;
        double mx = motion ? movedX : 0.0D;
        double my = motion ? movedY : 0.0D;
        double mz = motion ? movedZ : 0.0D;
        lastX = px;
        lastY = py;
        lastZ = pz;
        movedX = px - fromX;
        movedY = py - fromY;
        movedZ = pz - fromZ;
        moved = !answered;
        if (size == 0 || answered) {
            return;
        }
        int best = -1;
        double bestFit = hit ? HIT : STEP;
        int clicked = -1;
        double clickedFit = bestFit;
        double margin = loose ? LEFT_OUT : 0.0D;
        for (int i = 0; i < size; i++) {
            if (!inside(i, fromX, fromY, fromZ, margin) || atX[i] == fromX && atY[i] == fromY && atZ[i] == fromZ) {
                continue;
            }
            double fit = fit(px - atX[i], mx) + fit(py - atY[i], my) + fit(pz - atZ[i], mz);
            if (dug[i]) {
                if (fit <= bestFit) {
                    bestFit = fit;
                    best = i;
                }
            } else if (fit <= clickedFit) {
                clickedFit = fit;
                clicked = i;
            }
        }
        if (clicked >= 0 && (best < 0 || clickedFit + LIKELY < bestFit)) {
            best = clicked;
            bestFit = clickedFit;
        }
        if (best < 0) {
            return;
        }
        fromDug = dug[best];
        possible = true;
        x = atX[best];
        y = atY[best];
        z = atZ[best];
        double on = fit(movedX, mx) + fit(movedY, my) + fit(movedZ, mz);
        closer = bestFit < on && bestFit <= 1.0D;
        if (on > EVEN && bestFit <= on + LIKELY) {
            count++;
        }
    }

    private boolean inside(int i, double px, double py, double pz, double margin) {
        double half = HALF + margin;
        return px + half > cellX[i] && px - half < cellX[i] + 1.0D && pz + half > cellZ[i]
                && pz - half < cellZ[i] + 1.0D && py + HEIGHT + margin > cellY[i] - reach[i]
                && py - margin < cellY[i] + reach[i] + height[i];
    }

    /** How far (squared) a move along one axis is from standing still or going on as before, whichever is closer. */
    private static double fit(double move, double motion) {
        double on = move - motion;
        return Math.min(move * move, on * on);
    }

    /** During the tick's listeners: the client may have moved from {@link #x}, {@link #y}, {@link #z} in this tick. */
    public boolean possible() {
        return possible;
    }

    /**
     * With {@link #possible}: out of a block it dug, which the server held there. Else out of one it clicked, which
     * brought it back only if the server holds a block around {@link #fromX}, {@link #fromY}, {@link #fromZ}.
     */
    public boolean dug() {
        return fromDug;
    }

    /** With {@link #possible}: it may have moved, within its move threshold, since it sent {@link #fromX}. */
    public boolean loose() {
        return loose;
    }

    public double fromX() {
        return fromX;
    }

    public double fromY() {
        return fromY;
    }

    public double fromZ() {
        return fromZ;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    /** The ticks so far that fit a client put back at least as well as one that went on. */
    public long count() {
        return count;
    }
}
