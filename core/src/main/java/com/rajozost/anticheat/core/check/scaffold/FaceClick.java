package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * A block click whose look is known: the face it names, what it names on it (a 1/16 cell, from 1.11 on the exact point),
 * and the ray that hit them. Its coordinates are by axis: 0 y, 1 z, 2 x, as {@code face >> 1}.
 */
final class FaceClick {

    /** A click's cursor counts sixteenths of the block. */
    static final double CUBE = 1.0D / 16.0D;
    /** {@link #miss} of a look that never meets the face's plane, and the most it gives. */
    static final double MAX_MISS = 3.0D;

    int face;
    final int[] block = new int[3];
    final int[] cursor = new int[3];
    final double[] eye = new double[3];
    /** How far the eye and the block may be off. */
    double slack;
    /** The direction of the click's look ({@link #look}). */
    final double[] look = new double[3];
    /** Where the ray meets the face's plane, from the block's corner; along the plane's own axis it says nothing. */
    final double[] point = new double[3];

    private final Vec3 vector = new Vec3();
    /** What the click names, from the block's corner: the middle of its cell or its point. */
    private final double[] named = new double[3];
    /** Where the face's plane is on its axis, from the block's corner. */
    private double plane;

    /**
     * {@code box}: the cube at {@code x, y, z} flattened onto the plane of face {@code f}, and of face {@code g} too
     * unless it is -1 (the edge where they meet), grown by {@code grow}.
     */
    static void planes(Aabb box, int x, int y, int z, int f, int g, double grow) {
        double minX = x;
        double maxX = x + 1.0D;
        double minY = y;
        double maxY = y + 1.0D;
        double minZ = z;
        double maxZ = z + 1.0D;
        for (int k = 0; k < 2; k++) {
            switch (k == 0 ? f : g) {
                case -1:
                    break;
                case 0:
                    maxY = minY;
                    break;
                case 1:
                    minY = maxY;
                    break;
                case 2:
                    maxZ = minZ;
                    break;
                case 3:
                    minZ = maxZ;
                    break;
                case 4:
                    maxX = minX;
                    break;
                default:
                    minX = maxX;
                    break;
            }
        }
        box.set(minX - grow, minY - grow, minZ - grow, maxX + grow, maxY + grow, maxZ + grow);
    }

    int axis() {
        return face >> 1;
    }

    /** The click's own look, by the client's formula and sine table. */
    void look(int formula, int trig, float yaw, float pitch) {
        LookVector.variant(formula, trig, yaw, pitch, vector);
        look[0] = vector.y;
        look[1] = vector.z;
        look[2] = vector.x;
    }

    /** It names the cell {@link #cursor} of the block cube's {@link #face}. */
    void namesCell() {
        plane = face & 1;
        for (int axis = 0; axis < 3; axis++) {
            named[axis] = (cursor[axis] + 0.5D) * CUBE;
        }
    }

    /** It names this point of its {@link #face}, wherever that is on the block. */
    void namesPoint(double y, double z, double x) {
        named[0] = y;
        named[1] = z;
        named[2] = x;
        plane = named[axis()];
        System.arraycopy(named, 0, point, 0, 3);
    }

    /**
     * The cursor lies on the block cube's face the click names ({@code (int) (f * 16)} along the face's axis is 0 for
     * down, north and west, 16 for up, south and east), as for every full block.
     */
    boolean onCubeFace() {
        return cursor[axis()] == ((face & 1) == 0 ? 0 : 16);
    }

    /** How far along the ray of this look the face's plane is; not positive if the ray never meets it. */
    private double distance(double[] look) {
        int axis = axis();
        return Math.abs(look[axis]) < 1.0e-9D ? -1.0D : (block[axis] + plane - eye[axis]) / look[axis];
    }

    /** Fills {@link #point} with the click's own ray. False if the ray does not meet the plane ahead. */
    boolean findPoint() {
        double k = distance(look);
        for (int axis = 0; axis < 3; axis++) {
            point[axis] = eye[axis] + look[axis] * k - block[axis];
        }
        return k > 0.0D;
    }

    /**
     * How far (largest tangent offset, blocks) this look from the click's eye meets the clicked face's plane from what
     * the click names.
     */
    double miss(double[] look) {
        double k = distance(look);
        if (k <= 0.0D) {
            return MAX_MISS;
        }
        double miss = 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            if (axis != axis()) {
                miss = Math.max(miss, Math.abs(eye[axis] + look[axis] * k - (block[axis] + named[axis])));
            }
        }
        return Math.min(miss, MAX_MISS);
    }

    /** The look only grazes the cell's cube beside the face and lands outside the cell. */
    boolean grazes(double margin) {
        return !(miss(look) <= CUBE * 0.5D + slack + margin);
    }
}
