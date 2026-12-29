package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.tracking.ClientWorld;

/**
 * One ray of a client's pick ({@code BlockGetter.clip} over the outlines) and what it makes of a click or a dig, among
 * the blocks the client saw. A cell that may hold two states is in the way only if both are, and is what was clicked if
 * one of them is. Main thread; one per player.
 */
final class ClickRay {

    // What a ray makes of a click, the best first.
    static final int SEEN = 0;
    static final int UNSURE = 1;
    /** It does not lead there. */
    static final int ELSEWHERE = 2;
    static final int THROUGH = 3;
    static final int NOTHING = 4;
    static final int PAST = 5;
    static final int OTHER_SIDE = 6;
    static final int BEHIND = 7;

    /** Rounding of the look and the cursor, which are floats. */
    private static final double ROUNDING = ClickPointChecks.ROUNDING;
    /** How far a point may lie off its side: {@code (float) (hit.x - pos.x)}. */
    private static final double PLANE = 1.0E-6D;
    /** Vanilla begins this part of the pick's length on: a block it is inside of is hit there. */
    private static final double INSIDE = 1.0E-3D;
    /** The way through a box that surely is one, and its end if the eye is in it. */
    private static final double CHORD = 1.0E-6D;
    private static final double LEAVES = 1.0E-2D;
    /** {@code BlockBehaviour.OffsetType}: a flower's outline lies up to so far off. */
    private static final double OFFSET = 0.25D;
    private static final double[] CUBE = {0, 0, 0, 1, 1, 1};

    private ClientWorld world;
    private BlockTable table;
    private BlockClick click;
    /** Of the feet of this eye. */
    private double slack;
    private final double[] eye = new double[3];
    /** The eye from the corner of the cell that is looked at. */
    private final double[] from = new double[3];
    private final double[] way = new double[3];
    private final double[] point = new double[3];
    /** How far along it comes into a box and leaves it. */
    private double entry;
    private double exit;
    /** The block that was in the way. */
    int wallX;
    int wallY;
    int wallZ;

    void of(ClientWorld world, BlockClick click, double slack) {
        this.world = world;
        this.table = world.table();
        this.click = click;
        this.slack = slack;
        point[0] = click.px - click.x;
        point[1] = click.py - click.y;
        point[2] = click.pz - click.z;
    }

    /** What the ray from this eye along the unit vector makes of the click. */
    int look(double ex, double ey, double ez, double dx, double dy, double dz) {
        eye[0] = ex;
        eye[1] = ey;
        eye[2] = ez;
        way[0] = dx;
        way[1] = dy;
        way[2] = dz;
        return click.dig ? dug() : clicked();
    }

    // ---- a click ---------------------------------------------------------------------------------------------------

    private int clicked() {
        double px = click.px - eye[0];
        double py = click.py - eye[1];
        double pz = click.pz - eye[2];
        double along = px * way[0] + py * way[1] + pz * way[2];
        double offX = px - along * way[0];
        double offY = py - along * way[1];
        double offZ = pz - along * way[2];
        double length = Math.sqrt(px * px + py * py + pz * pz);
        if (along <= 0.0D || offX * offX + offY * offY + offZ * offZ > slack * slack || length > click.range + slack
                || outwards(click.side) > ROUNDING) {
            return ELSEWHERE;
        }
        // The point is known better than the look.
        way[0] = px / length;
        way[1] = py / length;
        way[2] = pz / length;
        if (blocked(length - slack - CHORD)) {
            return THROUGH;
        }
        int state = world.state(click.x, click.y, click.z);
        if (state == BlockStates.UNKNOWN) {
            return UNSURE;
        }
        toClicked();
        int first = pointOn(BlockStates.first(state), length);
        return !BlockStates.twoStates(state) || first == SEEN ? first
                : either(first, pointOn(BlockStates.second(state), length));
    }

    /** What the click is if the client saw one of two states there. */
    private static int either(int first, int second) {
        return Math.min(first, second) < ELSEWHERE ? Math.min(first, second) : first == NOTHING ? second : first;
    }

