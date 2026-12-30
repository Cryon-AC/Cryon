package com.rajozost.anticheat.live;

import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;

/** What a 1.21.11 client's crosshair is on: a block, its side and the point there ({@code BlockHitResult}). */
final class BlockHit {

    /** {@code Direction}: down, up, north, south, west, east. */
    static final int[][] FACES = {{0, -1, 0}, {0, 1, 0}, {0, 0, -1}, {0, 0, 1}, {-1, 0, 0}, {1, 0, 0}};
    /** {@code VoxelShape.clip}: so much of the way on, a block it is inside of is hit there. */
    private static final double INSIDE = 0.001D;
    private static final double EPSILON = 1.0E-7D;
    private static final double[] CELL = {0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D};

    final int x;
    final int y;
    final int z;
    final int face;
    /** The point, from the block's corner. */
    private final double[] at;
    private final boolean inside;

    private BlockHit(int x, int y, int z, int face, double[] at, boolean inside) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.face = face;
        this.at = at;
        this.inside = inside;
    }

    /** Not looked at: the middle of the side. */
    static BlockHit middle(int x, int y, int z, int face) {
        int[] d = FACES[face];
        return new BlockHit(x, y, z, face, new double[] {0.5D + 0.5D * d[0], 0.5D + 0.5D * d[1], 0.5D + 0.5D * d[2]}, false);
    }

    /** Where in the world. */
    double[] point() {
        return new double[] {x + at[0], y + at[1], z + at[2]};
    }

    /** The middle of the cell's side. */
    boolean middle() {
        for (int axis = 0; axis < 3; axis++) {
            if (FACES[face][axis] == 0 && Math.abs(at[axis] - 0.5D) > 0.01D) {
                return false;
            }
        }
        return true;
    }

    /** {@code BlockGetter.clip} over the outlines, or null. It goes on through the first {@code through} blocks. */
    static BlockHit pick(ModernWorld world, double[] eye, Vec3 look, double range, int through) {
        double[] way = {look.x * range, look.y * range, look.z * range};
        double after = -1.0D;
        for (int i = 0;; i++) {
            BlockHit nearest = null;
            double nearestAt = 2.0D;
            for (int by = low(eye[1], way[1]); by <= high(eye[1], way[1]); by++) {
                for (int bx = low(eye[0], way[0]); bx <= high(eye[0], way[0]); bx++) {
                    for (int bz = low(eye[2], way[2]); bz <= high(eye[2], way[2]); bz++) {
                        double[] from = {eye[0] - bx, eye[1] - by, eye[2] - bz};
                        int state = world.state(bx, by, bz);
                        double[] t = clip(world.outline(state), from, way);
                        if (t != null && t[0] > after && t[0] < nearestAt) {
                            nearestAt = t[0];
                            // clipWithInteractionOverride
                            double[] inner = clip(world.inner(state), from, way);
                            nearest = hit(bx, by, bz, inner != null && inner[0] < t[0] ? inner[1] : t[1], t, from, way);
                        }
                    }
                }
            }
            if (nearest == null || i == through) {
                return nearest;
            }
            after = nearestAt;
        }
    }

    /** The cell the look goes into {@code blocks} from the eye, as if there was a block. */
    static BlockHit cell(double[] eye, Vec3 look, double blocks) {
        int x = (int) Math.floor(eye[0] + look.x * blocks);
        int y = (int) Math.floor(eye[1] + look.y * blocks);
        int z = (int) Math.floor(eye[2] + look.z * blocks);
        double[] from = {eye[0] - x, eye[1] - y, eye[2] - z};
        double[] way = {look.x * blocks, look.y * blocks, look.z * blocks};
        double[] t = clip(CELL, from, way);
        return t == null || t[2] != 0.0D ? null : hit(x, y, z, t[1], t, from, way);
    }

    private static BlockHit hit(int x, int y, int z, double face, double[] t, double[] from, double[] way) {
        return new BlockHit(x, y, z, (int) face,
                new double[] {from[0] + way[0] * t[0], from[1] + way[1] * t[0], from[2] + way[2] * t[0]}, t[2] != 0.0D);
    }

    private static int low(double eye, double way) {
        return (int) Math.floor(Math.min(eye, eye + way));
    }

    private static int high(double eye, double way) {
        return (int) Math.floor(Math.max(eye, eye + way));
    }

    /** {@code VoxelShape.clip}: how much of the way it takes, the side, and 1 if it begins in there; or null. */
    private static double[] clip(double[] boxes, double[] from, double[] way) {
        double[] nearest = null;
        for (int i = 0; i < boxes.length; i += 6) {
            boolean in = true;
            for (int a = 0; a < 3; a++) {
                double p = from[a] + way[a] * INSIDE;
                in &= p >= boxes[i + a] && p < boxes[i + 3 + a];
            }
            if (in) {
                return new double[] {INSIDE, opposite(way), 1.0D};
            }
        }
        for (int i = 0; i < boxes.length; i += 6) {
            for (int a = 0; a < 3; a++) {
                if (Math.abs(way[a]) <= EPSILON) {
                    continue;
                }
                double t = (boxes[way[a] > 0.0D ? i + a : i + 3 + a] - from[a]) / way[a];
                if (t > 0.0D && t < (nearest == null ? 1.0D : nearest[0]) && within(boxes, i, from, way, a, t)) {
                    nearest = new double[] {t, side(a, way[a] < 0.0D), 0.0D};
                }
            }
        }
        return nearest;
    }

    private static boolean within(double[] boxes, int i, double[] from, double[] way, int axis, double t) {
        for (int a = 0; a < 3; a++) {
            double p = from[a] + way[a] * t;
            if (a != axis && !(p > boxes[i + a] - EPSILON && p < boxes[i + 3 + a] + EPSILON)) {
                return false;
            }
        }
        return true;
    }

    private static int side(int axis, boolean up) {
        return (axis == 0 ? 4 : axis == 1 ? 0 : 2) + (up ? 1 : 0);
    }

    /** {@code Direction.getApproximateNearest(way).getOpposite()}. */
    private static int opposite(double[] way) {
        int most = -1;
        double dot = 0.0D;
        for (int f = 0; f < FACES.length; f++) {
            double d = way[0] * FACES[f][0] + way[1] * FACES[f][1] + way[2] * FACES[f][2];
            if (most < 0 || d > dot) {
                most = f;
                dot = d;
            }
        }
        return most ^ 1;
    }

    /** The cell on that side of it. */
    int besideX() {
        return x + FACES[face][0];
    }

    int besideY() {
        return y + FACES[face][1];
    }

    int besideZ() {
        return z + FACES[face][2];
    }

    boolean sameBlock(BlockHit other) {
        return x == other.x && y == other.y && z == other.z;
    }

    /** {@code FriendlyByteBuf.writeBlockHitResult}. */
    Buf write(Buf out) {
        return out.writePosition14(x, y, z).writeVarInt(face).writeFloat((float) at[0]).writeFloat((float) at[1])
                .writeFloat((float) at[2]).writeBoolean(inside).writeBoolean(false);
    }

    @Override
    public String toString() {
        return x + " " + y + " " + z + " side " + face + (inside ? " inside" : "");
    }
}
