package com.rajozost.anticheat.core.check.speed;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.geometry.VanillaMath;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SpeedA and SpeedB against a small simulated 1.8.9 client on flat open ground: random keys, turns, sprint, sneak,
 * jumps, sprinting hits, Speed effects and knockback, through a jittery network, with the client's float movement
 * code. Legitimate clients must never fail; speed cheats must be confirmed by the check that sees them.
 */
class SpeedChecksTest {

    private static final long MS = 1_000_000L;
    private static final long TICK = 50 * MS;
    private static final double GROUND = 64.0D;
    private static final int SELF = 7;
    private static final int TARGET = 42;
    private static final MotionView OPEN = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    enum Client {
        VANILLA,
        /** Vanilla movement, but a sprinting hit sends STOP_SPRINTING and START_SPRINTING without slowing (NoStop). */
        NOSTOP,
        /** Vanilla with OptiFine's Fast Math: a 4096-entry sine table indexed by a truncated cast. */
        FAST_MATH,
        /** Ground acceleration x1.3 (a plain speed multiplier). */
        SPEED,
        /** Jumps whenever on the ground and sets 0.55 along the keys at take-off, with less air friction. */
        BHOP,
        /** Vanilla speed, but each air tick turns the whole motion towards the keys (Strafe). */
        STRAFE,
        /** Stays on the ground and multiplies the ground motion by 1.1 each tick (OnGround speed). */
        ONGROUND
    }

    static final class Result {
        long judged;
        long directed;
        final long[] failed = new long[3];
        final int[] confirmed = new int[3];
        final List<String> details = new ArrayList<>();
    }

    private static final class Event implements Comparable<Event> {
        final long nanos;
        final long order;
        final Runnable action;

        Event(long nanos, long order, Runnable action) {
            this.nanos = nanos;
            this.order = order;
            this.action = action;
        }

        @Override
        public int compareTo(Event o) {
            return nanos != o.nanos ? Long.compare(nanos, o.nanos) : Long.compare(order, o.order);
        }
    }

    private static final float[] FAST_SIN = new float[4096];

    static {
        for (int i = 0; i < FAST_SIN.length; i++) {
            FAST_SIN[i] = (float) Math.sin((i + 0.5D) / 4096.0D * Math.PI * 2.0D);
        }
    }

    private static final float RAD_TO_INDEX = (float) (4096.0D / (Math.PI * 2.0D));

    private static float sin(Client c, float rad) {
        return c == Client.FAST_MATH ? FAST_SIN[(int) (rad * RAD_TO_INDEX) & 4095] : VanillaMath.sin(rad);
    }

    private static float cos(Client c, float rad) {
        return c == Client.FAST_MATH ? FAST_SIN[(int) ((rad + (float) Math.PI / 2.0F) * RAD_TO_INDEX) & 4095]
                : VanillaMath.cos(rad);
    }

    static Result simulate(long seed, int seconds, Client client, int downMs, int jitterMs) {
        return simulate(seed, seconds, client, downMs, jitterMs, false);
    }

    /**
     * {@code roof}: a ceiling {@code 1.8 + 0} (odd seeds: every jump is stopped at once) or {@code 1.8 + 0.2} above the
     * floor, and block edges that shorten a sneaking ground move ({@code Entity.moveEntity} steps it towards zero by
     * 0.05 or to 0) without touching the motion.
     */
    static Result simulate(long seed, int seconds, Client client, int downMs, int jitterMs, boolean roof) {
        return simulate(seed, seconds, client, downMs, jitterMs, roof, false);
    }

    /** {@code explosions}: an S27 on about one tick in 40 (its own random stream), so two often share a round trip. */
    static Result simulate(long seed, int seconds, Client client, int downMs, int jitterMs, boolean roof,
                           boolean explosions) {
        return simulate(seed, seconds, client, downMs, jitterMs, roof, explosions, OPEN);
    }

    static Result simulate(long seed, int seconds, Client client, int downMs, int jitterMs, boolean roof,
                           boolean explosions, MotionView view) {
        Random ex = new Random(seed * 31 + 7);
        List<double[]> booms = new ArrayList<>();
        double ceiling = GROUND + (seed % 2 == 1 ? 0.0D : 0.2D);
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        SpeedChecks checks = new SpeedChecks(CheckConfig::defaults, v -> {
            int i = v.check == CheckType.SPEED_A ? 0 : v.check == CheckType.SPEED_B ? 1 : 2;
            r.failed[i]++;
            if (r.details.size() < 6) {
                r.details.add(v.check.id() + " " + v.detail);
            }
        });
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(view));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        wire.add(new Event(0, order[0]++, () -> ctx.serverJoinGame(0, SELF)));
        // The target stands far away: nobody pushes anybody.
        wire.add(new Event(0, order[0]++, () -> ctx.serverSpawnPlayer(0, TARGET, 3200, (int) (GROUND * 32), 3200)));

