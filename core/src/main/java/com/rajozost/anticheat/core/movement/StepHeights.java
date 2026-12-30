package com.rajozost.anticheat.core.movement;

import java.util.Arrays;

/**
 * 1.21+ {@code Entity.collectCandidateStepUpHeights}: the heights a step tries, as floats above the box's feet, from 0 to
 * the step height, not the one the move stopped at; sorted, without repeats.
 *
 * <p>They are {@code VoxelShape.getCoords} of each shape the step meets: the bounds of all its boxes, met or not, and
 * for a box that fits a grid of halves, quarters or eighths of the block every line of that grid. A slab has the top of
 * its block too, an anvil's foot counts for a player who meets only its top.
 *
 * <p>Up to 1.20.6 only the lines a box grown into a block goes up to ({@link BoxClip#upTo}).
 */
final class StepHeights {

    /** {@code Shapes.EPSILON}. */
    private static final double EPSILON = 1.0E-7D;

    private final BoxList whole = new BoxList();
    private float[] heights = new float[16];
    private int count;
    private double feet;
    private float skip;
    private float step;
    private boolean pushed;

    void begin(PlayerPhysics p, double minY, float stopped) {
        whole.asker = p;
        count = 0;
        feet = minY;
        skip = stopped;
        step = p.own.stepHeight;
    }

    int count() {
        return count;
    }

    double get(int i) {
        return (double) heights[i];
    }

    /** A box that is a shape of its own: a full block, an entity. */
    void box(double minY, double maxY) {
        add(minY);
        add(maxY);
    }

    /** The shape of a block the step meets in more or less than a full cube. */
    void block(BlockStates w, int x, int y, int z) {
        shape(w, x, y, z);
        for (int i = 0; i < whole.size(); i++) {
            int up = linesOf(i, x, y, z);
            if (up == 0) {
                box(whole.minY(i), whole.maxY(i));
                continue;
            }
            for (int line = 0; line <= up; line++) {
                add(y + (double) line / (double) up);
            }
        }
    }

    /** The lowest of those lines of a block above {@code from} and below {@code to}, else {@code to}. */
    double next(PlayerPhysics p, BlockStates w, int x, int y, int z, double from, double to) {
        whole.asker = p;
        shape(w, x, y, z);
        double next = to;
        for (int i = 0; i < whole.size(); i++) {
            int up = linesOf(i, x, y, z);
            if (up == 0) {
                next = lower(whole.minY(i), from, lower(whole.maxY(i), from, next));
            }
            for (int line = 0; line <= up && up > 0; line++) {
                next = lower(y + (double) line / (double) up, from, next);
            }
        }
        return next;
    }

    private static double lower(double line, double from, double next) {
        return line > from && line < next ? line : next;
    }

    private void shape(BlockStates w, int x, int y, int z) {
        whole.clear();
        BlockShapes.collect(w, x, y, z, x - 1, y - 1, z - 1, x + 2, y + 3, z + 2, whole);
        int state = w.state(x, y, z);
        pushed = BlockTable.holds(state) && w.table().kind(state) == BlockTable.PISTON_HEAD;
    }

    /** How many parts the grid of a shape's box has upwards; 0 for a box without one, which has only its bounds. */
    private int linesOf(int i, int x, int y, int z) {
        double wide = Math.max(whole.maxX(i) - whole.minX(i), whole.maxZ(i) - whole.minZ(i));
        int parts = Math.max(parts(whole.minX(i) - x, whole.maxX(i) - x), parts(whole.minZ(i) - z, whole.maxZ(i) - z));
        int up = parts(whole.minY(i) - y, whole.maxY(i) - y);
        // The arm of a piston that is out reaches on into its base, past any grid.
        return Math.max(parts, up) > 8 || pushed && wide < 1.0D ? 0 : up;
    }

    /** {@code Shapes.findBits}: the coarsest grid both bounds lie on, more than 8 parts for none. */
    private static int parts(double min, double max) {
        if (min < -EPSILON || max > 1.0D + EPSILON) {
            return 16;
        }
        int parts = 1;
        while (parts <= 8 && !(on(min, parts) && on(max, parts))) {
            parts *= 2;
        }
        return parts;
    }

    private static boolean on(double bound, int parts) {
        return Math.abs(bound * parts - Math.rint(bound * parts)) < EPSILON * parts;
    }

    private void add(double y) {
        float f = (float) (y - feet);
        if (f < 0.0F || f == skip || f > step) {
            return;
        }
        int at = 0;
        while (at < count && heights[at] < f) {
            at++;
        }
        if (at < count && heights[at] == f) {
            return;
        }
        if (count == heights.length) {
            heights = Arrays.copyOf(heights, count * 2);
        }
        System.arraycopy(heights, at, heights, at + 1, count - at);
        heights[at] = f;
        count++;
    }
}
