package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * Where a bait block goes for one player: air that a bot finds and a person cannot see, meet or sweep the crosshair over
 * by turning round. Finds the nearest such block to the eye, which is the one most bots dig first. Not thread-safe; no
 * allocation.
 */
public final class BaitCell {

    /** The server's world. */
    public interface Air {
        boolean at(int x, int y, int z);
    }

    /** Above the feet: a jump takes the head to 3.05, and the bait goes as soon as the player rises. */
    static final double ABOVE_FEET = 3.0D;
    /** From the eye to the middle of the block: in reach of every bot and of vanilla. */
    static final double FARTHEST = 4.3D;
    /**
     * Every corner lies this far behind the plane through the eye across the look, so no field of view shows it, also
     * with a few degrees turned before the block arrives.
     */
    static final double BEHIND = 0.4D;
    /** Cosine of the angle from the look (78 degrees). */
    private static final double ON_SCREEN = 0.2D;
    private static final int AROUND = 4;
    private static final double EYE = 1.62D;
    private static final double STEP = 0.1D;

    private final Vec3 look = new Vec3();
    private double distance;
    private int x;
    private int y;
    private int z;

    /** Looks for a block for a player with its feet here; true if there is one, in {@link #x}, {@link #y}, {@link #z}. */
    public boolean find(double feetX, double feetY, double feetZ, float yaw, float pitch, Air air) {
        LookVector.vanilla(yaw, pitch, look);
        double eyeY = feetY + EYE;
        int lowest = (int) Math.ceil(feetY + ABOVE_FEET - 1.0E-6D);
        double from = 0.0D;
        // The nearest first; one the world does not allow gives way to the next.
        while (nearestBeyond(from, feetX, eyeY, feetZ, lowest)) {
            if (air.at(x, y, z) && clear(feetX, eyeY, feetZ, air)) {
                return true;
            }
            from = distance(x, y, z, feetX, eyeY, feetZ) + 1.0E-9D;
        }
        return false;
    }

    private boolean nearestBeyond(double from, double eyeX, double eyeY, double eyeZ, int lowest) {
        double nearest = FARTHEST;
        boolean found = false;
        int centreX = (int) Math.floor(eyeX);
        int centreZ = (int) Math.floor(eyeZ);
        int foundX = 0;
        int foundY = 0;
        int foundZ = 0;
        for (int cy = lowest; cy + 0.5D - eyeY <= FARTHEST; cy++) {
            for (int cx = centreX - AROUND; cx <= centreX + AROUND; cx++) {
                for (int cz = centreZ - AROUND; cz <= centreZ + AROUND; cz++) {
                    double distance = distance(cx, cy, cz, eyeX, eyeY, eyeZ);
                    if (distance > from && distance < nearest && forward(cx - eyeX, cy - eyeY, cz - eyeZ) <= -BEHIND) {
                        nearest = distance;
                        foundX = cx;
                        foundY = cy;
                        foundZ = cz;
                        found = true;
                    }
                }
            }
        }
        if (found) {
            distance = nearest;
            x = foundX;
            y = foundY;
            z = foundZ;
        }
        return found;
    }

    /** A player with its feet here has turned to this block: it may be at the edge of the widest screen. */
    public boolean turnedTo(double feetX, double feetY, double feetZ, float yaw, float pitch, int x, int y, int z) {
        LookVector.vanilla(yaw, pitch, look);
        double dx = x + 0.5D - feetX;
        double dy = y + 0.5D - feetY - EYE;
        double dz = z + 0.5D - feetZ;
        return look.x * dx + look.y * dy + look.z * dz > ON_SCREEN * Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** How far along the look the block's foremost corner lies; negative: all of it is behind the eye. */
    private double forward(double dx, double dy, double dz) {
        return look.x * (look.x > 0.0D ? dx + 1.0D : dx) + look.y * (look.y > 0.0D ? dy + 1.0D : dy)
                + look.z * (look.z > 0.0D ? dz + 1.0D : dz);
    }

    private static double distance(int x, int y, int z, double eyeX, double eyeY, double eyeZ) {
        double dx = x + 0.5D - eyeX;
        double dy = y + 0.5D - eyeY;
        double dz = z + 0.5D - eyeZ;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Nothing between the eye and the middle of the block: bots leave out what they cannot see. */
    private boolean clear(double eyeX, double eyeY, double eyeZ, Air air) {
        double dx = x + 0.5D - eyeX;
        double dy = y + 0.5D - eyeY;
        double dz = z + 0.5D - eyeZ;
        int steps = (int) Math.ceil(distance(x, y, z, eyeX, eyeY, eyeZ) / STEP);
        int lastX = x;
        int lastY = y;
        int lastZ = z;
        for (int i = 0; i < steps; i++) {
            double part = (double) i / steps;
            int cx = (int) Math.floor(eyeX + dx * part);
            int cy = (int) Math.floor(eyeY + dy * part);
            int cz = (int) Math.floor(eyeZ + dz * part);
            if (cx == lastX && cy == lastY && cz == lastZ) {
                continue;
            }
            lastX = cx;
            lastY = cy;
            lastZ = cz;
            if (!air.at(cx, cy, cz)) {
                return false;
            }
        }
        return true;
    }

    /** From the eye to the middle of the block found. */
    public double distance() {
        return distance;
    }

    public int x() {
        return x;
    }

    public int y() {
        return y;
    }

    public int z() {
        return z;
    }
}