    /** Whether the click's point is where the ray meets the block. */
    private int pointOn(int state, double length) {
        if (state == 0) {
            return NOTHING;
        }
        double[] outline = table.outline(state);
        boolean cube = table.is(state, BlockTable.HELD_CUBE);
        if (outline.length == 0 && !cube) {
            return NOTHING;
        }
        if (table.is(state, BlockTable.OFFSET)) {
            // Where the block lies is not known, only how far off at most.
            for (int i = 0; i < outline.length; i += 6) {
                if (holds(outline, i, OFFSET + PLANE)) {
                    return UNSURE;
                }
            }
            return PAST;
        }
        boolean anySide = table.is(state, BlockTable.INNER_SHAPE);
        return meets(outline, anySide, length) || cube && meets(CUBE, anySide, length) ? SEEN : PAST;
    }

    private boolean meets(double[] boxes, boolean anySide, double length) {
        boolean inside = length <= INSIDE * click.range + slack;
        boolean found = false;
        for (int i = 0; i < boxes.length && !found; i += 6) {
            found = holds(boxes, i, slack)
                    && (inside || (anySide ? onAnySide(boxes, i) : onSide(boxes, i, click.side)));
        }
        for (int i = 0; i < boxes.length && found && !inside; i += 6) {
            // Behind another part of the block?
            found = !enters(boxes, i, -slack) || entry >= length - slack - CHORD || exit <= LEAVES;
        }
        return found;
    }

    private boolean onAnySide(double[] boxes, int i) {
        for (int side = 0; side < 6; side++) {
            if (outwards(side) <= ROUNDING && onSide(boxes, i, side)) {
                return true;
            }
        }
        return false;
    }

    private boolean onSide(double[] boxes, int i, int side) {
        int axis = BlockClick.axis(side);
        return Math.abs(point[axis] - boxes[i + axis + ((side & 1) == 0 ? 0 : 3)]) <= PLANE;
    }

    private boolean holds(double[] boxes, int i, double slack) {
        for (int axis = 0; axis < 3; axis++) {
            if (point[axis] < boxes[i + axis] - slack || point[axis] > boxes[i + axis + 3] + slack) {
                return false;
            }
        }
        return true;
    }

    private double outwards(int side) {
        return BlockClick.outwards(side, way[0], way[1], way[2]);
    }

    // ---- a dig -----------------------------------------------------------------------------------------------------

    private int dug() {
        toClicked();
        if (!enters(CUBE, 0, slack) || entry > click.range + slack) {
            return ELSEWHERE;
        }
        if (blocked(entry - slack)) {
            return THROUGH;
        }
        int state = world.state(click.x, click.y, click.z);
        if (state == BlockStates.UNKNOWN) {
            return UNSURE;
        }
        toClicked();
        int first = met(BlockStates.first(state));
        return !BlockStates.twoStates(state) || first == SEEN ? first : either(first, met(BlockStates.second(state)));
    }

    /** Whether the ray may meet the block on the side that was named. */
    private int met(int state) {
        boolean cube = state != 0 && table.is(state, BlockTable.HELD_CUBE);
        double[] outline = state == 0 ? null : table.outline(state);
        if (state == 0 || outline.length == 0 && !cube) {
            return NOTHING;
        }
        boolean leans = table.is(state, BlockTable.OFFSET);
        double near = slack + (leans ? OFFSET : 0.0D);
        boolean anySide = click.side == BlockClick.ANY_SIDE || leans || table.is(state, BlockTable.INNER_SHAPE);
        boolean met = false;
        for (int i = cube ? -6 : 0; i < outline.length; i += 6) {
            double[] boxes = i < 0 ? CUBE : outline;
            int box = Math.max(i, 0);
            if (enters(boxes, box, near) && entry <= click.range + near) {
                met = true;
                if (anySide || entry <= INSIDE * click.range + near || crosses(boxes, box, near)) {
                    return SEEN;
                }
            }
        }
        return !met ? PAST : outwards(click.side) > ROUNDING ? BEHIND : OTHER_SIDE;
    }

