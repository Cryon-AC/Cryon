package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BoxList;

/** Main thread: the last clean position, from which the next move is judged. */
final class Reference {
    /**
     * How far the edge of a box around a reported position may be from the client's, which adds its moves to both edges
     * and reports the middle. Within 1 of an axis; farther out {@link Math#ulp} grows past it.
     */
    private static final double ROUNDED = 1.0E-12D;

    private final PlayerBox box;
    boolean valid;
    /** True while the reference is held at the last clean position after a failure. */
    boolean held;
    double x;
    double y;
    double z;
    /**
     * Up to 1.12.2 a client whose box is a rounding error inside a block walks into it: its own collision only stops a
     * box that is not in yet ({@code AxisAlignedBB.calculateXOffset}). Two ways lead there. A teleport builds the box
     * from the position: these are the last answer's coordinates. And a move that a block stops ends exactly at its
     * face, but for the faces under 1 from an axis of the world that are not on it ({@link #ROUNDED}). NaN for a newer
     * client (it forgives 1.0E-7).
     */
    private double answerX = Double.NaN;
    private double answerY = Double.NaN;
    private double answerZ = Double.NaN;

    Reference(PlayerBox box) {
        this.box = box;
    }

    void set(Reference other) {
        valid = other.valid;
        held = other.held;
        place(other.x, other.y, other.z);
        answerX = other.answerX;
        answerY = other.answerY;
        answerZ = other.answerZ;
    }

    void forget() {
        valid = false;
        held = false;
    }

    void moveTo(double px, double py, double pz) {
        valid = true;
        held = false;
        place(px, py, pz);
    }

    void place(double px, double py, double pz) {
        x = px;
        y = py;
        z = pz;
    }

    /** The answer to a teleport. */
    void answered(double px, double py, double pz) {
        answerX = box.walksIn ? px : Double.NaN;
        answerY = box.walksIn ? py : Double.NaN;
        answerZ = box.walksIn ? pz : Double.NaN;
    }

    /**
     * True if the reference box overlaps the cell ({@link #within}): standing against a wall, even claimed a hair into
     * it, is no reason to be let through.
     */
    boolean touches(int bx, int by, int bz) {
        return within(x, answerX, box.half, box.half, bx, bx + 1)
                && within(y, answerY, 0.0D, box.standing, by, by + 1)
                && within(z, answerZ, box.half, box.half, bz, bz + 1);
    }

    /** As {@link #touches(int, int, int)} for box {@code i} of {@code boxes}. */
    boolean touches(BoxList boxes, int i) {
        return within(x, answerX, box.half, box.half, boxes.minX(i), boxes.maxX(i))
                && within(y, answerY, 0.0D, box.standing, boxes.minY(i), boxes.maxY(i))
                && within(z, answerZ, box.half, box.half, boxes.minZ(i), boxes.maxZ(i));
    }

    /** True if a client here may walk into box {@code i} of {@code boxes}: it is inside, but for rounding. */
    boolean opens(BoxList boxes, int i) {
        return box.walksIn
                && (within(x, answerX, box.half, box.half, boxes.minX(i), boxes.maxX(i))
                || stoppedInside(x - box.half, x + box.half, boxes.minX(i), boxes.maxX(i)))
                && within(y, answerY, 0.0D, box.standing, boxes.minY(i), boxes.maxY(i))
                && (within(z, answerZ, box.half, box.half, boxes.minZ(i), boxes.maxZ(i))
                || stoppedInside(z - box.half, z + box.half, boxes.minZ(i), boxes.maxZ(i)));
    }

    /**
     * On one axis: true if the reference box, from {@code below} under {@code at} to {@code above} over it, reaches into
     * {@code [bMin, bMax]}, by more than a hair that a cheat could claim, or by the rounding of the last teleport. Not by
     * a longer hair of the teleport's: a setback goes to a position the client claimed.
     */
    private static boolean within(double at, double answer, double below, double above, double bMin, double bMax) {
        if (Sweep.span(at - below, at + above, bMin, bMax) > Sweep.EPSILON) {
            return true;
        }
        double in = Sweep.span(answer - below, answer + above, bMin, bMax);
        if (!(in > 0.0D)) {
            return false;
        }
        double rounding = Math.max(ROUNDED, 4.0D * Math.ulp(at));
        return in <= rounding && Math.abs(at - answer) <= rounding;
    }

    /** On one axis: true if the client may have been stopped at {@code [bMin, bMax]} a rounding error inside it. */
    private static boolean stoppedInside(double min, double max, double bMin, double bMax) {
        double face = max - bMin < bMax - min ? bMin : bMax;
        return face > -1.0D && face < 1.0D && face != 0.0D && Math.abs(Sweep.span(min, max, bMin, bMax)) <= ROUNDED;
    }
}
