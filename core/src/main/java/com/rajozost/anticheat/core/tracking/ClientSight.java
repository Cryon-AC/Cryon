package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.RayShapes;
import com.rajozost.anticheat.core.sight.Stance;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * The blocks that stop the crosshair of a modern server's client ({@code Entity.pick}, over the outlines), as it saw
 * them in one of its ticks: a {@link ClientWorld} for the checks that look through it.
 */
public final class ClientSight implements BlockView {

    /** Nothing goes through a gap so narrow. */
    private static final double THIN = 1.0E-7D;

    /** What a player's box stands on or against is not in its way. */
    private static final double TOUCH = 1.0E-6D;
    private static final double SLACK = 1.0E-3D;
    /** The farthest it moves in a tick that starts in water ({@link SwimPose}). */
    private static final double SWIM_MOVE = 1.0D;
    /** {@code EntityDimensions} of the upright and the crouching pose. */
    private static final double STANDING = 1.8D;
    private static final double CROUCHING = 1.5D;

    private final ClientWorld world;
    private final BlockTable table;
    private final short[] shapes;
    /** What the shapes are asked for ({@link #readAt}). */
    private long nanos;

    /** @param shapes {@link #shapes} of the world's table */
    public ClientSight(ClientWorld world, short[] shapes) {
        this.world = world;
        this.table = world.table();
        this.shapes = shapes;
    }

    @Override
    public void readAt(long nanos) {
        this.nanos = nanos;
    }

    /**
     * {@code Player.updatePlayerPose} among the blocks of the tick before the attack: the last of a client that sends
     * nothing for an idle one may have come later, so there also among the attack's own.
     */
    @Override
    public int lowestPose(Stance s) {
        world.at(s.tickAcked, s.tickNanos);
        int pose = room(s);
        world.at(s.ackedSequence, s.nanos);
        return pose == SwimPose.LYING || Protocols.sendsTickEnd(world.protocol()) ? pose : Math.max(pose, room(s));
    }

    /** The highest pose there was room for, {@link SwimPose#LYING} also if it may have been in water a tick before. */
    private int room(Stance s) {
        double water = s.maySwim ? SWIM_MOVE : 0.0D;
        // Without the slack: it often stands against a wall, which is not over it.
        double half = Aabb.PLAYER_HALF_WIDTH * s.scale - TOUCH;
        double feet = s.y - s.slack;
        double top = s.y + s.slack + STANDING * s.scale + SLACK;
        int pose = SwimPose.OWN;
        for (int y = floor(feet - water) - 1; y <= floor(top + water); y++) {
            for (int x = floor(s.x - half - water); x <= floor(s.x + half + water); x++) {
                for (int z = floor(s.z - half - water); z <= floor(s.z + half + water); z++) {
                    int state = world.state(x, y, z);
                    if (state == BlockStates.UNKNOWN) {
                        return SwimPose.LYING;
                    }
                    if (state != 0) {
                        pose = Math.max(pose, under(BlockStates.first(state), s.x - x, feet - y, s.z - z, half, s));
                    }
                    if (state != 0 && BlockStates.twoStates(state)) {
                        pose = Math.max(pose, under(BlockStates.second(state), s.x - x, feet - y, s.z - z, half, s));
                    }
                    if (pose == SwimPose.LYING) {
                        return SwimPose.LYING;
                    }
                }
            }
        }
        return pose;
    }

    /** The highest pose that the block leaves room for, {@code x, y, z} being the feet from its corner. */
    private int under(int state, double x, double y, double z, double half, Stance s) {
        if (state == 0) {
            return SwimPose.OWN;
        }
        if (s.maySwim && table.fluid(state) != BlockTable.DRY) {
            return SwimPose.LYING;
        }
        int pose = SwimPose.OWN;
        double[] b = table.boxes(state);
        for (int i = 0; i < b.length; i += 6) {
            if (x + half > b[i] && x - half < b[i + 3] && z + half > b[i + 2] && z - half < b[i + 5]
                    && y + SLACK < b[i + 4]) {
                // One that it is in leaves it the pose it had.
                double room = (b[i + 1] - y - SLACK) / s.scale;
                pose = Math.max(pose, room >= STANDING ? SwimPose.OWN : room >= CROUCHING ? SwimPose.CROUCHED
                        : SwimPose.LYING);
            }
        }
        return pose;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }

    @Override
    public boolean solid(int x, int y, int z, long ackedSequence) {
        world.at(ackedSequence, nanos);
        int state = world.state(x, y, z);
        return state > 0 && cube(BlockStates.first(state))
                && (!BlockStates.twoStates(state) || cube(BlockStates.second(state)));
    }

    private boolean cube(int state) {
        return state != 0 && table.is(state, BlockTable.OUTLINE_CUBE);
    }

    @Override
    public boolean shapes() {
        return true;
    }

    @Override
    public int rayShape(int x, int y, int z, long ackedSequence) {
        world.at(ackedSequence, nanos);
        int state = world.state(x, y, z);
        if (state <= 0) {
            return RayShapes.NONE;
        }
        int one = shape(BlockStates.first(state));
        return !BlockStates.twoStates(state) || one == shape(BlockStates.second(state)) ? one : RayShapes.NONE;
    }

