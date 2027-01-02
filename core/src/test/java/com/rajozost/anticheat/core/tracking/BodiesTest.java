package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import com.rajozost.anticheat.geometry.Aabb;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BodiesTest {

    private static final double NO_BOATS = Double.NEGATIVE_INFINITY;

    private final Bodies bodies = new Bodies();
    private long sent = 100L;

    private void ticks(int n, long acked) {
        for (int i = 0; i < n; i++) {
            bodies.tick(acked);
        }
    }

    private boolean free(double x, double y, double z) {
        return bodies.free(x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.8D, z + 0.3D, NO_BOATS, sent)
                && bodies.walkers(x - 0.3D, y, z - 0.3D, x + 0.3D, y + 1.8D, z + 0.3D, sent, new int[8]) == 0;
    }

    @Test
    void onlyWhereItStands() {
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        assertFalse(free(5.5D, 64.0D, 5.0D));
        assertTrue(free(5.7D, 64.0D, 5.0D));
        assertTrue(free(5.0D, 65.9D, 5.0D));
        assertTrue(free(5.0D, 62.1D, 5.0D));
        bodies.scale(1, 2.0D, sent);
        assertFalse(free(5.7D, 64.0D, 5.0D));
        assertFalse(free(5.0D, 65.9D, 5.0D));
    }

    @Test
    void anywhereOnItsWayUntilTheClientSurelyShowsTheEnd() {
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent++);
        ticks(12, sent);
        for (int i = 0; i < 20; i++) {
            bodies.moved(1, 4096, 0, 0, sent++);
        }
        assertFalse(free(5.0D, 64.0D, 5.0D));
        assertFalse(free(15.0D, 64.0D, 5.0D));
        assertFalse(free(25.0D, 64.0D, 5.0D));
        // The client answers up to the last move's own transaction, but not that it has read the move.
        ticks(20, sent - 1);
        assertFalse(free(24.0D, 64.0D, 5.0D));
        sent++;
        ticks(3, sent);
        assertFalse(free(15.0D, 64.0D, 5.0D));
        ticks(20, sent);
        free(15.0D, 64.0D, 5.0D);
        sent++;
        ticks(20, sent);
        assertTrue(free(15.0D, 64.0D, 5.0D));
        assertFalse(free(25.0D, 64.0D, 5.0D));
    }

    @Test
    void playersOnTheirFeetOnlyPush() {
        int[] ids = new int[2];
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        bodies.put(2, true, 9.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        assertTrue(bodies.free(4.0D, 64.0D, 4.0D, 6.0D, 65.0D, 6.0D, NO_BOATS, sent));
        assertEquals(1, bodies.walkers(4.0D, 64.0D, 4.0D, 6.0D, 65.0D, 6.0D, sent, ids));
        assertEquals(1, ids[0]);
        assertEquals(2, bodies.walkers(4.0D, 64.0D, 4.0D, 10.0D, 65.0D, 6.0D, sent, ids));
        assertEquals(-1, bodies.walkers(4.0D, 64.0D, 4.0D, 10.0D, 65.0D, 6.0D, sent, new int[1]));
        bodies.put(3, false, 5.0D, 64.0D, 5.0D, 0.7D, 1.6D, sent);
        assertFalse(bodies.free(4.0D, 64.0D, 4.0D, 6.0D, 65.0D, 6.0D, NO_BOATS, sent));
        assertEquals(1, bodies.walkers(4.0D, 64.0D, 4.0D, 6.0D, 65.0D, 6.0D, sent, ids));
        // Another may stand on or against whom a boat or a horse carries.
        bodies.rides(1, 3, sent);
        assertEquals(0, bodies.walkers(4.0D, 64.0D, 4.0D, 6.0D, 65.0D, 6.0D, sent, ids));
    }

    @Test
    void aMobOnlyPushesOnceTheServerSaysSo() {
        bodies.put(1, false, 5.0D, 64.0D, 5.0D, 0.7D, 2.7D, sent);
        assertFalse(bodies.free(4.0D, 64.0D, 4.0D, 6.0D, 66.0D, 6.0D, NO_BOATS, sent));
        bodies.onlyPushes(1, true);
        assertTrue(bodies.free(4.0D, 64.0D, 4.0D, 6.0D, 66.0D, 6.0D, NO_BOATS, sent));
        assertEquals(1, bodies.walkers(4.0D, 64.0D, 4.0D, 6.0D, 66.0D, 6.0D, sent, new int[2]));
        double[] feet = new double[6];
        assertTrue(bodies.feet(1, feet));
        assertArrayEquals(new double[] {5.0D, 64.0D, 5.0D, 5.0D, 64.0D, 5.0D}, feet, 1.0e-9D);
        // Half as large, a place it had while it was larger is still one of its feet.
        bodies.moved(1, 4096, 0, 0, sent);
        bodies.scale(1, 0.5D, sent);
        assertTrue(bodies.feet(1, feet));
        assertTrue(feet[0] <= 5.0D && feet[3] >= 6.0D && feet[1] <= 64.0D && feet[4] >= 64.0D);
        assertTrue(bodies.halfWidth(1) >= 0.7D && bodies.height(1) >= 2.7D);
        bodies.rides(1, 9, sent);
        assertEquals(0, bodies.walkers(4.0D, 64.0D, 4.0D, 6.0D, 66.0D, 6.0D, sent, new int[2]));
    }

    @Test
    void aRiderIsWhereItsVehicleIs() {
        bodies.put(1, false, 0.0D, 64.0D, 0.0D, 0.7D, 1.6D, sent);
        bodies.put(2, true, 0.0D, 64.0D, 0.0D, 0.3D, 1.8D, sent);
        bodies.rides(2, 1, sent);
        bodies.placed(1, 30.0D, 64.0D, 0.0D, true, sent++);
        assertFalse(free(30.0D, 66.0D, 0.0D));
        assertFalse(free(31.0D, 64.0D, 0.0D));
        assertFalse(free(29.0D, 64.0D, 0.0D));
        assertTrue(free(32.0D, 64.0D, 0.0D));
        bodies.rides(2, -1, sent);
        assertFalse(free(30.8D, 64.0D, 0.0D));
        ticks(30, sent + 1);
        bodies.placed(2, 31.0D, 64.0D, 0.0D, true, ++sent);
        assertFalse(free(31.0D, 64.0D, 0.0D));
    }

    @Test
    void aMobOnABoatOnlyPushes() {
        int[] ids = new int[4];
        bodies.put(1, false, 30.0D, 64.0D, 0.0D, 0.9D, 0.5D, sent);
        bodies.boat(1, 0.6875D);
        bodies.put(2, false, 0.0D, 64.0D, 0.0D, 0.45D, 1.4D, sent);
        bodies.onlyPushes(2, true);
        bodies.rides(2, 1, sent++);
        // The client may not have read it yet.
        assertEquals(1, bodies.walkers(-1.0D, 64.0D, -1.0D, 1.0D, 65.0D, 1.0D, sent, ids));
        ticks(20, sent);
        assertTrue(free(0.0D, 64.0D, 0.0D));
        assertTrue(bodies.free(29.0D, 65.0D, -1.0D, 31.0D, 66.0D, 1.0D, NO_BOATS, sent));
        assertEquals(1, bodies.walkers(29.0D, 65.0D, -1.0D, 31.0D, 66.0D, 1.0D, sent, ids));
        assertEquals(2, ids[0]);
        double[] feet = new double[6];
        assertTrue(bodies.feet(2, feet));
        assertTrue(feet[0] < 29.2D && feet[3] > 30.8D && feet[0] > 29.0D && feet[3] < 31.0D);
        assertTrue(feet[1] < 63.5D && feet[4] > 64.5D);
        // Three blocks beside it nobody pushes.
        assertTrue(free(33.0D, 64.0D, 0.0D));
    }

    @Test
    void nobodyRidesItsOwnRider() {
        bodies.put(1, false, 0.0D, 64.0D, 0.0D, 0.7D, 1.6D, sent);
        bodies.put(2, false, 9.0D, 64.0D, 0.0D, 0.7D, 1.6D, sent);
        bodies.rides(1, 2, sent);
        bodies.rides(2, 1, sent++);
        ticks(20, sent);
        assertTrue(free(0.0D, 64.0D, 0.0D));
        assertFalse(free(9.0D, 64.0D, 0.0D));
    }

    @Test
    void neverFreeWhereAClientShowsARider() {
        Random random = new Random(7L);
        int met = 0;
        int free = 0;
        for (int round = 0; round < 400; round++) {
            Bodies told = new Bodies();
            boolean boat = random.nextBoolean();
            int delay = random.nextInt(12);
            told.put(1, false, 0.0D, 64.0D, 0.0D, 0.9D, 1.0D, 0L);
            told.put(2, false, 2.0D, 64.0D, 0.0D, 0.45D, 1.4D, 0L);
            told.onlyPushes(2, true);
            if (boat) {
                told.boat(1, 0.6875D);
            } else {
                told.onlyPushes(1, true);
            }
            // Of the vehicle, then of the mob: what the server wrote in each tick, and where each is shown and goes.
            double[][] sentTo = new double[200][];
            double[][] sentMob = new double[200][];
            int[] sentRide = new int[200];
            double[] at = {0.0D, 0.0D};
            double[] vehicle = {0.0D, 0.0D};
            double[] goal = {0.0D, 0.0D};
            double[] mob = {2.0D, 0.0D};
            double[] mobGoal = {2.0D, 0.0D};
            int steps = 0;
            int mobSteps = 0;
            boolean rides = false;
            boolean shownRiding = false;
            int off = -1;
            double[] seat = {0.0D, 0.0D};
            double x = 0.0D;
            double z = 0.0D;
            double ox = 0.0D;
            double oz = 0.0D;
            boolean pushedBefore = false;
            for (int t = 1; t < 200; t++) {
                if (random.nextInt(4) == 0) {
                    int dx = random.nextInt(4096) - 2048;
                    int dz = random.nextInt(4096) - 2048;
                    at[0] += dx / 4096.0D;
                    at[1] += dz / 4096.0D;
                    told.moved(1, dx, 0, dz, t - 1);
                    sentTo[t] = at.clone();
                }
                if (random.nextInt(30) == 0) {
                    rides = !rides;
                    told.rides(2, rides ? 1 : -1, t - 1);
                    sentRide[t] = rides ? 1 : -1;
                    off = rides ? -1 : t + random.nextInt(3);
                }
                if (t == off) {
                    sentMob[t] = new double[]{at[0] + random.nextDouble() * 4.0D - 2.0D, at[1] + 1.0D};
                    told.placed(2, sentMob[t][0], 64.0D, sentMob[t][1], true, t - 1);
                }
                int read = t - delay;
                if (read < 1) {
                    told.tick(-1L);
                    continue;
                }
                told.tick(read);
                x += (random.nextDouble() - 0.5D) * 0.6D;
                z += (random.nextDouble() - 0.5D) * 0.6D;
                double x0 = Math.min(x, ox) - 0.3D;
                double z0 = Math.min(z, oz) - 0.3D;
                double x1 = Math.max(x, ox) + 0.3D;
                double z1 = Math.max(z, oz) + 0.3D;
                boolean isFree = told.free(x0, 64.0D, z0, x1, 65.8D, z1, Double.POSITIVE_INFINITY, t);
                int[] ids = new int[2];
                int n = told.walkers(x0, 64.0D, z0, x1, 65.8D, z1, t, ids);
                isFree &= ids[0] != 2 && ids[1] != 2 && n >= 0;
                if (sentTo[read] != null) {
                    goal = sentTo[read];
                    steps = boat ? 10 : 3;
                }
                if (sentRide[read] != 0) {
                    shownRiding = sentRide[read] > 0;
                    seat[0] = (random.nextDouble() - 0.5D) * 1.8D;
                    seat[1] = (random.nextDouble() - 0.5D) * 1.8D;
                }
                if (sentMob[read] != null) {
                    mobGoal = sentMob[read];
                    mobSteps = 3;
                }
                if (steps > 0) {
                    vehicle[0] += (goal[0] - vehicle[0]) / steps;
                    vehicle[1] += (goal[1] - vehicle[1]) / steps--;
                }
                // The mob pushes in its own tick, before its vehicle seats it (ClientLevel.tickPassenger).
                boolean pushed = Math.abs(mob[0] - x) < 0.75D && Math.abs(mob[1] - z) < 0.75D;
                if (pushed) {
                    double[] feet = new double[6];
                    assertTrue(told.feet(2, feet));
                    assertTrue(mob[0] >= feet[0] - 1.0e-9D && mob[0] <= feet[3] + 1.0e-9D && mob[1] >= feet[2] - 1.0e-9D
                            && mob[1] <= feet[5] + 1.0e-9D, "round " + round + " tick " + t);
                }
                if (shownRiding) {
                    mob[0] = vehicle[0] + seat[0];
                    mob[1] = vehicle[1] + seat[1];
                    mobSteps = 0;
                } else if (mobSteps > 0) {
                    mob[0] += (mobGoal[0] - mob[0]) / mobSteps;
                    mob[1] += (mobGoal[1] - mob[1]) / mobSteps--;
                    pushed |= Math.abs(mob[0] - x) < 0.75D && Math.abs(mob[1] - z) < 0.75D;
                }
                assertFalse(isFree && (pushed || pushedBefore), "round " + round + " tick " + t);
                met += pushed ? 1 : 0;
                free += isFree ? 1 : 0;
                pushedBefore = pushed;
                ox = x;
                oz = z;
            }
        }
        assertTrue(met > 1000, "met " + met);
        assertTrue(free > 1000, "free " + free);
    }

    @Test
    void goneOnceTheClientReadIt() {
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        bodies.destroyed(1, sent);
        ticks(10, sent);
        assertFalse(free(5.0D, 64.0D, 5.0D));
        ticks(4, sent + 1);
        assertFalse(free(5.0D, 64.0D, 5.0D));
        ticks(1, sent + 1);
        assertTrue(free(5.0D, 64.0D, 5.0D));
        assertFalse(bodies.has(1));
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        bodies.newWorld(sent);
        // Sent again in the new world before the client left the old one.
        bodies.put(1, true, 9.0D, 64.0D, 9.0D, 0.3D, 1.8D, sent);
        ticks(20, sent + 1);
        assertTrue(bodies.has(1));
        assertFalse(free(9.0D, 64.0D, 9.0D));
    }

    /** A client that shows every entity as vanilla does never shows one in a place that was called free. */
    @Test
    void neverFreeWhereAClientShowsIt() {
        shownByAClient(new Random(7L), 3, 0);
    }

    /** One that keeps moving is never quite where it was sent to: after a far move it is well behind for a while. */
    @Test
    void neverFreeWhereAClientStillShowsItAfterAFarMove() {
        shownByAClient(new Random(8L), 1, 25);
        shownByAClient(new Random(9L), 2, 60);
    }

    /**
     * What a client picks at the start of a tick is where the last one left the mob, in the box around it; that is its own
     * once it has stood still for five ticks.
     */
    @Test
    void aHitOnAMobMeetsItsBox() {
        Random random = new Random(10L);
        Aabb box = new Aabb();
        for (int round = 0; round < 400; round++) {
            Bodies told = new Bodies();
            boolean quick = round % 2 == 0;
            told.put(1, false, 0.0D, 64.0D, 0.0D, 0.7D, 1.4D, 0L);
            told.onlyPushes(1, quick);
            int delay = random.nextInt(8);
            double[] at = new double[200];
            double shown = 0.0D;
            double goal = 0.0D;
            int steps = 0;
            int still = 0;
            for (int t = 1; t < 200; t++) {
                at[t] = at[t - 1];
                boolean rests = t % 60 > 30;
                if (!rests && random.nextInt(3) > 0) {
                    int dx = random.nextInt(4096) - 2048;
                    at[t] += dx / 4096.0D;
                    told.moved(1, dx, 0, 0, t - 1);
                }
                int read = t - delay;
                if (read < 1) {
                    assertNull(told.mob(1, 0L, t));
                    told.tick(-1L);
                    continue;
                }
                PickTarget mob = told.mob(1, read, t);
                mob.branchBox(0, box);
                String name = "round " + round + " tick " + t + " shown " + shown + " in " + box;
                assertTrue(box.minX <= shown - 0.7D && box.maxX >= shown + 0.7D, name);
                assertTrue(box.minY <= 64.0D && box.maxY >= 65.4D && box.minZ <= -0.7D && box.maxZ >= 0.7D, name);
                if (at[read] != goal) {
                    goal = at[read];
                    steps = quick ? 3 : 10;
                }
                still = at[t] == at[t - 1] ? still + 1 : 0;
                if (still > delay + (quick ? 6 : 13)) {
                    assertEquals(1.4D + 2.0D / 64.0D, box.maxX - box.minX, 1.0e-9D, name);
                }
                told.tick(read);
                if (steps > 0) {
                    shown += (goal - shown) / steps--;
                }
            }
        }
    }

    @Test
    void aHitOnWhatIsNoMobOfItsOwn() {
        bodies.put(1, true, 5.0D, 64.0D, 5.0D, 0.3D, 1.8D, sent);
        bodies.put(2, false, 5.0D, 64.0D, 5.0D, 0.7D, 1.4D, sent);
        assertNull(bodies.mob(1, sent + 1, sent)); // a player
        assertNull(bodies.mob(2, sent + 1, sent)); // a boat
        bodies.onlyPushes(2, true);
        assertNull(bodies.mob(2, sent, sent)); // maybe not there yet
        assertNotNull(bodies.mob(2, sent + 1, sent));
        bodies.rides(2, 9, sent);
        assertNull(bodies.mob(2, sent + 1, sent));
        bodies.rides(2, -1, sent);
        bodies.destroyed(2, sent + 1);
        assertNotNull(bodies.mob(2, sent + 1, sent + 1));
        assertNull(bodies.mob(2, sent + 2, sent + 2));
    }

    /** Each moves in one of {@code every} ticks, and with {@code far} in one of so many moves 20 blocks away or back. */
    private static void shownByAClient(Random random, int every, int far) {
        int met = 0;
        int free = 0;
        for (int round = 0; round < 300; round++) {
            Bodies told = new Bodies();
            int delay = random.nextInt(12);
            double[][] shown = new double[6][];
            double[][] goal = new double[6][];
            int[] steps = new int[6];
            double[][][] sentAt = new double[200 + delay + 1][6][];
            double[][] now = new double[6][];
            for (int i = 0; i < 6; i++) {
                now[i] = new double[]{random.nextInt(4), 64.0D, random.nextInt(4)};
                shown[i] = now[i].clone();
                goal[i] = now[i].clone();
                told.put(i, i % 2 == 0, now[i][0], now[i][1], now[i][2], 0.3D, 1.8D, 0L);
            }
            double x = 0.0D;
            double z = 0.0D;
            double ox = 0.0D;
            double oz = 0.0D;
            boolean pushedBefore = false;
            for (int t = 1; t < 200; t++) {
                // The server's tick t, written after transaction t - 1 and before t.
                for (int i = 0; i < 6; i++) {
                    if (random.nextInt(every) == 0) {
                        int dx = random.nextInt(4096) - 2048;
                        int dz = random.nextInt(4096) - 2048;
                        if (far > 0 && random.nextInt(far) == 0) {
                            dx += (now[i][0] > 10.0D ? -20 : 20) * 4096;
                        }
                        now[i][0] += dx / 4096.0D;
                        now[i][2] += dz / 4096.0D;
                        told.moved(i, dx, 0, dz, t - 1);
                        sentAt[t][i] = now[i].clone();
                    }
                }
                // The client's tick, which has read all up to the server's tick t - delay.
                int read = t - delay;
                if (read < 1) {
                    told.tick(-1L);
                    continue;
                }
                told.tick(read);
                x += (random.nextDouble() - 0.5D) * 0.6D;
                z += (random.nextDouble() - 0.5D) * 0.6D;
                boolean isFree = told.free(Math.min(x, ox) - 0.3D, 64.0D, Math.min(z, oz) - 0.3D,
                        Math.max(x, ox) + 0.3D, 65.8D, Math.max(z, oz) + 0.3D, NO_BOATS, t)
                        && told.walkers(Math.min(x, ox) - 0.3D, 64.0D, Math.min(z, oz) - 0.3D,
                        Math.max(x, ox) + 0.3D, 65.8D, Math.max(z, oz) + 0.3D, t, new int[6]) == 0;
                boolean pushed = false;
                for (int i = 0; i < 6; i++) {
                    if (sentAt[read][i] != null) {
                        goal[i] = sentAt[read][i];
                        steps[i] = i % 2 == 0 ? 3 : 10;
                    }
                    pushed |= meets(shown[i], x, z);
                    if (steps[i] > 0) {
                        shown[i][0] += (goal[i][0] - shown[i][0]) / steps[i];
                        shown[i][2] += (goal[i][2] - shown[i][2]) / steps[i];
                        steps[i]--;
                    }
                    pushed |= meets(shown[i], x, z);
                }
                // A push after the tick's move moves the player in the next tick, which starts where this one ended.
                assertFalse(isFree && (pushed || pushedBefore), "round " + round + " tick " + t);
                met += pushed ? 1 : 0;
                free += isFree ? 1 : 0;
                pushedBefore = pushed;
                ox = x;
                oz = z;
            }
        }
        assertTrue(met > 1000, "met " + met);
        assertTrue(free > 1000, "free " + free);
    }

    private static boolean meets(double[] at, double x, double z) {
        return Math.abs(at[0] - x) < 0.6D && Math.abs(at[2] - z) < 0.6D;
    }

    @Test
    void nothingIsFreeBeyondItsRoom() {
        for (int i = 0; i <= Bodies.MOST; i++) {
            bodies.put(i, false, 500.0D, 64.0D, 500.0D, 0.3D, 1.8D, sent);
        }
        assertEquals(Bodies.MOST, bodies.size());
        assertFalse(free(0.0D, 64.0D, 0.0D));
        bodies.newWorld(sent);
        ticks(30, sent + 1);
        assertEquals(0, bodies.size());
        assertTrue(free(0.0D, 64.0D, 0.0D));
    }

    /** What the engine has stand in the client's way is at rest where the client surely shows it. */
    @Test
    void boatsStandWhereTheClientShowsThem() {
        double[] box = new double[6];
        bodies.put(1, false, 5.5D, 64.0D, 5.5D, 0.8975D, 0.5625D, sent++);
        bodies.boat(1, 0.6875D);
        assertTrue(bodies.restingBoats().any());
        ticks(10, sent);
        assertEquals(-1, near(7.0D));
        assertFalse(bodies.free(5.0D, 64.0D, 5.0D, 6.0D, 65.0D, 6.0D, 66.0D, sent));
        ticks(2, sent);
        int slot = near(7.0D);
        bodies.restingBoats().copyBox(slot, box, 0);
        assertArrayEquals(new double[] {4.8125D, 64.0D, 4.8125D, 6.1875D, 64.5625D, 6.1875D}, box, 0.0D);
        assertEquals(-1, near(20.0D));
        assertTrue(bodies.free(5.0D, 64.0D, 5.0D, 6.0D, 65.0D, 6.0D, 66.0D, sent));
        assertFalse(bodies.free(5.0D, 64.0D, 5.0D, 6.0D, 65.0D, 6.0D, 64.0D, sent));
        assertEquals(1, bodies.walkers(5.0D, 64.0D, 5.0D, 6.0D, 65.0D, 6.0D, sent, new int[8]));

        bodies.moved(1, 4096, 0, 0, sent++);
        assertEquals(-1, near(7.0D));
        ticks(12, sent);
        assertEquals(slot, near(7.0D));

        // Steered by the client, or pushed by a piston there: known again once it was sent somewhere.
        bodies.left(1, sent++);
        ticks(12, sent);
        assertEquals(-1, near(7.0D));
        bodies.moved(1, 0, 0, 0, sent++);
        ticks(12, sent);
        assertEquals(slot, near(7.0D));
        bodies.piston(9, 64, 5);
        ticks(12, sent);
        assertEquals(-1, near(7.0D));

        bodies.destroyed(1, sent++);
        ticks(12, sent);
        assertFalse(bodies.restingBoats().any());
    }

    private int near(double x) {
        return bodies.restingBoats().next(0, x, 64.0D, 5.5D, 1.0D);
    }
}
