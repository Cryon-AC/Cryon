package com.rajozost.anticheat.core.check.keepsprint;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.geometry.VanillaMath;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * KeepSprintA against a small simulated 1.8.9 client on flat open ground that chases and hits a player while
 * sprinting: random keys and turns, sprint jumps, a sprint key held (sprint comes back in the hit tick) or W taps
 * (sprint stops at the hit), through a jittery network. Legitimate clients must never fail; clients that keep their
 * speed after hits must be confirmed.
 */
class KeepSprintChecksTest {

    private static final long MS = 1_000_000L;
    private static final double GROUND = 64.0D;
    private static final int TARGET = 42;
    private static final MotionView PLAIN = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    static final class Result {
        int hits;
        long judged;
        long failed;
        int confirmed;
        long lowJudged;
        long lowFailed;
        int lowConfirmed;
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

    /**
     * @param chance share of sprint hits on which the client keeps its motion (0 = vanilla)
     * @param kept   factor the client keeps on such a hit (vanilla 0.6)
     */
    static Result simulate(long seed, int seconds, double chance, double kept, boolean holdsSprintKey, int downMs,
                           int jitterMs) {
        return simulate(seed, seconds, chance, kept, holdsSprintKey, downMs, jitterMs, true, 1, 0, 0);
    }

    /**
     * The server stops the sprint on a damaging sprint hit and echoes its flag byte whenever the sprint bit changed;
     * the client takes the echo over.
     *
     * @param reports the stream carries the echoes (live and new traces); false as in traces before 2026-12-19
     * @param targets players hit in turn
     * @param ground  1: never jumps; 2: nor does it, and every 40 s it makes one tick at the speed of Speed IV
     * @param every   a hit every so many ticks, or 0 for one in three at random
     */
    static Result simulate(long seed, int seconds, double chance, double kept, boolean holdsSprintKey, int downMs,
                           int jitterMs, boolean reports, int targets, int every, int ground) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Result r = new Result();
        KeepSprintChecks checks = new KeepSprintChecks(CheckConfig::defaults, v -> {
            r.failed++;
            if (r.details.size() < 5) {
                r.details.add(v.toString());
            }
        });
        ctx.addTickListener(checks);
        ctx.addAttackListener(checks);
        ctx.addMotionListener(checks);
        ctx.addFlagListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(PLAIN));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        // {arrival, transaction id} or {arrival, 0, flag byte}.
        List<long[]> downlink = new ArrayList<>();
        // {arrival, kind, target}: 0 start, 1 stop, 2 attack.
        ArrayDeque<long[]> uplink = new ArrayDeque<>();
        long[] hurtUntil = new long[targets];
        boolean serverSprints = false;
        boolean echoed = false;
        long lastDown = 0;
        long lastUp = 0;
        short txId = -1;

