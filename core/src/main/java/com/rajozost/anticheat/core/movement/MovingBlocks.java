package com.rajozost.anticheat.core.movement;

/**
 * The client's moving blocks, each a {@code TileEntityPiston}, in the order they were added, and the box of each at its
 * progress ({@link PistonMotion} moves them). Fixed capacity, no allocation after construction.
 */
final class MovingBlocks {

    /** Moving blocks at once: two moves of the push limit, their heads and bases. */
    private static final int MAX_MOVING = 32;
    static final int NO_BOX = 0;
    static final int A_BOX = 1;
    /** The box is the block's shared bounds, which are not known. */
    static final int UNKNOWN_BOX = 2;

    // TileEntityPiston: position, pistonState, facing, extending, progress, lastProgress.
    final int[] x = new int[MAX_MOVING];
    final int[] y = new int[MAX_MOVING];
    final int[] z = new int[MAX_MOVING];
    final int[] state = new int[MAX_MOVING];
    final int[] facing = new int[MAX_MOVING];
    final boolean[] extending = new boolean[MAX_MOVING];
    final float[] progress = new float[MAX_MOVING];
    final float[] last = new float[MAX_MOVING];
    final boolean[] alive = new boolean[MAX_MOVING];
    int count;

    void copyFrom(MovingBlocks o) {
        count = o.count;
        System.arraycopy(o.x, 0, x, 0, count);
        System.arraycopy(o.y, 0, y, 0, count);
        System.arraycopy(o.z, 0, z, 0, count);
        System.arraycopy(o.state, 0, state, 0, count);
        System.arraycopy(o.facing, 0, facing, 0, count);
        System.arraycopy(o.extending, 0, extending, 0, count);
        System.arraycopy(o.progress, 0, progress, 0, count);
        System.arraycopy(o.last, 0, last, 0, count);
        System.arraycopy(o.alive, 0, alive, 0, count);
    }

    /** The same moving blocks at the same progress, in the same order. */
    boolean sameAs(MovingBlocks o) {
        int j = 0;
        for (int i = 0; i < count; i++) {
            if (!alive[i]) {
                continue;
            }
            while (j < o.count && !o.alive[j]) {
                j++;
            }
            if (j == o.count || x[i] != o.x[j] || y[i] != o.y[j] || z[i] != o.z[j] || state[i] != o.state[j]
                    || facing[i] != o.facing[j] || extending[i] != o.extending[j]
                    || progress[i] != o.progress[j] || last[i] != o.last[j]) {
                return false;
            }
            j++;
        }
        while (j < o.count && !o.alive[j]) {
            j++;
        }
        return j == o.count;
    }

    /** True while one is left that has not placed its block yet. */
    boolean active() {
        for (int i = 0; i < count; i++) {
            if (alive[i]) {
                return true;
            }
        }
        return false;
    }

    /** The one at this cell, -1 without. */
    int find(int x, int y, int z) {
        for (int i = count - 1; i >= 0; i--) {
            if (alive[i] && this.x[i] == x && this.y[i] == y && this.z[i] == z) {
                return i;
            }
        }
        return -1;
    }

    /** {@code World.setTileEntity}: replaces the one at the cell. False if there is no room. */
    boolean add(int x, int y, int z, int state, int facing, boolean extending) {
        int old = find(x, y, z);
        if (old >= 0) {
            alive[old] = false;
        }
        if (count == MAX_MOVING) {
            compact();
            if (count == MAX_MOVING) {
                return false;
            }
        }
        int i = count++;
        this.x[i] = x;
        this.y[i] = y;
        this.z[i] = z;
        this.state[i] = state;
        this.facing[i] = facing;
        this.extending[i] = extending;
        progress[i] = 0.0F;
        last[i] = 0.0F;
        alive[i] = true;
        return true;
    }

