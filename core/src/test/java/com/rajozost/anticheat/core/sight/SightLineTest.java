package com.rajozost.anticheat.core.sight;

import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Players walk a town: nobody who can be seen on the viewer's screen may be hidden there, at any ping. */
class SightLineTest {

    private static final int SIZE = 64;
    private static final int HEIGHT = 12;
    private static final int TICKS = 900;
    private static final int PLAYERS = 10;

    private final boolean[] blocks = new boolean[SIZE * SIZE * HEIGHT];
    private final BlockView view = (x, y, z, acked) -> solid(x, y, z);

    @Test
    void aWallHidesAndADoorDoesNot() {
        fill(0, 0, 0, SIZE - 1, 0, SIZE - 1, true);
        fill(20, 1, 0, 20, 6, SIZE - 1, true);
        EyeReach.Motion m = standing(15.5D, 1.0D, 30.5D);
        double[] target = {24.0D, 1.0D, 30.0D, 24.6D, 2.8D, 30.6D};
        SightLine.Scratch scratch = new SightLine.Scratch();
        EyeReach reach = new EyeReach();
        assertTrue(new SightLine().hidden(reach.after(m, 4, view), target, view, scratch));
        SightLine line = new SightLine();
        assertTrue(line.hidden(reach.after(m, 4, view), target, view, scratch));
        fill(20, 1, 30, 20, 2, 30, false);
        assertFalse(line.hidden(reach.after(m, 4, view), target, view, scratch), "the wall it remembers has a door");
    }

    @Test
    void theEyeStaysOnItsSideOfAWall() {
        fill(0, 0, 0, SIZE - 1, 0, SIZE - 1, true);
        fill(20, 1, 0, 20, 8, SIZE - 1, true);
        EyeReach.Motion m = standing(19.7D, 1.0D, 30.5D);
        m.maxVx = 0.28D;
        assertEquals(19.7D, new EyeReach().after(m, 6, view)[3], 1.0e-9D);
        fill(20, 1, 30, 20, 3, 30, false);
        assertTrue(new EyeReach().after(m, 6, view)[3] > 21.0D, "through the door");
    }

    @Test
    void nobodyVisibleIsHiddenAtAnyPing() {
        town(new Random(5));
        Walker[] players = new Walker[PLAYERS];
        Random random = new Random(7);
        for (int i = 0; i < PLAYERS; i++) {
            players[i] = new Walker(random);
        }
        for (int trip = 1; trip <= 7; trip += 3) {
            play(players, trip);
        }
    }

    private void play(Walker[] players, int roundTrip) {
        int up = roundTrip / 2;
        int down = roundTrip - up;
        EyeReach reach = new EyeReach();
        SightLine.Scratch scratch = new SightLine.Scratch();
        double[] target = new double[6];
        long unseen = 0;
        long hidden = 0;
        for (Walker viewer : players) {
            for (Walker other : players) {
                SightLine line = new SightLine();
                for (int now = 10; other != viewer && now < TICKS - down; now++) {
                    EyeReach.Motion m = viewer.motion(now - up);
                    other.drawn(now, target);
                    boolean hide = !line.seen(m.x, m.y + m.highEye, m.z, target, view)
                            && line.hidden(reach.after(m, roundTrip + 1, view), target, view, scratch);
                    boolean sees = sees(viewer.at[now + down], other.at[now]);
                    assertFalse(hide && sees, "round trip " + roundTrip + ", tick " + now);
                    unseen += sees ? 0 : 1;
                    hidden += hide ? 1 : 0;
                }
            }
        }
        assertTrue(hidden > unseen * 0.5D, "round trip " + roundTrip + ": hides " + hidden + " of " + unseen);
    }

    /** Sampled: a line from the eye to any of 45 points of the body. */
    private boolean sees(double[] eye, double[] body) {
        for (int i = 0; i < 45; i++) {
            if (SightLine.free(eye[0], eye[1] + 1.62D, eye[2], body[0] - 0.29D + i % 3 * 0.29D,
                    body[1] + 0.02D + i / 9 * 0.44D, body[2] - 0.29D + i / 3 % 3 * 0.29D, view)) {
                return true;
            }
        }
        return false;
    }

    private static EyeReach.Motion standing(double x, double y, double z) {
        EyeReach.Motion m = new EyeReach.Motion();
        m.x = x;
        m.y = y;
        m.z = z;
        m.vy = -0.0784D;
        m.lowEye = 1.54D;
        m.highEye = 1.62D;
        m.acceleration = 0.13D;
        return m;
    }

