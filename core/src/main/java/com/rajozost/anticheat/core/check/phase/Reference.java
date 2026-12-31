package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BoxList;

/** Main thread: the last clean position, from which the next move is judged. */
final class Reference {
    /**
     * How far the edge of a box around a reported position may be from the client's, which adds its moves to both edges
     * and reports the middle. Within 1 of an axis; farther out {@link Math#ulp} grows past it.
     */
    private static final double ROUNDED = 1.0E-12D;

    /** Places a client a hair inside a block is followed back through, to where it was surely in it. */
    private static final int TRAIL = 16;

    private final PlayerBox box;
    /** Where it was since the last teleport answer, this place the newest. */
    private final RecentPlaces trail = new RecentPlaces(TRAIL);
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
    /** Most a box there reaches into a block and may still walk into it. */
    private double answerHair;
    /** Where a teleport from far away (a pearl) put it, until it is that far from there; NaN if none did. */
    private double arrivedX = Double.NaN;
    private double arrivedZ = Double.NaN;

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
        answerHair = other.answerHair;
        arrivedX = other.arrivedX;
        arrivedZ = other.arrivedZ;
    }

    void forget() {
        valid = false;
        held = false;
        trail.clear();
    }

    void moveTo(double px, double py, double pz) {
        valid = true;
        held = false;
        place(px, py, pz);
        trail.add(px, py, pz);
        if (!arrived()) {
            arrivedX = Double.NaN;
        }
    }

    /** True if it came from so far away that the last chest it looked at may be one from there ({@link TurnedShapes}). */
    boolean arrived() {
        return Math.abs(x - arrivedX) <= TurnedShapes.SIDE && Math.abs(z - arrivedZ) <= TurnedShapes.SIDE;
    }

    /** Back at an earlier place: the moves after it are looked at again. */
    void backAt(Reference earlier) {
        set(earlier);
        trail.backTo(x, y, z);
    }

    void place(double px, double py, double pz) {
        x = px;
        y = py;
        z = pz;
    }

    /**
     * The answer to a teleport. {@code relative}: it moved the client by some blocks from where it was, so a hair short of
     * one block's face (up out of water, 0.1F at a time out of a block) may be a hair inside another's. An absolute one is
     * given the rounding alone: a setback goes to a position the client claimed.
     */
    void answered(double px, double py, double pz, boolean relative) {
        // Never a setback: that puts it back where it just was.
        if (Math.abs(px - x) > TurnedShapes.SIDE || Math.abs(pz - z) > TurnedShapes.SIDE) {
            arrivedX = px;
            arrivedZ = pz;
        }
        answerHair = relative ? Sweep.EPSILON : ROUNDED;
        answerX = box.walksIn ? px : Double.NaN;
        answerY = box.walksIn ? py : Double.NaN;
        answerZ = box.walksIn ? pz : Double.NaN;
    }

    /**
     * True if the reference box overlaps the cell ({@link #within}): standing against a wall, even claimed a hair into
     * it, is no reason to be let through.
     */
    boolean touches(int bx, int by, int bz) {
        return stillIn(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D)
                || within(x, answerX, answerHair, box.half, box.half, bx, bx + 1)
                && within(y, answerY, answerHair, 0.0D, box.standing, by, by + 1)
                && within(z, answerZ, answerHair, box.half, box.half, bz, bz + 1);
    }

    /** As {@link #touches(int, int, int)} for box {@code i} of {@code boxes}. */
    boolean touches(BoxList boxes, int i) {
        return stillIn(boxes.minX(i), boxes.minY(i), boxes.minZ(i), boxes.maxX(i), boxes.maxY(i), boxes.maxZ(i))
                || within(x, answerX, answerHair, box.half, box.half, boxes.minX(i), boxes.maxX(i))
                && within(y, answerY, answerHair, 0.0D, box.standing, boxes.minY(i), boxes.maxY(i))
                && within(z, answerZ, answerHair, box.half, box.half, boxes.minZ(i), boxes.maxZ(i));
    }

    /**
     * True if the client was surely inside the box (a teleport put it there) and has not quite left it: its moves out,
     * 0.1F a tick up or by {@code pushOutOfBlocks}, may end a hair before the edge, and nothing stops it on the way
     * back. That gives a cheat nothing: from inside it could go there anyway.
     */
    private boolean stillIn(double x0, double y0, double z0, double x1, double y1, double z1) {
        if (!box.walksIn || !(depth(x, y, z, x0, y0, z0, x1, y1, z1) > 0.0D)
                || trail.size() == 0 || trail.back(0, 0) != x || trail.back(0, 1) != y || trail.back(0, 2) != z) {
            return false;
        }
        for (int ago = 1; ago < trail.size(); ago++) {
            double in = depth(trail.back(ago, 0), trail.back(ago, 1), trail.back(ago, 2), x0, y0, z0, x1, y1, z1);
            if (!(in > 0.0D)) {
                return false;
            }
            if (in > Sweep.EPSILON) {
                return true;
            }
        }
        return false;
    }

    /** True if the last teleport answer was inside the box. */
    boolean putInto(double x0, double y0, double z0, double x1, double y1, double z1) {
        return depth(answerX, answerY, answerZ, x0, y0, z0, x1, y1, z1) > Sweep.EPSILON;
    }

    /** How far the player's box at {@code px, py, pz} reaches into the other on the axis it does least. */
    private double depth(double px, double py, double pz, double x0, double y0, double z0, double x1, double y1,
                         double z1) {
        return Math.min(Sweep.span(py, py + box.standing, y0, y1), Math.min(
                Sweep.span(px - box.half, px + box.half, x0, x1), Sweep.span(pz - box.half, pz + box.half, z0, z1)));
    }

    /** True if a client here may walk into box {@code i} of {@code boxes}: it is inside, but for rounding. */
    boolean opens(BoxList boxes, int i) {
        return box.walksIn
                && (within(x, answerX, answerHair, box.half, box.half, boxes.minX(i), boxes.maxX(i))
                || stoppedInside(x - box.half, x + box.half, boxes.minX(i), boxes.maxX(i)))
                && within(y, answerY, answerHair, 0.0D, box.standing, boxes.minY(i), boxes.maxY(i))
                && (within(z, answerZ, answerHair, box.half, box.half, boxes.minZ(i), boxes.maxZ(i))
                || stoppedInside(z - box.half, z + box.half, boxes.minZ(i), boxes.maxZ(i)));
    }

    /**
     * On one axis: true if the reference box, from {@code below} under {@code at} to {@code above} over it, reaches into
     * {@code [bMin, bMax]}, by more than a hair that a cheat could claim, or by the {@code hair} of the last teleport.
     */
    private static boolean within(double at, double answer, double hair, double below, double above, double bMin,
                                  double bMax) {
        if (Sweep.span(at - below, at + above, bMin, bMax) > Sweep.EPSILON) {
            return true;
        }
        double in = Sweep.span(answer - below, answer + above, bMin, bMax);
        if (!(in > 0.0D)) {
            return false;
        }
        double rounding = Math.max(ROUNDED, 4.0D * Math.ulp(at));
        return in <= Math.max(hair, rounding) && Math.abs(at - answer) <= rounding;
    }

    /** On one axis: true if the client may have been stopped at {@code [bMin, bMax]} a rounding error inside it. */
    private static boolean stoppedInside(double min, double max, double bMin, double bMax) {
        double face = max - bMin < bMax - min ? bMin : bMax;
        return face > -1.0D && face < 1.0D && face != 0.0D && Math.abs(Sweep.span(min, max, bMin, bMax)) <= ROUNDED;
    }
}