    /** Drops the tile entities that placed their block, keeping the order of the others. */
    private void compact() {
        int k = 0;
        for (int i = 0; i < count; i++) {
            if (!alive[i]) {
                continue;
            }
            x[k] = x[i];
            y[k] = y[i];
            z[k] = z[i];
            state[k] = state[i];
            facing[k] = facing[i];
            extending[k] = extending[i];
            progress[k] = progress[i];
            last[k] = last[i];
            alive[k] = true;
            k++;
        }
        count = k;
    }

    /**
     * {@code BlockPistonMoving.getBoundingBox(world, pos, pistonState, f, facing)}: the moved block's own collision box
     * at the moving cell with the side towards the facing pulled back by {@code f}. {@code headBounds}:
     * {@link PistonMotion#headBounds}. One of {@link #NO_BOX}, {@link #A_BOX} and {@link #UNKNOWN_BOX}.
     */
    int box(int t, float f, int headBounds, boolean legacy, double[] out) {
        int state = this.state[t];
        int id = state >>> 4;
        if (id == 0 || id == 36) {
            return NO_BOX;
        }
        out[0] = 0.0D;
        out[1] = 0.0D;
        out[2] = 0.0D;
        out[3] = 1.0D;
        out[4] = 1.0D;
        out[5] = 1.0D;
        if (id == 34) {
            if (headBounds != PistonMotion.HEAD_FULL && !plate(headBounds, out)) {
                return UNKNOWN_BOX;
            }
        } else if (id != 29 && id != 33 && !BlockShapes.fullCube(id)) {
            // Piston bases see the moving block at their cell, not an extended piston: the full cube.
            return UNKNOWN_BOX;
        }
        int facing = this.facing[t];
        int ox = PistonMove.offsetX(facing);
        int oy = PistonMove.offsetY(facing);
        int oz = PistonMove.offsetZ(facing);
        double minX = (double) x[t] + out[0];
        double minY = (double) y[t] + out[1];
        double minZ = (double) z[t] + out[2];
        double maxX = (double) x[t] + out[3];
        double maxY = (double) y[t] + out[4];
        double maxZ = (double) z[t] + out[5];
        if (ox < 0) {
            minX -= (double) ((float) ox * f);
        } else {
            maxX -= (double) ((float) ox * f);
        }
        if (oy < 0) {
            minY -= (double) ((float) oy * f);
        } else {
            maxY -= (double) ((float) oy * f);
        }
        if (oz < 0) {
            minZ -= (double) ((float) oz * f);
        } else {
            maxZ -= (double) ((float) oz * f);
        }
        if (legacy) {
            // 1.7.10 pulls the pooled box's fields back in place: a plate pulled past its other side stays inverted
            // (min above max), and every intersection test then reads it as it is.
            out[0] = minX;
            out[1] = minY;
            out[2] = minZ;
            out[3] = maxX;
            out[4] = maxY;
            out[5] = maxZ;
            return A_BOX;
        }
        // new AxisAlignedBB(...) orders each pair: a plate pulled back past its other side turns around.
        out[0] = Math.min(minX, maxX);
        out[1] = Math.min(minY, maxY);
        out[2] = Math.min(minZ, maxZ);
        out[3] = Math.max(minX, maxX);
        out[4] = Math.max(minY, maxY);
        out[5] = Math.max(minZ, maxZ);
        return A_BOX;
    }

    /** {@code BlockPistonExtension.setBlockBoundsBasedOnState}: cuts the cube to the plate at that facing's side. */
    private static boolean plate(int facing, double[] cube) {
        if (facing < 0 || facing > 5) {
            return false;
        }
        // Down, up, north, south, west, east: the axis, and whether the plate is at its upper side.
        int axis = facing <= 1 ? 1 : facing <= 3 ? 2 : 0;
        if ((facing & 1) == 0) {
            cube[axis + 3] = 0.25D;
        } else {
            cube[axis] = 0.75D;
        }
        return true;
    }

    /** Tests. */
    String describe() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < count; i++) {
            if (alive[i]) {
                b.append(' ').append(x[i]).append(',').append(y[i]).append(',').append(z[i]).append(':')
                        .append(state[i] >>> 4).append(extending[i] ? " ext " : " ret ").append(progress[i]);
            }
        }
        return b.toString();
    }
}