    /** Whether the ray comes in through the clicked side of the box. */
    private boolean crosses(double[] boxes, int i, double slack) {
        int axis = BlockClick.axis(click.side);
        double d = way[axis];
        if (outwards(click.side) > ROUNDING) {
            return false;
        }
        double plane = boxes[i + axis + ((click.side & 1) == 0 ? 0 : 3)];
        if (Math.abs(d) <= ROUNDING) {
            return Math.abs(from[axis] - plane) <= slack;
        }
        // The plane may lie as far off as the eye: along a flat ray that is a longer way.
        double t = (plane - from[axis]) / d;
        double reach = slack + slack / Math.abs(d);
        for (int a = 0; a < 3; a++) {
            double at = from[a] + t * way[a];
            if (a != axis && (at < boxes[i + a] - reach || at > boxes[i + a + 3] + reach)) {
                return false;
            }
        }
        return true;
    }

    // ---- the way ---------------------------------------------------------------------------------------------------

    private void toClicked() {
        from[0] = eye[0] - click.x;
        from[1] = eye[1] - click.y;
        from[2] = eye[2] - click.z;
    }

    /**
     * Whether another block than the clicked one surely stops the ray before {@code limit}: {@code
     * BlockGetter.traverseBlocks} up to the clicked cell.
     */
    private boolean blocked(double limit) {
        int x = (int) Math.floor(eye[0]);
        int y = (int) Math.floor(eye[1]);
        int z = (int) Math.floor(eye[2]);
        while (x != click.x || y != click.y || z != click.z) {
            int state = world.state(x, y, z);
            if (state > 0) {
                from[0] = eye[0] - x;
                from[1] = eye[1] - y;
                from[2] = eye[2] - z;
                if (stops(BlockStates.first(state), limit)
                        && (!BlockStates.twoStates(state) || stops(BlockStates.second(state), limit))) {
                    wallX = x;
                    wallY = y;
                    wallZ = z;
                    return true;
                }
            }
            double tx = toNext(0, x);
            double ty = toNext(1, y);
            double tz = toNext(2, z);
            if (!(Math.min(tx, Math.min(ty, tz)) < limit)) {
                return false;
            }
            if (tx <= ty && tx <= tz) {
                x += way[0] > 0.0D ? 1 : -1;
            } else if (ty <= tz) {
                y += way[1] > 0.0D ? 1 : -1;
            } else {
                z += way[2] > 0.0D ? 1 : -1;
            }
        }
        return false;
    }

    private double toNext(int axis, int cell) {
        double d = way[axis];
        return d == 0.0D ? Double.POSITIVE_INFINITY : (cell + (d > 0.0D ? 1 : 0) - eye[axis]) / d;
    }

    private boolean stops(int state, double limit) {
        if (state == 0 || table.is(state, BlockTable.OFFSET)) {
            return false;
        }
        double[] outline = table.outline(state);
        for (int i = 0; i < outline.length; i += 6) {
            if (enters(outline, i, -slack) && entry < limit && exit > LEAVES) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether the ray goes through the box, grown by {@code slack} on every side; {@link #entry} (0 if it begins
     * inside) and {@link #exit} are how far along.
     */
    private boolean enters(double[] boxes, int i, double slack) {
        double in = 0.0D;
        double out = Double.POSITIVE_INFINITY;
        for (int axis = 0; axis < 3; axis++) {
            double d = way[axis];
            double min = boxes[i + axis] - slack;
            double max = boxes[i + axis + 3] + slack;
            if (d == 0.0D) {
                if (from[axis] < min || from[axis] > max) {
                    return false;
                }
                continue;
            }
            in = Math.max(in, ((d > 0.0D ? min : max) - from[axis]) / d);
            out = Math.min(out, ((d > 0.0D ? max : min) - from[axis]) / d);
        }
        entry = in;
        exit = out;
        return out - in >= (slack < 0.0D ? CHORD : 0.0D);
    }
}
