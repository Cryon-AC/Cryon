package com.rajozost.anticheat.core.sim;

import java.util.Arrays;
import java.util.Random;

/**
 * How a 1.21.11 client's player gets through its blocks: {@code Entity.collide} with its clipping axis by axis, its
 * steps and its 1.0E-7 of play, and the pose that fits ({@code Player.updatePlayerPose}). What moves it is up to the
 * caller, or {@link #wander}. Written from the client's code, apart from Cryon's own collision code, which it tests.
 */
public final class ModernMover {

    /** The blocks the client sees. */
    public interface Blocks {
        /** The boxes of the block in the cell, six numbers each, from the cell's corner ({@code BlockTable.boxes}). */
        double[] boxes(int x, int y, int z);
    }

    private static final double PLAY = 1.0E-7D;
    /** {@code EntityDimensions} of standing, crouching and swimming (or crawling). */
    private static final float[] HEIGHTS = {1.8F, 1.5F, 0.6F};

    private static final float[] EYES = {1.62F, 1.27F, 0.4F};

    private final Blocks blocks;
    public double x;
    public double y;
    public double z;
    public double motionX;
    public double motionY;
    public double motionZ;
    public boolean onGround;
    public float scale = 1.0F;
    public float stepHeight = 0.6F;
    private int pose;
    /** Of {@link #wander}. */
    public float yaw;
    private double speed;
    /** Holds shift, of {@link #wander}. */
    public boolean sneak;
    private final double[] before = new double[3];
    private double wantedX;
    private double wantedZ;
    // The colliders of one move, six numbers each in the world.
    private double[] near = new double[6 * 64];
    private int count;

    public ModernMover(Blocks blocks) {
        this.blocks = blocks;
    }

    public void place(double x, double y, double z) {
        this.x = x;
        this.y = y;
        this.z = z;
        motionX = 0.0D;
        motionY = 0.0D;
        motionZ = 0.0D;
        onGround = false;
    }

    /** The server's pose for it: its own until the next tick ends ({@code Entity.onSyncedDataUpdated}). */
    public void told(int pose) {
        this.pose = pose;
    }

    /** 0 standing, 1 crouching, 2 swimming. */
    public int pose() {
        return pose;
    }

    /** {@code getEyePosition}. */
    public double eyeY() {
        return y + EYES[pose] * scale;
    }

    private double[] box(int pose) {
        double half = 0.6F * scale / 2.0F;
        return new double[] {x - half, y, z - half, x + half, y + HEIGHTS[pose] * scale, z + half};
    }

    /** {@code updatePlayerPose}, after the move. */
    public void updatePose(boolean sneak) {
        if (!fits(2)) {
            return;
        }
        int wanted = sneak ? 1 : 0;
        pose = fits(wanted) ? wanted : fits(1) ? 1 : 2;
    }

    private boolean fits(int pose) {
        double[] b = box(pose);
        collect(b);
        for (int i = 0; i < 6 * count; i += 6) {
            if (b[0] + PLAY < near[i + 3] && b[3] - PLAY > near[i] && b[1] + PLAY < near[i + 4]
                    && b[4] - PLAY > near[i + 1] && b[2] + PLAY < near[i + 5] && b[5] - PLAY > near[i + 2]) {
                return false;
            }
        }
        return true;
    }

    /** {@code Player.isColliding}: a block that comes back where the player stands. */
    public boolean collides(int bx, int by, int bz) {
        return collides(bx, by, bz, blocks.boxes(bx, by, bz));
    }

    /** As {@link #collides(int, int, int)} for a block that is not there yet. */
    public boolean collides(int bx, int by, int bz, double[] c) {
        double[] b = box(pose);
        for (int i = 0; i < c.length; i += 6) {
            if (b[0] + PLAY < bx + c[i + 3] && b[3] - PLAY > bx + c[i] && b[1] + PLAY < by + c[i + 4]
                    && b[4] - PLAY > by + c[i + 1] && b[2] + PLAY < bz + c[i + 5] && b[5] - PLAY > bz + c[i + 2]) {
                return true;
            }
        }
        return false;
    }

