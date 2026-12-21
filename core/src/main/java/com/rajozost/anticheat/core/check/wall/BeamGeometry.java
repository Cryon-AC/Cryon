package com.rajozost.anticheat.core.check.wall;

/**
 * Proves that full blocks stop every look ray in one known direction before it reaches a target box: the rotation-
 * aware half of the wall checks (WallC), next to the rotation-free {@link WallGeometry} (WallA).
 *
 * <p>The rays start anywhere in the eye box (which the caller grows for the look direction's own error) and all run
 * along the same direction {@code d}. Take an axis-aligned plane with the eye box on one side and the target part on
 * the other. A ray that enters the part crossed the plane first, at a point that is both an eye point moved along
 * {@code d} to the plane and a part point moved back along {@code d} to it. Both sets are parallelograms whose
 * bounding rectangles follow from the boxes' corners; a ray that reaches the part crosses the plane inside their
 * intersection. If that rectangle lies in solid blocks of a layer (at its near face, or deep inside it as in
 * {@link WallGeometry#blockingPlane}), the ray hit a block before the part. If the rectangle is empty, no ray in that
 * direction reaches the part at all.
 *
 * <p>Plane codes are those of {@link WallGeometry#encode}; parts are split with {@link WallGeometry#prove}.
 */
final class BeamGeometry {

    private BeamGeometry() {
    }

    /**
     * The plane at which full blocks stop every ray along {@code dir} from {@code eye} to {@code target}, or
     * {@link WallGeometry#NONE}.
     */
    static long blockingPlane(double[] eye, double[] target, double[] dir, BlockView blocks, long ackedSequence) {
        // Shaped blocks (WallD): planes also at the near faces of the shapes in each layer, all DEEP_GAP before the
        // target (see WallGeometry.blockingPlane).
        boolean shapes = blocks.shapes();
        double gap = shapes ? WallGeometry.DEEP_GAP : 0.0D;
        for (int axis = 0; axis < 3; axis++) {
            if (dir[axis] > 0.0D) {
                // At most WallGeometry.MAX_LAYERS layers: bounded work for any claimed eye.
                long from = (long) Math.ceil(eye[axis + 3]);
                long span = Math.min((long) Math.floor(target[axis]) - from, WallGeometry.MAX_LAYERS);
                for (long i = 0; i <= span; i++) {
                    int layer = (int) (from + i);
                    long face = WallGeometry.encode(axis, true, WallGeometry.FACE, 0, layer);
                    if (layer <= target[axis] - gap && holds(eye, target, dir, face, blocks, ackedSequence)) {
                        return face;
                    }
                    long deep = WallGeometry.encode(axis, true, WallGeometry.DEEP, 0, layer);
                    if (WallGeometry.planeAt(target, deep) > layer + WallGeometry.DEEP_IN
                            && holds(eye, target, dir, deep, blocks, ackedSequence)) {
                        return deep;
                    }
                    if (shapes) {
                        long code = shapedPlane(eye, target, dir, axis, true, layer, blocks, ackedSequence);
                        if (code != WallGeometry.NONE) {
                            return code;
                        }
                    }
                }
            } else if (dir[axis] < 0.0D) {
                long from = (long) Math.floor(eye[axis]) - 1L;
                long span = Math.min(from - ((long) Math.ceil(target[axis + 3]) - 1L), WallGeometry.MAX_LAYERS);
                for (long i = 0; i <= span; i++) {
                    int layer = (int) (from - i);
                    long face = WallGeometry.encode(axis, false, WallGeometry.FACE, 0, layer);
                    if (layer + 1 >= target[axis + 3] + gap && holds(eye, target, dir, face, blocks, ackedSequence)) {
                        return face;
                    }
                    long deep = WallGeometry.encode(axis, false, WallGeometry.DEEP, 0, layer);
                    if (WallGeometry.planeAt(target, deep) < layer + 1.0D - WallGeometry.DEEP_IN
                            && holds(eye, target, dir, deep, blocks, ackedSequence)) {
                        return deep;
                    }
                    if (shapes) {
                        long code = shapedPlane(eye, target, dir, axis, false, layer, blocks, ackedSequence);
                        if (code != WallGeometry.NONE) {
                            return code;
                        }
                    }
                }
            }
        }
        return WallGeometry.NONE;
    }

