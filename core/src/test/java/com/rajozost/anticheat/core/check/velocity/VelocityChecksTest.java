package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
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
 * VelocityA/B against a small simulated 1.8.9 client on flat open ground: knockback through a jittery network, frames
 * that batch packets, random keys, sprint jumps, sneaking and hits back in the knockback tick. Legitimate clients must
 * never fail; clients that take only part of the knockback must be confirmed.
 */
class VelocityChecksTest {

    private static final long MS = 1_000_000L;
    private static final double GROUND = 64.0D;
    private static final MotionView OPEN_AIR = (a, b, c, d, e, f, acked) -> true;

    static final class Result {
        long judged;
        long failedA;
        long failedB;
        int confirmedA;
        int confirmedB;
        int hits;
        final List<String> details = new ArrayList<>();
    }

    /** One wire event, applied to the context at its time on the server. */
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

    /**
     * @param horizontal share of the horizontal knockback the client keeps (1 = vanilla)
     * @param vertical   share of the vertical knockback the client keeps
     */
    static Result simulate(long seed, int seconds, double horizontal, double vertical, int downMs, int jitterMs) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.VELOCITY_A) {
                r.failedA++;
            } else {
                r.failedB++;
            }
            if (r.details.size() < 5) {
                r.details.add(v.toString());
            }
        });
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(OPEN_AIR));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        // Packets to the client, in TCP order: {arrival at the client, kind, payload...}.
        List<double[]> downlink = new ArrayList<>();
        long lastDown = 0;
        long lastUp = 0;
        short[] txId = {-1};

        wire.add(new Event(0, order[0]++, () -> ctx.serverJoinGame(0, 7)));
        // Server: a tick every 50 ms with a tick-start transaction; knockback now and then, then a transaction.
        long end = seconds * 1000L * MS;
        for (long t = MS; t < end; t += 50 * MS) {
            List<double[]> packets = new ArrayList<>();
            packets.add(new double[]{0, txId[0]--});
            if (rnd.nextInt(12) == 0) {
                double yaw = rnd.nextDouble() * Math.PI * 2;
                double strength = 0.4D + (rnd.nextBoolean() ? 0.5D : 0.0D);
                int vx = (int) (-StrictMath.sin(yaw) * strength * 8000);
                int vz = (int) (StrictMath.cos(yaw) * strength * 8000);
                // 0.435 is above the jump motion: a jump in the knockback tick replaces it with 0.42.
                double[] ups = {0.36D, 0.4D, 0.435D};
                int vy = (int) (ups[rnd.nextInt(ups.length)] * 8000);
                packets.add(new double[]{1, vx, vy, vz});
                packets.add(new double[]{0, txId[0]--});
            }
            for (double[] p : packets) {
                long sent = t;
                if (p[0] == 0) {
                    short id = (short) p[1];
                    wire.add(new Event(sent, order[0]++, () -> ctx.serverTransaction(sent, 0, id, false)));
                } else {
                    wire.add(new Event(sent, order[0]++,
                            () -> ctx.serverEntityVelocity(sent, 7, (int) p[1], (int) p[2], (int) p[3])));
                }
                long arrive = Math.max(lastDown, sent + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
                lastDown = arrive;
                double[] withTime = new double[p.length + 1];
                withTime[0] = arrive;
                System.arraycopy(p, 0, withTime, 1, p.length);
                downlink.add(withTime);
            }
        }

        // Client: one frame per tick (phase offset), packets processed at the frame start (client reference P1).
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
        boolean sprinting = false;
        boolean sneaking = false;
        for (long ct = 17 * MS; ct < end; ct += 50 * MS) {
            List<Runnable> out = new ArrayList<>();
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                double[] p = downlink.get(next++);
                if (p[1] == 0) {
                    short id = (short) p[2];
                    out.add(() -> ctx.clientTransaction(0, 0, id, true));
                } else {
                    // handleEntityVelocity, then whatever the cheat keeps.
                    r.hits++;
                    mx = p[2] / 8000.0D * horizontal;
                    my = p[3] / 8000.0D * vertical;
                    mz = p[4] / 8000.0D * horizontal;
                }
            }
            // ---- one tick (EntityLivingBase.onLivingUpdate, simplified to flat open ground) ----
            yaw += (float) (rnd.nextGaussian() * 20);
            if (rnd.nextInt(20) == 0) {
                sneaking = !sneaking;
                int action = sneaking ? PlayerContext.ACTION_START_SNEAKING : PlayerContext.ACTION_STOP_SNEAKING;
                out.add(() -> ctx.clientEntityAction(0, action));
            }
            int forward = rnd.nextInt(3) - 1;
            int strafe = rnd.nextInt(3) - 1;
            sprinting = forward == 1 && !sneaking && rnd.nextInt(4) != 0;
            int attacks = rnd.nextInt(6) == 0 ? 1 + rnd.nextInt(2) : 0;
            for (int a = 0; a < attacks; a++) {
                out.add(() -> ctx.clientSwing(0));
                out.add(() -> ctx.clientAttack(0, 99));
                if (sprinting) {
                    mx *= 0.6D;
                    mz *= 0.6D;
                    sprinting = false;
                }
            }
            if (Math.abs(mx) < 0.005D) {
                mx = 0;
            }
            if (Math.abs(my) < 0.005D) {
                my = 0;
            }
            if (Math.abs(mz) < 0.005D) {
                mz = 0;
            }
            float f = yaw * (float) Math.PI / 180.0F;
            double sin = VanillaMath.sin(f);
            double cos = VanillaMath.cos(f);
            if (onGround && rnd.nextInt(8) == 0) {
                my = 0.42F;
                if (sprinting) {
                    mx -= sin * 0.2F;
                    mz += cos * 0.2F;
                }
            }
            double accel = onGround ? (sprinting ? 0.13D : 0.1D) : (sprinting ? 0.026D : 0.02D);
            double s = strafe * 0.98D * (sneaking ? 0.3D : 1.0D);
            double fw = forward * 0.98D * (sneaking ? 0.3D : 1.0D);
            double len = Math.sqrt(s * s + fw * fw);
            if (len >= 1.0E-4D) {
                len = Math.max(1.0D, len);
                s *= accel / len;
                fw *= accel / len;
                mx += s * cos - fw * sin;
                mz += fw * cos + s * sin;
            }
            x += mx;
            z += mz;
            y += my;
            if (y <= GROUND) {
                y = GROUND;
                my = 0;
                onGround = true;
            } else {
                onGround = false;
            }
            double friction = onGround ? 0.6D * 0.91D : 0.91D;
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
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
            // Uplink: one jittery delay for the whole frame, never overtaking earlier packets.
            long arrive = Math.max(lastUp, ct + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastUp = arrive;
            for (Runnable action : out) {
                wire.add(new Event(arrive, order[0]++, action));
            }
        }
        while (!wire.isEmpty()) {
            wire.poll().action.run();
        }
        checks.drain(OPEN_AIR);
        r.judged = checks.judged();
        r.confirmedA = checks.violations(CheckType.VELOCITY_A);
        r.confirmedB = checks.violations(CheckType.VELOCITY_B);
        return r;
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int[] n : networks) {
            for (long seed = 1; seed <= 30; seed++) {
                Result r = simulate(seed, 120, 1.0D, 1.0D, n[0], n[1]);
                assertTrue(r.judged > 100, "too few velocities judged: " + r.judged);
                assertEquals(0, r.failedA + r.failedB, "net " + n[0] + "+" + n[1] + " seed " + seed + ": "
                        + r.details);
            }
        }
    }

    @Test
    void reducedKnockbackIsConfirmed() {
        double[][] cheats = {{0.0D, 0.0D}, {0.5D, 1.0D}, {0.8D, 1.0D}, {1.0D, 0.5D}, {0.9D, 0.9D}};
        for (double[] c : cheats) {
            Result r = simulate(3, 60, c[0], c[1], 40, 30);
            double hitsA = r.hits;
            System.out.printf("horizontal %.0f%% vertical %.0f%%: %d hits, VelocityA %d failed / %d confirmed, "
                            + "VelocityB %d failed / %d confirmed%n", c[0] * 100, c[1] * 100, (int) hitsA,
                    r.failedA, r.confirmedA, r.failedB, r.confirmedB);
            if (c[0] <= 0.8D) {
                assertTrue(r.confirmedB > 0, "horizontal " + c[0] + " not confirmed");
            }
            if (c[1] <= 0.5D) {
                assertTrue(r.confirmedA > 0, "vertical " + c[1] + " not confirmed");
            }
        }
    }
}