    /**
     * A tick of someone who runs into everything: turns now and then, jumps, and is knocked away once in a while. The
     * accelerations are about the game's; which moves they lead to does not matter to its collisions.
     */
    public void wander(Random random) {
        if (random.nextInt(15) == 0) {
            yaw = random.nextInt(8) * 45F + (random.nextBoolean() ? 0F : random.nextFloat() * 40F);
            speed = random.nextInt(3) * 0.065D;
            sneak = random.nextInt(4) == 0;
        }
        double push = onGround ? speed : speed * 0.2D;
        double friction = onGround ? 0.546D : 0.91D;
        motionX += push * Math.sin(Math.toRadians(yaw));
        motionZ += push * Math.cos(Math.toRadians(yaw));
        if (onGround && random.nextInt(8) == 0) {
            motionY = 0.42D;
        } else if (random.nextInt(150) == 0) {
            motionX = random.nextGaussian();
            motionY = random.nextGaussian() * 0.5D;
            motionZ = random.nextGaussian();
        }
        before[0] = x;
        before[1] = y;
        before[2] = z;
        wantedX = x + motionX;
        wantedZ = z + motionZ;
        move();
        updatePose(sneak);
        motionX = Math.abs(motionX) < 0.003D ? 0.0D : motionX * friction;
        motionZ = Math.abs(motionZ) < 0.003D ? 0.0D : motionZ * friction;
        motionY = (motionY - 0.08D) * 0.98D;
    }

    /** The last {@link #wander} ran into something ({@code horizontalCollision}, but for its slopes). */
    public boolean stopped() {
        return Math.abs(x - wantedX) > 1.0E-5D || Math.abs(z - wantedZ) > 1.0E-5D;
    }

    /**
     * Goes on for {@code distance} the way that the last {@link #wander} was stopped on, whatever is there. False if
     * nothing stopped it, or if one that crawls could have gone there in the same tick.
     */
    public boolean clip(double distance) {
        double missedX = wantedX - x;
        double missedZ = wantedZ - z;
        double missed = Math.sqrt(missedX * missedX + missedZ * missedZ);
        if (missed < 0.02D) {
            return false;
        }
        ModernMover low = new ModernMover(blocks);
        low.scale = scale;
        low.stepHeight = stepHeight;
        low.place(before[0], before[1], before[2]);
        low.pose = 2;
        low.onGround = true;
        double toX = x + missedX / missed * distance;
        double toZ = z + missedZ / missed * distance;
        low.motionX = toX - low.x;
        low.motionY = y - low.y;
        low.motionZ = toZ - low.z;
        low.move();
        if (Math.abs(low.x - toX) + Math.abs(low.z - toZ) < 1.0E-6D) {
            return false;
        }
        x = toX;
        z = toZ;
        return true;
    }

    /** {@code Entity.move} by the motion; what it ran into stops it on that axis. */
    public void move() {
        double[] wanted = {motionX, motionY, motionZ};
        double[] moved = collide(wanted);
        if (moved[0] * moved[0] + moved[1] * moved[1] + moved[2] * moved[2] > PLAY) {
            x += moved[0];
            y += moved[1];
            z += moved[2];
        }
        onGround = moved[1] != motionY && motionY < 0.0D;
        if (Math.abs(moved[0] - motionX) > 1.0E-5D) {
            motionX = 0.0D;
        }
        if (Math.abs(moved[2] - motionZ) > 1.0E-5D) {
            motionZ = 0.0D;
        }
        if (moved[1] != motionY) {
            motionY = 0.0D;
        }
    }

    private double[] collide(double[] wanted) {
        double[] box = box(pose);
        collect(expand(box, wanted[0], wanted[1], wanted[2]));
        double[] plain = clip(wanted, box);
        boolean landed = wanted[1] != plain[1] && wanted[1] < 0.0D;
        if (!(landed || onGround) || wanted[0] == plain[0] && wanted[2] == plain[2]) {
            return plain;
        }
        double[] from = landed ? move(box, 0.0D, plain[1], 0.0D) : box;
        double[] reach = expand(from, wanted[0], stepHeight, wanted[2]);
        collect(landed ? reach : expand(reach, 0.0D, -1.0E-5F, 0.0D));
        for (float up : heights(from[1], (float) plain[1])) {
            double[] stepped = clip(new double[] {wanted[0], up, wanted[2]}, from);
            if (stepped[0] * stepped[0] + stepped[2] * stepped[2] > plain[0] * plain[0] + plain[2] * plain[2]) {
                stepped[1] -= box[1] - from[1];
                return stepped;
            }
        }
        return plain;
    }

