package com.rajozost.anticheat.core.check.keepsprint;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.geometry.VanillaMath;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@link KeepSprintChecks#miss} follows four input axes both ways and takes one square root. It gives bit for bit the
 * distance of the earlier version, which tried all eight key directions with a root each ({@link #reference}, kept here
 * verbatim), for every yaw the client's sine table tells apart.
 */
class KeepSprintFitTest {

    /** {@code onLivingUpdate}'s cutoff up to 1.8, and the sprint jump's boost. */
    private static final double CUTOFF = 0.005D;
    private static final double BOOST = (double) 0.2F;

    private final KeepSprintChecks checks = new KeepSprintChecks(CheckConfig::defaults, v -> { });
    private final double[] dirs = new double[16];

    @Test
    void sameDistanceAsEightDirections() {
        Random rnd = new Random(20261222L);
        int explained = 0;
        int cases = 0;
        // 65,536 steps of the table; the yaw as the client has it, in degrees and any number of turns.
        for (int index = 0; index < 65_536; index++) {
            float yaw = (float) (index * 360.0D / 65_536.0D + 360.0D * (rnd.nextInt(9) - 4));
            float yawRad = yaw * (float) Math.PI / 180.0F;
            float sin = VanillaMath.sin(yawRad);
            float cos = VanillaMath.cos(yawRad);
            checks.directions(sin, cos);
            directions(sin, cos, dirs);
            for (int i = 0; i < 6; i++) {
                double bx = motion(rnd);
                double bz = motion(rnd);
                double scale = i == 0 ? 0.0D : i == 1 ? 1.0D : Math.pow(0.6D, rnd.nextInt(5));
                double accel = rnd.nextBoolean() ? 0.026D : 0.1D * 1.3D * (1.0D + 0.2D * rnd.nextInt(3));
                boolean jumped = rnd.nextInt(3) == 0;
                double dx;
                double dz;
                if (i < 3) {
                    // A vanilla move: the kept motion plus an input along one key direction, or none.
                    int d = rnd.nextInt(9);
                    double t = d == 8 ? 0.0D : accel * (rnd.nextBoolean() ? 1.0D : rnd.nextDouble());
                    dx = cut(bx * scale) + (d == 8 ? 0.0D : t * dirs[2 * d]);
                    dz = cut(bz * scale) + (d == 8 ? 0.0D : t * dirs[2 * d + 1]);
                } else {
                    dx = motion(rnd);
                    dz = motion(rnd);
                }
                double expected = reference(bx, bz, scale, dx, dz, jumped, accel, sin, cos, dirs);
                double actual = checks.miss(bx, bz, scale, dx, dz, jumped, accel, sin, cos);
                assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual), "yaw " + yaw + ": "
                        + expected + " or " + actual);
                explained += actual < 1.0e-9D ? 1 : 0;
                cases++;
            }
        }
        assertTrue(explained > cases / 3, explained + " of " + cases + " moves lie on an input");
    }

    /** Zero, below the cutoff, or up to a fast move, either way. */
    private static double motion(Random rnd) {
        int kind = rnd.nextInt(8);
        return kind == 0 ? 0.0D : (rnd.nextDouble() - 0.5D) * (kind == 1 ? 0.012D : 1.6D);
    }

    private static double cut(double v) {
        return Math.abs(v) < CUTOFF ? 0.0D : v;
    }

    private static double reference(double bx, double bz, double scale, double dx, double dz, boolean jumped,
                                    double accel, float sin, float cos, double[] dirs) {
        double best = Double.MAX_VALUE;
        for (int j = 0; j < (jumped ? 2 : 1); j++) {
            double rx = dx - cut(bx * scale) + (j == 1 ? sin * BOOST : 0.0D);
            double rz = dz - cut(bz * scale) - (j == 1 ? cos * BOOST : 0.0D);
            best = Math.min(best, Math.sqrt(rx * rx + rz * rz));
            for (int i = 0; i < 16; i += 2) {
                double ux = dirs[i];
                double uz = dirs[i + 1];
                double t = Math.max(0.0D, Math.min(accel, rx * ux + rz * uz));
                double ex = rx - t * ux;
                double ez = rz - t * uz;
                best = Math.min(best, Math.sqrt(ex * ex + ez * ez));
            }
        }
        return best;
    }

    private static void directions(float sin, float cos, double[] out) {
        int i = 0;
        for (int strafe = -1; strafe <= 1; strafe++) {
            for (int forward = -1; forward <= 1; forward++) {
                if (strafe == 0 && forward == 0) {
                    continue;
                }
                double ux = strafe * cos - forward * sin;
                double uz = forward * cos + strafe * sin;
                double len = Math.sqrt(ux * ux + uz * uz);
                out[i++] = ux / len;
                out[i++] = uz / len;
            }
        }
    }
}