        wire.add(new Event(0, order[0]++, () -> ctx.serverJoinGame(0, 7)));
        // The target stands far away: the hits' reach does not matter here, and nobody pushes anybody.
        for (int i = 0; i < targets; i++) {
            int id = TARGET + i;
            wire.add(new Event(0, order[0]++, () -> ctx.serverSpawnPlayer(0, id, 3200, (int) (GROUND * 32), 3200)));
        }
        if (reports) {
            wire.add(new Event(0, order[0]++, () -> ctx.serverSelfFlags(0, -1)));
            wire.add(new Event(0, order[0]++, () -> ctx.serverMovementSpeed(0, 0.10000000149011612D, new long[0],
                    new long[0], new double[0], new int[0])));
        }
        long end = seconds * 1000L * MS;
        long serverTick = MS;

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
        boolean serverSprint = false;
        int tapCooldown = 0;
        int sinceHit = 0;
        int sinceDash = 700;
        for (long ct = 17 * MS; ct < end; ct += 50 * MS) {
            for (; serverTick < ct; serverTick += 50 * MS) {
                // The tick's transaction, the packets that arrived, then the tracker's echo of a changed sprint.
                long sent = serverTick;
                long arrive = Math.max(lastDown, sent + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
                lastDown = arrive;
                short id = txId--;
                wire.add(new Event(sent, order[0]++, () -> ctx.serverTransaction(sent, 0, id, false)));
                downlink.add(new long[]{arrive, id});
                while (!uplink.isEmpty() && uplink.peek()[0] <= sent) {
                    long[] packet = uplink.poll();
                    if (packet[1] < 2) {
                        serverSprints = packet[1] == 0;
                    } else if (sent >= hurtUntil[(int) packet[2]]) {
                        hurtUntil[(int) packet[2]] = sent + 500 * MS;
                        serverSprints = false;
                    }
                }
                if (serverSprints != echoed) {
                    echoed = serverSprints;
                    int flags = serverSprints ? 8 : 0;
                    if (reports) {
                        wire.add(new Event(sent, order[0]++, () -> ctx.serverSelfFlags(sent, flags)));
                    }
                    downlink.add(new long[]{arrive, 0, flags});
                }
            }
            List<Runnable> out = new ArrayList<>();
            List<long[]> sentUp = new ArrayList<>();
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                long[] packet = downlink.get(next++);
                if (packet[1] == 0) {
                    sprinting = packet[2] != 0;
                    continue;
                }
                short id = (short) packet[1];
                out.add(() -> ctx.clientTransaction(0, 0, id, true));
            }
            yaw += (float) (rnd.nextGaussian() * 15);
            int forward = rnd.nextInt(10) == 0 ? 0 : 1;
            int strafe = rnd.nextInt(3) - 1;
            // Attacks (clickMouse) run before the player's update.
            sinceHit++;
            if (every > 0 ? sinceHit >= every : rnd.nextInt(3) == 0) {
                sinceHit = 0;
                int target = r.hits % targets;
                out.add(() -> ctx.clientSwing(0));
                out.add(() -> ctx.clientAttack(0, TARGET + target));
                sentUp.add(new long[]{0, 2, target});
                r.hits++;
                if (sprinting) {
                    double factor = rnd.nextDouble() < chance ? kept : 0.6D;
                    mx *= factor;
                    mz *= factor;
                    if (factor <= 0.6D) {
                        sprinting = false;
                        tapCooldown = holdsSprintKey ? 0 : 2 + rnd.nextInt(3);
                    }
                }
            }
            // onLivingUpdate: the sprint key brings sprint back at once; tapping W takes a few ticks.
            if (tapCooldown > 0) {
                tapCooldown--;
            }
            if (forward == 1 && !sprinting && tapCooldown == 0) {
                sprinting = true;
            } else if (forward != 1) {
                sprinting = false;
            }
            if (Math.abs(mx) < 0.005D) {
                mx = 0;
            }
            if (Math.abs(mz) < 0.005D) {
                mz = 0;
            }
            float f = yaw * (float) Math.PI / 180.0F;
            double sin = VanillaMath.sin(f);
            double cos = VanillaMath.cos(f);
            if (onGround && rnd.nextInt(6) == 0 && ground == 0) {
                my = 0.42F;
                if (sprinting) {
                    mx -= sin * 0.2F;
                    mz += cos * 0.2F;
                }
            }
            double accel = onGround ? (sprinting ? 0.13D : 0.1D) : (sprinting ? 0.026D : 0.02D);
            sinceDash++;
            if (ground == 2 && sinceDash >= 800 && onGround && my <= 0.0D && forward == 1 && sinceHit == 1) {
                sinceDash = 0;
                accel = 0.13D * 1.8D;
            }
            double s = strafe * 0.98D;
            double fw = forward * 0.98D;
            double len = Math.sqrt(s * s + fw * fw);
            if (len >= 1.0E-4D) {
                len = Math.max(1.0D, len);
                s *= accel / len;
                fw *= accel / len;
                mx += s * cos - fw * sin;
                mz += fw * cos + s * sin;
            }
            double friction = onGround ? 0.6D * 0.91D : 0.91D;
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
            mx *= friction;
            mz *= friction;
            my = (my - 0.08D) * 0.98D;
            // onUpdateWalkingPlayer: sprint changes, then the flying packet.
            if (sprinting != serverSprint) {
                serverSprint = sprinting;
                int action = sprinting ? PlayerContext.ACTION_START_SPRINTING : PlayerContext.ACTION_STOP_SPRINTING;
                out.add(() -> ctx.clientEntityAction(0, action));
                sentUp.add(new long[]{0, sprinting ? 0 : 1, 0});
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
            long arrive = Math.max(lastUp, ct + (downMs + rnd.nextInt(jitterMs + 1)) * MS);
            lastUp = arrive;
            for (long[] packet : sentUp) {
                packet[0] = arrive;
                uplink.add(packet);
            }
            for (Runnable action : out) {
                wire.add(new Event(arrive, order[0]++, action));
            }
        }
        while (!wire.isEmpty()) {
            wire.poll().action.run();
        }
        checks.drain(PLAIN);
        r.judged = checks.judged();
        r.confirmed = checks.violations();
        r.lowJudged = checks.judged(CheckType.KEEPSPRINT_B);
        r.lowFailed = checks.failures(CheckType.KEEPSPRINT_B);
        r.lowConfirmed = checks.violations(CheckType.KEEPSPRINT_B);
        return r;
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int[] n : networks) {
            long judged = 0;
            for (long seed = 1; seed <= 20; seed++) {
                for (boolean key : new boolean[]{true, false}) {
                    for (int targets = 1; targets <= 2; targets++) {
                        Result r = simulate(seed, 60, 0.0D, 0.6D, key, n[0], n[1], seed % 2 == 0, targets,
                                seed % 3 == 0 ? 2 : 0, 0);
                        judged += r.judged;
                        assertEquals(0, r.failed, "net " + n[0] + "+" + n[1] + " seed " + seed + " key " + key
                                + " targets " + targets + ": " + r.details);
                    }
                }
            }
            assertTrue(judged > 1500, "too few hits judged on net " + n[0] + "+" + n[1] + ": " + judged);
        }
    }

    @Test
    void keepSprintIsConfirmed() {
        double[][] cheats = {{1.0D, 1.0D}, {1.0D, 0.8D}, {0.5D, 1.0D}, {0.3D, 1.0D}, {1.0D, 0.7D}};
        for (double[] c : cheats) {
            for (boolean key : new boolean[]{true, false}) {
                Result r = simulate(3, 60, c[0], c[1], key, 40, 30);
                System.out.printf("chance %.0f%% kept x%.2f key %s: %d hits, %d judged, %d failed, %d confirmed%n",
                        c[0] * 100, c[1], key, r.hits, r.judged, r.failed, r.confirmed);
                if (c[1] >= 0.8D && c[0] >= 0.3D) {
                    assertTrue(r.confirmed > 0, "chance " + c[0] + " kept " + c[1] + " not confirmed");
                }
            }
        }
    }

    @Test
    void hitsOnTwoTargetsInTurnAreJudgedByTheReportedEcho() {
        for (int seed = 1; seed <= 5; seed++) {
            Result one = simulate(seed, 60, 1.0D, 1.0D, true, 40, 30, true, 1, 2, 0);
            Result two = simulate(seed, 60, 1.0D, 1.0D, true, 40, 30, true, 2, 2, 0);
            Result guessed = simulate(seed, 60, 1.0D, 1.0D, true, 40, 30, false, 2, 2, 0);
            System.out.printf("one %d/%d, two %d/%d, two without reports %d/%d judged of hits%n", one.judged, one.hits,
                    two.judged, two.hits, guessed.judged, guessed.hits);
            assertTrue(two.confirmed > 20, "confirmed " + two.confirmed + " of " + two.hits);
        }
    }

    @Test
    void aFastTickDoesNotHideKeptSpeedAsAnUnseenSpeedEffect() {
        int plain = 0;
        int dashing = 0;
        for (int seed = 1; seed <= 10; seed++) {
            plain += simulate(seed, 120, 1.0D, 0.8D, true, 40, 30, true, 1, 2, 1).failed;
            dashing += simulate(seed, 120, 1.0D, 0.8D, true, 40, 30, true, 1, 2, 2).failed;
        }
        System.out.printf("failed %d, with a fast tick every 40 s %d%n", plain, dashing);
        assertTrue(dashing > plain * 0.9D, dashing + " of " + plain);
    }

    @Test
    void strongerSlowdownIsConfirmed() {
        double[][] cheats = {{1.0D, 0.0D}, {1.0D, 0.2D}, {1.0D, 0.4D}, {0.5D, 0.0D}};
        for (double[] c : cheats) {
            for (boolean key : new boolean[]{true, false}) {
                Result r = simulate(3, 60, c[0], c[1], key, 40, 30);
                System.out.printf("chance %.0f%% kept x%.2f key %s: %d hits, B %d judged, %d failed, %d confirmed%n",
                        c[0] * 100, c[1], key, r.hits, r.lowJudged, r.lowFailed, r.lowConfirmed);
                assertEquals(0, r.confirmed, "KeepSprintA confirmed a stronger slowdown: " + r.details);
                if (c[1] <= 0.2D) {
                    assertTrue(r.lowConfirmed > 0, "chance " + c[0] + " kept " + c[1] + " not confirmed");
                }
            }
        }
    }
}