    /** As {@code WallGeometry.shapedPlane}, for rays along {@code dir}. */
    private static long shapedPlane(double[] eye, double[] target, double[] dir, int axis, boolean positive, int layer,
                                    BlockView blocks, long ackedSequence) {
        double near = positive ? layer : layer + 1.0D;
        double far = positive ? Math.min(layer + 1.0D, target[axis] - WallGeometry.DEEP_GAP)
                : Math.max(layer, target[axis + 3] + WallGeometry.DEEP_GAP);
        if (positive ? far <= near : far >= near) {
            return WallGeometry.NONE;
        }
        // Every ray crosses the layer between its crossings of the two planes: the union of both rectangles.
        double[] rect = new double[4];
        double[] other = new double[4];
        boolean atNear = crossing(eye, target, dir, axis, near, rect);
        boolean atFar = crossing(eye, target, dir, axis, far, other);
        if (!atNear && !atFar) {
            return WallGeometry.NONE;
        }
        if (!atNear) {
            System.arraycopy(other, 0, rect, 0, 4);
        } else if (atFar) {
            rect[0] = Math.min(rect[0], other[0]);
            rect[1] = Math.max(rect[1], other[1]);
            rect[2] = Math.min(rect[2], other[2]);
            rect[3] = Math.max(rect[3], other[3]);
        }
        long mask = WallGeometry.shapeDepths(axis, positive, layer, rect[0], rect[1], rect[2], rect[3], blocks,
                ackedSequence);
        for (; mask != 0L; mask &= mask - 1L) {
            int index = Long.numberOfTrailingZeros(mask);
            double k = layer + RayShapes.depth(axis, positive, index);
            if (k == near || (positive ? k > far : k < far)) {
                continue;
            }
            long code = WallGeometry.encode(axis, positive, WallGeometry.SHAPED, index, layer);
            if (holds(eye, target, dir, code, blocks, ackedSequence)) {
                return code;
            }
        }
        return WallGeometry.NONE;
    }

    /** True if every part of {@code proof} still has its solid layer along {@code dir}. */
    static boolean holds(double[] eye, WallGeometry.Proof proof, double[] dir, BlockView blocks, long ackedSequence) {
        for (int i = 0; i < proof.size; i++) {
            if (!holds(eye, proof.parts[i], dir, proof.codes[i], blocks, ackedSequence)) {
                return false;
            }
        }
        return true;
    }

    /** True if rays along {@code dir} that reach {@code target} cross {@code code}'s plane inside solid blocks. */
    static boolean holds(double[] eye, double[] target, double[] dir, long code, BlockView blocks,
                         long ackedSequence) {
        int axis = WallGeometry.axis(code);
        double k = WallGeometry.planeAt(target, code);
        double[] rect = new double[4];
        if (!crossing(eye, target, dir, axis, k, rect)) {
            return true;
        }
        // Every ray runs along dir: its slopes against the plane's axis are those of dir.
        double slopeB = Math.abs(dir[(axis + 1) % 3] / dir[axis]);
        double slopeC = Math.abs(dir[(axis + 2) % 3] / dir[axis]);
        return WallGeometry.cellsSolid(axis, WallGeometry.positive(code), WallGeometry.layer(code), k, rect[0],
                rect[1], rect[2], rect[3], slopeB, slopeC, blocks, ackedSequence);
    }

    /**
     * Writes {@code {bMin, bMax, cMin, cMax}} of the rectangle on plane {@code k} of {@code axis} through which rays
     * along {@code dir} from {@code eye} reach {@code target}, the other axes in {@link WallGeometry}'s order. Returns
     * false if it is empty. {@code dir[axis]} must not be 0.
     */
    static boolean crossing(double[] eye, double[] target, double[] dir, int axis, double k, double[] out) {
        for (int i = 0; i < 2; i++) {
            int b = (axis + 1 + i) % 3;
            double r = dir[b] / dir[axis];
            // Eye points moved forward to the plane.
            double e1 = (k - eye[axis]) * r;
            double e2 = (k - eye[axis + 3]) * r;
            double min = eye[b] + Math.min(e1, e2);
            double max = eye[b + 3] + Math.max(e1, e2);
            // Target points moved back to the plane.
            double t1 = (target[axis] - k) * r;
            double t2 = (target[axis + 3] - k) * r;
            min = Math.max(min, target[b] - Math.max(t1, t2));
            max = Math.min(max, target[b + 3] - Math.min(t1, t2));
            if (max < min) {
                return false;
            }
            out[2 * i] = min;
            out[2 * i + 1] = max;
        }
        return true;
    }
}
