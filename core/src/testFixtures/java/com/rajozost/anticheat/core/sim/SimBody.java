package com.rajozost.anticheat.core.sim;

/** One player's body on flat ground, moved by vanilla's rules. */
final class SimBody {

    static final double FLOOR = 64D;

    double x;
    double y = FLOOR;
    double z;
    double vx;
    double vy;
    double vz;
    boolean ground = true;

    /** A tick's walk towards {@code (dx, dz)}, a unit vector or 0. */
    void step(double dx, double dz, boolean sprint, boolean jump) {
        if (jump && ground) {
            vy = 0.42D;
            vx += sprint ? dx * 0.2D : 0D;
            vz += sprint ? dz * 0.2D : 0D;
        }
        double push = ground ? sprint ? 0.13D : 0.1D : sprint ? 0.026D : 0.02D;
        double friction = ground && !jump ? 0.546D : 0.91D;
        vx += dx * 0.98D * push;
        vz += dz * 0.98D * push;
        x += vx;
        z += vz;
        y += vy;
        ground = y <= FLOOR;
        if (ground) {
            y = FLOOR;
            vy = 0D;
        }
        vy = (vy - 0.08D) * 0.98D;
        vx *= friction;
        vz *= friction;
    }

    void knock(double fromX, double fromZ, double strength) {
        double dx = x - fromX;
        double dz = z - fromZ;
        double d = Math.max(1.0E-3D, Math.sqrt(dx * dx + dz * dz));
        vx = vx / 2D + dx / d * strength;
        vz = vz / 2D + dz / d * strength;
        // It is on the ground until its next move.
        vy = ground ? 0.4D : Math.min(0.4D, vy / 2D + 0.4D);
    }
}