    /** {@code collectCandidateStepUpHeights}. */
    private float[] heights(double feet, float plain) {
        float[] out = new float[2 * count];
        int n = 0;
        for (int i = 0; i < 6 * count; i += 6) {
            for (int k = 1; k < 6; k += 3) {
                float up = (float) (near[i + k] - feet);
                if (up >= 0.0F && up != plain && up <= stepHeight) {
                    out[n++] = up;
                }
            }
        }
        out = Arrays.copyOf(out, n);
        Arrays.sort(out);
        return out;
    }

    /** {@code collideWithShapes}: y, then the longer of x and z. */
    private double[] clip(double[] wanted, double[] box) {
        double[] out = new double[3];
        int[] axes = Math.abs(wanted[0]) < Math.abs(wanted[2]) ? new int[] {1, 2, 0} : new int[] {1, 0, 2};
        for (int axis : axes) {
            double[] at = move(box, out[0], out[1], out[2]);
            double d = wanted[axis];
            int u = axis == 0 ? 1 : 0;
            int v = axis == 2 ? 1 : 2;
            for (int i = 0; i < 6 * count && d != 0.0D; i += 6) {
                if (Math.abs(d) < PLAY) {
                    d = 0.0D;
                } else if (at[u] + PLAY < near[i + u + 3] && at[u + 3] - PLAY > near[i + u]
                        && at[v] + PLAY < near[i + v + 3] && at[v + 3] - PLAY > near[i + v]) {
                    if (d > 0.0D && near[i + axis] - at[axis + 3] >= -PLAY) {
                        d = Math.min(d, near[i + axis] - at[axis + 3]);
                    } else if (d < 0.0D && near[i + axis + 3] - at[axis] <= PLAY) {
                        d = Math.max(d, near[i + axis + 3] - at[axis]);
                    }
                }
            }
            out[axis] = d;
        }
        return out;
    }

    private void collect(double[] b) {
        count = 0;
        // BlockCollisions looks a cell further to every side: fences and walls reach half a block above theirs, and the
        // arm of a piston's head a quarter out of its back.
        for (int bx = floor(b[0] - PLAY) - 1; bx <= floor(b[3] + PLAY) + 1; bx++) {
            for (int by = floor(b[1] - PLAY) - 1; by <= floor(b[4] + PLAY) + 1; by++) {
                for (int bz = floor(b[2] - PLAY) - 1; bz <= floor(b[5] + PLAY) + 1; bz++) {
                    double[] c = blocks.boxes(bx, by, bz);
                    for (int i = 0; i < c.length; i += 6) {
                        if (near.length < 6 * count + 6) {
                            near = Arrays.copyOf(near, 2 * near.length);
                        }
                        int n = 6 * count++;
                        near[n] = bx + c[i];
                        near[n + 1] = by + c[i + 1];
                        near[n + 2] = bz + c[i + 2];
                        near[n + 3] = bx + c[i + 3];
                        near[n + 4] = by + c[i + 4];
                        near[n + 5] = bz + c[i + 5];
                    }
                }
            }
        }
    }

    private static double[] move(double[] b, double dx, double dy, double dz) {
        return new double[] {b[0] + dx, b[1] + dy, b[2] + dz, b[3] + dx, b[4] + dy, b[5] + dz};
    }

    private static double[] expand(double[] b, double dx, double dy, double dz) {
        return new double[] {b[0] + Math.min(dx, 0.0D), b[1] + Math.min(dy, 0.0D), b[2] + Math.min(dz, 0.0D),
            b[3] + Math.max(dx, 0.0D), b[4] + Math.max(dy, 0.0D), b[5] + Math.max(dz, 0.0D)};
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