        // Server side: a transaction every tick, sometimes knockback or a Speed effect between two of them. Each
        // downlink packet is applied by the client at the start of the first tick after it arrived.
        List<long[]> downlink = new ArrayList<>();
        List<double[]> knockback = new ArrayList<>();
        List<Integer> speedAt = new ArrayList<>();
        long end = seconds * 1000L * MS;
        long lastDown = 0;
        short txId = -1;
        int speedLevel = 0;
        for (long t = MS; t < end; t += TICK) {
            long sent = t;
            short id = txId--;
            long arrive = Math.max(lastDown, sent + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastDown = arrive;
            wire.add(new Event(sent, order[0]++, () -> ctx.serverTransaction(sent, 0, id, false)));
            double[] kb = null;
            int effect = -1;
            if (rnd.nextInt(80) == 0) {
                kb = new double[]{rnd.nextGaussian() * 0.4D, 0.36D, rnd.nextGaussian() * 0.4D};
                int vx = (int) (kb[0] * 8000);
                int vy = (int) (kb[1] * 8000);
                int vz = (int) (kb[2] * 8000);
                kb = new double[]{vx / 8000.0D, vy / 8000.0D, vz / 8000.0D};
                wire.add(new Event(sent, order[0]++, () -> ctx.serverEntityVelocity(sent, SELF, vx, vy, vz)));
            } else if (rnd.nextInt(300) == 0) {
                speedLevel = speedLevel == 0 ? 1 + rnd.nextInt(2) : 0;
                effect = speedLevel;
                int amp = speedLevel - 1;
                wire.add(new Event(sent, order[0]++, amp < 0
                        ? () -> ctx.serverRemoveEntityEffect(sent, SELF, 1)
                        : () -> ctx.serverEntityEffect(sent, SELF, 1, amp)));
                // The server applies the potion modifier and its tracker sends the S20 the client moves with.
                long[] most = amp < 0 ? new long[0] : new long[]{0x91AEAA56376B4498L};
                long[] least = amp < 0 ? new long[0] : new long[]{0x935B2F7F68070635L};
                double[] amounts = amp < 0 ? new double[0] : new double[]{0.2D * (amp + 1)};
                int[] ops = amp < 0 ? new int[0] : new int[]{2};
                wire.add(new Event(sent, order[0]++, () -> ctx.serverMovementSpeed(sent, 0.10000000149011612D, most,
                        least, amounts, ops)));
            }
            double[] boom = null;
            if (explosions && ex.nextInt(40) == 0) {
                float bx = (float) (ex.nextGaussian() * 0.5D);
                float by = (float) (0.2D + ex.nextDouble() * 0.4D);
                float bz = (float) (ex.nextGaussian() * 0.5D);
                boom = new double[]{bx, by, bz};
                wire.add(new Event(sent, order[0]++, () -> ctx.serverExplosion(sent, bx, by, bz)));
            }
            booms.add(boom);
            downlink.add(new long[]{arrive, id});
            knockback.add(kb);
            speedAt.add(effect);
        }

        double x = 0;
        double y = GROUND;
        double z = 0;
        double mx = 0;
        double my = 0;
        double mz = 0;
        boolean onGround = true;
        double lastX = x;
        double lastY = y;
        double lastZ = z;
        int sinceSent = 0;
        float yaw = 0;
        int next = 0;
        int level = 0;
        boolean sprinting = false;
        // jumpMovementFactor is set after the move (EntityPlayer.onLivingUpdate): the air input lags a tick.
        boolean airSprint = false;
        boolean serverSprint = false;
        boolean fakeStart = false;
        boolean sneaking = false;
        int forward = 1;
        int strafe = 0;
        long lastUp = 0;
        for (long ct = 17 * MS; ct < end; ct += TICK) {
            List<Runnable> out = new ArrayList<>();
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                double[] kb = knockback.get(next);
                if (kb != null) {
                    mx = kb[0];
                    my = kb[1];
                    mz = kb[2];
                }
                double[] boom = booms.get(next);
                if (boom != null) {
                    // NetHandlerPlayClient.handleExplosion adds the S27's motion.
                    mx += boom[0];
                    my += boom[1];
                    mz += boom[2];
                }
                if (speedAt.get(next) >= 0) {
                    level = speedAt.get(next);
                }
                short id = (short) downlink.get(next++)[1];
                out.add(() -> ctx.clientTransaction(0, 0, id, true));
            }
            long arrive = Math.max(lastUp, ct + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastUp = arrive;

            yaw += (float) (rnd.nextGaussian() * 12);
            if (rnd.nextInt(10) == 0) {
                forward = rnd.nextInt(5) == 0 ? rnd.nextInt(3) - 1 : 1;
                strafe = rnd.nextInt(3) - 1;
            }
            if (rnd.nextInt(40) == 0) {
                sneaking = !sneaking;
                int action = sneaking ? PlayerContext.ACTION_START_SNEAKING : PlayerContext.ACTION_STOP_SNEAKING;
                out.add(() -> ctx.clientEntityAction(0, action));
            }
            // Minecraft.runTick handles the attack key before the player's tick: a sprinting hit slows the motion.
            if (rnd.nextInt(15) == 0) {
                out.add(() -> ctx.clientSwing(0));
                out.add(() -> ctx.clientAttack(0, TARGET));
                if (sprinting && client == Client.NOSTOP) {
                    // Reports a stop it does not make: the server's sprint flag resets, the motion does not.
                    out.add(() -> ctx.clientEntityAction(0, PlayerContext.ACTION_STOP_SPRINTING));
                    fakeStart = true;
                } else if (sprinting) {
                    mx *= 0.6D;
                    mz *= 0.6D;
                    sprinting = false;
                }
            }
            sprinting = forward == 1 && !sneaking;

            if (Math.abs(mx) < 0.005D) {
                mx = 0;
            }
            if (Math.abs(mz) < 0.005D) {
                mz = 0;
            }
            float yawRad = yaw * 0.017453292F;
            boolean jump = client == Client.BHOP || (client != Client.ONGROUND && rnd.nextInt(5) == 0);
            if (onGround && jump) {
                my = 0.42F;
                if (sprinting) {
                    mx -= (double) (sin(client, yawRad) * 0.2F);
                    mz += (double) (cos(client, yawRad) * 0.2F);
                }
            }
            float moveStrafe = strafe;
            float moveForward = forward;
            if (sneaking) {
                moveStrafe = (float) ((double) moveStrafe * 0.3D);
                moveForward = (float) ((double) moveForward * 0.3D);
            }
            moveStrafe *= 0.98F;
            moveForward *= 0.98F;
            double speedAttr = 0.10000000149011612D * (sprinting ? 1.0D + 0.30000001192092896D : 1.0D)
                    * (1.0D + 0.20000000298023224D * level);
            float f4 = onGround ? 0.6F * 0.91F : 0.91F;
            float groundAccel = (float) speedAttr * (0.16277136F / (f4 * f4 * f4));
            if (client == Client.SPEED) {
                groundAccel *= 1.3F;
            }
            float airAccel = airSprint ? (float) ((double) 0.02F + (double) 0.02F * 0.3D) : 0.02F;
            float accel = onGround ? groundAccel : airAccel;
            double ix = 0;
            double iz = 0;
            float len = moveStrafe * moveStrafe + moveForward * moveForward;
            if (len >= 1.0E-4F) {
                len = (float) Math.sqrt(len);
                if (len < 1.0F) {
                    len = 1.0F;
                }
                len = accel / len;
                float s = moveStrafe * len;
                float fw = moveForward * len;
                float sin = sin(client, yaw * (float) Math.PI / 180.0F);
                float cos = cos(client, yaw * (float) Math.PI / 180.0F);
                ix = (double) (s * cos - fw * sin);
                iz = (double) (fw * cos + s * sin);
            }
            mx += ix;
            mz += iz;
            if (client == Client.BHOP && onGround && (ix != 0 || iz != 0)) {
                double n = Math.sqrt(ix * ix + iz * iz);
                mx = ix / n * 0.55D;
                mz = iz / n * 0.55D;
            } else if (client == Client.STRAFE && !onGround && (ix != 0 || iz != 0)) {
                double n = Math.sqrt(ix * ix + iz * iz);
                double speed = Math.sqrt(mx * mx + mz * mz);
                mx = ix / n * speed;
                mz = iz / n * speed;
            } else if (client == Client.ONGROUND && onGround) {
                mx *= 1.1D;
                mz *= 1.1D;
            }
            double ddx = mx;
            double ddz = mz;
            if (roof && sneaking && onGround) {
                ddx = edgeClip(rnd, ddx);
                ddz = edgeClip(rnd, ddz);
            }
            x += ddx;
            z += ddz;
            y += my;
            if (roof && y >= ceiling && my > 0) {
                // Collided upwards: the motion stops, and onGround stays false (collided, but not downwards).
                y = ceiling;
                my = 0;
                onGround = false;
            } else if (y <= GROUND) {
                y = GROUND;
                my = 0;
                onGround = true;
            } else {
                onGround = false;
            }
            double friction = client == Client.BHOP && !onGround ? 0.98D : (double) f4;
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
            airSprint = sprinting;
            if (fakeStart) {
                // NoStop: the stop went out in this tick; the next tick's comparison sends the start again.
                fakeStart = false;
                serverSprint = false;
            } else if (sprinting != serverSprint) {
                serverSprint = sprinting;
                int action = sprinting ? PlayerContext.ACTION_START_SPRINTING : PlayerContext.ACTION_STOP_SPRINTING;
                out.add(() -> ctx.clientEntityAction(0, action));
            }
            boolean moved = (x - lastX) * (x - lastX) + (y - lastY) * (y - lastY) + (z - lastZ) * (z - lastZ) > 9.0E-4D
                    || ++sinceSent >= 20;
            if (moved) {
                lastX = x;
                lastY = y;
                lastZ = z;
                sinceSent = 0;
            }
            double fx = x;
            double fy = y;
            double fz = z;
            float fyaw = yaw;
            boolean g = onGround;
            out.add(() -> ctx.clientFlying(0, moved, fx, fy, fz, true, fyaw, 0, g));
            for (Runnable action : out) {
                wire.add(new Event(arrive, order[0]++, action));
            }
        }
        while (!wire.isEmpty()) {
            wire.poll().action.run();
        }
        checks.drain(view);
        r.judged = checks.judged();
        r.directed = checks.directed();
        r.confirmed[0] = checks.violations(CheckType.SPEED_A);
        r.confirmed[1] = checks.violations(CheckType.SPEED_B);
        r.confirmed[2] = checks.violations(CheckType.SPEED_C);
        return r;
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int[] n : networks) {
            for (long seed = 1; seed <= 20; seed++) {
                for (Client c : new Client[]{Client.VANILLA, Client.FAST_MATH}) {
                    Result r = simulate(seed, 60, c, n[0], n[1]);
                    assertTrue(r.judged > 500, "too few ticks judged: " + r.judged);
                    assertTrue(r.directed > 300, "too few directions judged: " + r.directed);
                    assertEquals(0, r.failed[0] + r.failed[1] + r.failed[2], c + " net " + n[0] + "+" + n[1] + " seed " + seed
                            + ": " + r.details);
                }
            }
        }
    }

    private static double edgeClip(Random rnd, double d) {
        int roll = rnd.nextInt(4);
        if (roll == 0) {
            return 0.0D;
        }
        for (int i = 1; i < roll && d != 0.0D; i++) {
            d = d < 0.05D && d >= -0.05D ? 0.0D : d - Math.signum(d) * 0.05D;
        }
        return d;
    }

    @Test
    void explosionsWithinOneRoundTripNeverFail() {
        for (long seed = 1; seed <= 12; seed++) {
            Result r = simulate(seed, 60, Client.VANILLA, 150, 40, false, true);
            assertEquals(0, r.failed[0] + r.failed[1] + r.failed[2], "seed " + seed + ": " + r.details);
            assertTrue(r.judged > 0);
        }
    }

    @Test
    void legitimateClientsUnderARoofAndAtEdgesNeverFail() {
        for (int[] n : new int[][]{{10, 0}, {100, 120}}) {
            for (long seed = 1; seed <= 20; seed++) {
                Result r = simulate(seed, 60, Client.VANILLA, n[0], n[1], true);
                assertTrue(r.judged > 500, "too few ticks judged: " + r.judged);
                assertEquals(0, r.failed[0] + r.failed[1] + r.failed[2], "net " + n[0] + "+" + n[1] + " seed " + seed
                        + ": " + r.details);
            }
        }
    }

    @Test
    void speedUnderARoofIsConfirmed() {
        for (long seed = 1; seed <= 2; seed++) {
            Result r = simulate(seed, 30, Client.SPEED, 10, 0, true);
            assertTrue(r.confirmed[0] > 0, "seed " + seed + " not confirmed by SpeedA");
        }
    }

    @Test
    void speedCheatsAreConfirmed() {
        for (Client c : new Client[]{Client.SPEED, Client.BHOP, Client.ONGROUND}) {
            for (int[] n : new int[][]{{10, 0}, {100, 120}}) {
                Result r = simulate(3, 30, c, n[0], n[1]);
                System.out.printf("%s net %d+%d: %d judged, A %d/%d, B %d/%d%n", c, n[0], n[1], r.judged,
                        r.failed[0], r.confirmed[0], r.failed[1], r.confirmed[1]);
                assertTrue(r.confirmed[0] > 0, c + " not confirmed by SpeedA");
            }
        }
    }

    @Test
    void strafeIsConfirmedBySpeedB() {
        for (int[] n : new int[][]{{10, 0}, {100, 120}}) {
            Result r = simulate(5, 30, Client.STRAFE, n[0], n[1]);
            System.out.printf("STRAFE net %d+%d: %d directed, A %d/%d, B %d/%d%n", n[0], n[1], r.directed,
                    r.failed[0], r.confirmed[0], r.failed[1], r.confirmed[1]);
            assertTrue(r.confirmed[1] > 0, "Strafe not confirmed by SpeedB");
        }
    }

    @Test
    void offDirectionIsZeroAlongEveryKeyDirection() {
        for (float yaw = -720.0F; yaw < 720.0F; yaw += 7.3F) {
            float rad = yaw * 0.017453292F;
            float sin = VanillaMath.sin(rad);
            float cos = VanillaMath.cos(rad);
            for (int strafe = -1; strafe <= 1; strafe++) {
                for (int forward = -1; forward <= 1; forward++) {
                    if (strafe == 0 && forward == 0) {
                        continue;
                    }
                    float s = strafe * 0.13F;
                    float f = forward * 0.13F;
                    double rx = (double) (s * cos - f * sin);
                    double rz = (double) (f * cos + s * sin);
                    double len = Math.sqrt(rx * rx + rz * rz);
                    assertTrue(SpeedChecks.offDirection(rx, rz, len, rad) < 1.0E-7D, "yaw " + yaw);
                }
            }
            // Half way between two key directions: 22.5 degrees off.
            double half = Math.toRadians(yaw + 22.5D);
            double off = SpeedChecks.offDirection(-Math.sin(half) * 0.1D, Math.cos(half) * 0.1D, 0.1D, rad);
            assertTrue(Math.abs(off - 0.1D * Math.sin(Math.toRadians(22.5D))) < 1.0E-3D, "yaw " + yaw + ": " + off);
        }
    }

    @Test
    void noStopIsConfirmedBySpeedC() {
        for (int[] n : new int[][]{{10, 0}, {100, 120}}) {
            Result r = simulate(7, 60, Client.NOSTOP, n[0], n[1]);
            System.out.printf("NOSTOP net %d+%d: A %d/%d, B %d/%d, C %d/%d%n", n[0], n[1], r.failed[0], r.confirmed[0],
                    r.failed[1], r.confirmed[1], r.failed[2], r.confirmed[2]);
            assertEquals(0, r.failed[0] + r.failed[1], r.details.toString());
            assertTrue(r.confirmed[2] > 0, "NoStop not confirmed by SpeedC: " + r.details);
        }
    }

    /** Flat open ground that counts the entity scans; {@code boat}: always one near. */
    private static final class Scans implements MotionView {
        final boolean boat;
        long count;

        Scans(boolean boat) {
            this.boat = boat;
        }

        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }

        @Override
        public boolean alone(double a, double b, double c, double d, double e, double f) {
            count++;
            return !boat;
        }
    }

    /** The entity scan is made only for a tick that fails or takes from a buffer, and a boat still excuses a failure. */
    @Test
    void entitiesAreScannedOnlyWhenItMatters() {
        Scans legit = new Scans(false);
        Result r = simulate(3, 60, Client.VANILLA, 40, 10, false, false, legit);
        assertTrue(r.judged > 500, "judged " + r.judged);
        assertEquals(0, legit.count);
        Scans open = new Scans(false);
        assertTrue(simulate(3, 60, Client.SPEED, 40, 10, false, false, open).confirmed[0] > 0);
        assertTrue(open.count > 0);
        Scans boat = new Scans(true);
        Result beside = simulate(3, 60, Client.SPEED, 40, 10, false, false, boat);
        assertEquals(0, beside.failed[0] + beside.failed[1] + beside.failed[2], beside.details.toString());
        assertTrue(boat.count > 0);
    }
}