    private int shape(int state) {
        return state == 0 ? RayShapes.NONE : shapes[state - BlockTable.FIRST];
    }

    /**
     * For each of the table's states the {@link RayShapes} shape that covers the most of those that lie inside its
     * outline: a ray that meets it has met the block. None for a flower or grass, which leans by its position. Once at
     * startup.
     */
    public static short[] shapes(BlockTable table) {
        List<Shape> known = new ArrayList<>();
        for (int i = 1; i < RayShapes.count(); i++) {
            known.add(new Shape(i, RayShapes.boxes(i)));
        }
        Collections.sort(known);
        short[] shapes = new short[table.size()];
        for (int i = 0; i < shapes.length; i++) {
            double[] outline = table.outline(BlockTable.FIRST + i);
            if (table.is(BlockTable.FIRST + i, BlockTable.OFFSET)) {
                continue;
            }
            for (int k = 0; k < known.size() && shapes[i] == RayShapes.NONE; k++) {
                if (inside(known.get(k).boxes, outline)) {
                    shapes[i] = (short) known.get(k).index;
                }
            }
        }
        return shapes;
    }

    private static final class Shape implements Comparable<Shape> {

        final int index;
        final double[] boxes;
        /** What it covers of a cell, seen along each axis, in all. */
        private final double covers;

        Shape(int index, double[] boxes) {
            this.index = index;
            this.boxes = boxes;
            double sum = 0.0D;
            for (int axis = 0; axis < 3; axis++) {
                double[] flat = boxes.clone();
                for (int i = 0; i < flat.length; i += 6) {
                    flat[i + axis] = 0.0D;
                    flat[i + axis + 3] = 1.0D;
                }
                sum += volume(flat);
            }
            covers = sum;
        }

        @Override
        public int compareTo(Shape other) {
            return Double.compare(other.covers, covers);
        }
    }

    /** True if the outline covers all of the boxes. */
    private static boolean inside(double[] boxes, double[] outline) {
        for (int i = 0; i < boxes.length; i += 6) {
            double[] x = cuts(boxes, i, outline);
            double[] y = cuts(boxes, i + 1, outline);
            double[] z = cuts(boxes, i + 2, outline);
            for (int a = 1; a < x.length; a++) {
                for (int b = 1; b < y.length; b++) {
                    for (int c = 1; c < z.length; c++) {
                        if (x[a] - x[a - 1] > THIN && y[b] - y[b - 1] > THIN && z[c] - z[c - 1] > THIN
                                && !holds(outline, (x[a] + x[a - 1]) * 0.5D, (y[b] + y[b - 1]) * 0.5D,
                                (z[c] + z[c - 1]) * 0.5D)) {
                            return false;
                        }
                    }
                }
            }
        }
        return true;
    }

    /** From where to where the box at {@code i} goes along its axis, and where the outline's boxes begin and end between. */
    private static double[] cuts(double[] boxes, int i, double[] outline) {
        double[] cuts = new double[2 + outline.length / 3];
        int n = 0;
        cuts[n++] = boxes[i];
        cuts[n++] = boxes[i + 3];
        for (int k = i % 3; k < outline.length; k += 3) {
            if (outline[k] > boxes[i] && outline[k] < boxes[i + 3]) {
                cuts[n++] = outline[k];
            }
        }
        cuts = Arrays.copyOf(cuts, n);
        Arrays.sort(cuts);
        return cuts;
    }

    /** Of all the boxes together, what they share counted once. */
    private static double volume(double[] boxes) {
        double[][] cuts = new double[3][boxes.length / 3];
        for (int i = 0; i < boxes.length; i++) {
            cuts[i % 3][i / 3] = boxes[i];
        }
        for (double[] c : cuts) {
            Arrays.sort(c);
        }
        double sum = 0.0D;
        for (int i = 1; i < cuts[0].length; i++) {
            for (int j = 1; j < cuts[1].length; j++) {
                for (int k = 1; k < cuts[2].length; k++) {
                    double size = (cuts[0][i] - cuts[0][i - 1]) * (cuts[1][j] - cuts[1][j - 1])
                            * (cuts[2][k] - cuts[2][k - 1]);
                    if (size > 0.0D && holds(boxes, (cuts[0][i] + cuts[0][i - 1]) * 0.5D,
                            (cuts[1][j] + cuts[1][j - 1]) * 0.5D, (cuts[2][k] + cuts[2][k - 1]) * 0.5D)) {
                        sum += size;
                    }
                }
            }
        }
        return sum;
    }

    private static boolean holds(double[] boxes, double x, double y, double z) {
        for (int i = 0; i < boxes.length; i += 6) {
            if (x > boxes[i] && y > boxes[i + 1] && z > boxes[i + 2] && x < boxes[i + 3] && y < boxes[i + 4]
                    && z < boxes[i + 5]) {
                return true;
            }
        }
        return false;
    }
}