    private void town(Random random) {
        fill(0, 0, 0, SIZE - 1, 0, SIZE - 1, true);
        for (int x = 3; x < SIZE - 12; x += 14) {
            for (int z = 3; z < SIZE - 12; z += 14) {
                int wide = 7 + random.nextInt(4);
                int deep = 7 + random.nextInt(4);
                int high = 4 + random.nextInt(4);
                fill(x, 1, z, x + wide, high, z + deep, true);
                fill(x + 1, 1, z + 1, x + wide - 1, high - 1, z + deep - 1, false);
                fill(x + 3, 1, z, x + 3, 2, z, false);
                fill(x, 2, z + 3, x, 2, z + 4, false);
            }
        }
    }

    private void fill(int x0, int y0, int z0, int x1, int y1, int z1, boolean solid) {
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    blocks[(y * SIZE + z) * SIZE + x] = solid;
                }
            }
        }
    }

    /** Outside the town everything is solid. */
    private boolean solid(int x, int y, int z) {
        return x < 0 || y < 0 || z < 0 || x >= SIZE || z >= SIZE || y < HEIGHT && blocks[(y * SIZE + z) * SIZE + x];
    }

    /** Sprints about and jumps with vanilla's friction, acceleration and jump boost. */
    private final class Walker {
        final double[][] at = new double[TICKS][];
        private final double[][] speed = new double[TICKS][];

        Walker(Random random) {
            double x;
            double z;
            do {
                x = 1.5D + random.nextInt(SIZE - 2);
                z = 1.5D + random.nextInt(SIZE - 2);
            } while (!fits(x, 1.0D, z));
            double y = 1.0D;
            double vx = 0.0D;
            double vy = 0.0D;
            double vz = 0.0D;
            double angle = 0.0D;
            boolean ground = true;
            for (int t = 0; t < TICKS; t++) {
                if (random.nextInt(20) == 0) {
                    angle = random.nextDouble() * Math.PI * 2.0D;
                }
                if (ground && random.nextInt(15) == 0) {
                    vy = 0.42D;
                    vx += Math.cos(angle) * 0.2D;
                    vz += Math.sin(angle) * 0.2D;
                }
                double push = ground ? 0.127D : 0.026D;
                vx += Math.cos(angle) * push;
                vz += Math.sin(angle) * push;
                vx = fits(x + vx, y, z) ? vx : 0.0D;
                x += vx;
                vz = fits(x, y, z + vz) ? vz : 0.0D;
                z += vz;
                double friction = ground ? 0.546D : 0.91D;
                ground = false;
                if (fits(x, y + vy, z)) {
                    y += vy;
                } else {
                    ground = vy < 0.0D;
                    y = ground ? Math.floor(y + 1.0e-6D) : y;
                    vy = 0.0D;
                }
                at[t] = new double[] {x, y, z};
                speed[t] = new double[] {vx, vy, vz};
                vx *= friction;
                vz *= friction;
                vy = (vy - 0.08D) * 0.98D;
            }
        }

        private boolean fits(double x, double y, double z) {
            for (int i = 0; i < 12; i++) {
                if (solid((int) Math.floor(x + ((i & 1) == 0 ? -0.3D : 0.3D)),
                        (int) Math.floor(y + 1.0e-6D + (i >> 2) * 0.899D),
                        (int) Math.floor(z + ((i & 2) == 0 ? -0.3D : 0.3D)))) {
                    return false;
                }
            }
            return true;
        }

        EyeReach.Motion motion(int t) {
            EyeReach.Motion m = standing(at[t][0], at[t][1], at[t][2]);
            m.minVx = m.maxVx = speed[t][0];
            m.vy = speed[t][1];
            m.minVz = m.maxVz = speed[t][2];
            return m;
        }

        /** Where a client may draw the player: its last places, which it glides between. */
        double[] drawn(int t, double[] out) {
            for (int axis = 0; axis < 3; axis++) {
                double min = Double.POSITIVE_INFINITY;
                double max = Double.NEGATIVE_INFINITY;
                for (int i = 0; i <= 3; i++) {
                    min = Math.min(min, at[t - i][axis]);
                    max = Math.max(max, at[t - i][axis]);
                }
                out[axis] = min - (axis == 1 ? 0.0D : 0.3D);
                out[axis + 3] = max + (axis == 1 ? 1.8D : 0.3D);
            }
            return out;
        }
    }
}
