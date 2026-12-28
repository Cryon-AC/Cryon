package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.velocity.JumpResetChecks;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * PredictionA with two or more velocities pending at once (#86, #88): knockbacks written within one round trip (two
 * hits in quick succession, a plugin knockback plus a hit), in the same server tick or a few apart, an explosion's
 * push among them. A 1.8.9 client processes the packets {@code delay} ticks after they were written, in order, with
 * jitter, and every packet that arrived before its tick is handled before the move. Setbacks are off.
 *
 * <p>The client takes any prefix of the pending velocities in a tick: an {@code S12} sets the motion (the ones before
 * it are overwritten), an {@code S27} adds to it. A legit client must never fail; a client that ignores every
 * {@code S12} must fail in the window at every delay.
 */
class VelocityWindowTest {

    interface Packet {
        void apply(PlayerPhysics c);
    }

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(this.tick + ": " + v.detail);
        }
    });
    /** The Velocity family on the same client (open flat ground, as {@link #world}). */
    final List<String> velocityFailures = new ArrayList<>();
    private final JumpResetChecks velocityChecks = new JumpResetChecks(CheckConfig::defaults, v -> {
        if (v.check.family().equals("Velocity")) {
            velocityFailures.add(this.tick + ": " + v.check + " " + v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics client = new PlayerPhysics();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private long nanos = 1_000_000_000L;
    private int tick;
    private short id = -1;
    private boolean sprintSent;
    private Random jitterRandom = new Random(7L);
    private int lastArrival;
    int delay;
    /** Extra delay of up to this many ticks per packet (in order: never before the one written earlier). */
    int jitter;
    boolean antiKb;
    /** Ticks in which the client failed and a knockback was pending on the server's side (the window). */
    int windowFailures;
    private int windowEnd = -1;

    VelocityWindowTest() {
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.addListeners(velocityChecks);
        ctx.serverJoinGame(0L, 1);
        client.x = 0.5;
        client.y = 0.0;
        client.z = 0.5;
        client.onGround = true;
    }

    private void send(Packet p) {
        int arrival = tick + delay + (jitter > 0 ? jitterRandom.nextInt(jitter + 1) : 0);
        arrival = Math.max(arrival, lastArrival);
        lastArrival = arrival;
        inFlight.addLast(new Object[]{arrival, p});
    }

    /** S12 as {@code EntityTrackerEntry} sends it. */
    void velocity(double x, double y, double z) {
        int ix = (int) (x * 8000.0D);
        int iy = (int) (y * 8000.0D);
        int iz = (int) (z * 8000.0D);
        ctx.serverEntityVelocity(nanos, 1, ix, iy, iz);
        windowEnd = tick + delay + jitter + 12;
        send(c -> {
            if (antiKb) {
                return;
            }
            c.motionX = ix / 8000.0D;
            c.motionY = iy / 8000.0D;
            c.motionZ = iz / 8000.0D;
        });
    }

    /** S27: {@code NetHandlerPlayClient.handleExplosion} adds the push to the motion (blocks: none here). */
    void explosion(float x, float y, float z) {
        ctx.serverExplosion(nanos, x, y, z);
        windowEnd = tick + delay + jitter + 12;
        send(c -> {
            c.motionX += x;
            c.motionY += y;
            c.motionZ += z;
        });
    }

    interface Script {
        void serverTick(VelocityWindowTest t, int i);
    }

    /** The client holds forward with sprint, jumps now and then, turns a little. */
    void run(int ticks, long seed, Script script) {
        Random r = new Random(seed);
        boolean jump = false;
        for (int i = 0; i < ticks; i++) {
            script.serverTick(this, i);
            ctx.serverTransaction(nanos, 0, id, false);
            short sent = id--;
            send(c -> ctx.clientTransaction(nanos, 0, sent, true));
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Packet) inFlight.removeFirst()[1]).apply(client);
            }
            if (r.nextInt(12) == 0) {
                jump = !jump;
            }
            client.yaw += (float) (r.nextGaussian() * 4.0);
            client.airSprinting = client.sprinting;
            client.sprinting = true;
            client.sneaking = false;
            client.moveSpeed = (float) (0.1D * 1.3D);
            client.jumpBoost = 0;
            client.jumpTicks = 0;
            if (!sprintSent) {
                sprintSent = true;
                ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
            }
            client.tick(world, 1, 0, jump, false);
            int before = failures.size();
            ctx.clientFlying(nanos, true, client.x, client.y, client.z, true, client.yaw, 0.0F, client.onGround);
            if (failures.size() > before && tick <= windowEnd) {
                windowFailures += failures.size() - before;
            }
            nanos += 50_000_000L;
            tick++;
        }
    }

    /** Two knockbacks {@code gap} server ticks apart every 60 ticks (0: in the same server tick). */
    static Script pairs(int gap, boolean same) {
        return (t, i) -> {
            int phase = i % 60;
            if (phase == 30) {
                t.velocity(0.4D, 0.36D, 0.1D);
            }
            if (phase == 30 + gap) {
                if (same) {
                    t.velocity(0.4D, 0.36D, 0.1D);
                } else {
                    t.velocity(-0.25D, 0.4D, 0.3D);
                }
            }
        };
    }

    /** Three knockbacks and an explosion's push within two server ticks. */
    static final Script BURST = (t, i) -> {
        int phase = i % 80;
        if (phase == 40) {
            t.velocity(0.3D, 0.36D, -0.2D);
            t.explosion(0.1F, 0.05F, 0.1F);
        } else if (phase == 41) {
            t.velocity(-0.35D, 0.36D, 0.05D);
            t.velocity(0.05D, 0.42D, 0.35D);
        }
    };

    /**
     * A knockback, then two explosions' pushes in consecutive server ticks while the client still flies from it (TNT
     * going off around a fighter): jitter can hand the client the first push a tick before the transaction written
     * after it, when the second one is already written.
     */
    static final Script TNT = (t, i) -> {
        int phase = i % 60;
        if (phase == 30) {
            t.velocity(0.4D, 0.36D, 0.1D);
        } else if (phase == 33) {
            t.explosion(0.3F, 0.5F, 0.2F);
        } else if (phase == 34) {
            t.explosion(-0.2F, 0.35F, 0.25F);
        }
    };

    /** {@code n} knockbacks and pushes in one server tick, all different (a fight in a crowd, TNT going off). */
    static Script crowd(int n) {
        return (t, i) -> {
            if (i % 80 != 40) {
                return;
            }
            Random r = new Random(i * 31L + n);
            for (int k = 0; k < n; k++) {
                double x = 0.8D * r.nextDouble() - 0.4D;
                double z = 0.8D * r.nextDouble() - 0.4D;
                if (k % 5 == 1 || k % 5 == 4) {
                    t.explosion((float) x, 0.2F + 0.4F * r.nextFloat(), (float) z);
                } else {
                    t.velocity(x, 0.3D + 0.1D * r.nextDouble(), z);
                }
            }
        };
    }

    /**
     * {@code n} explosions in each of {@code ticks} server ticks after a knockback in the first (a cannon's salvo, a
     * chain of TNT). A blast that is {@code far} pushes nothing: the server writes those to everyone within 64 blocks.
     */
    static Script salvo(int n, int ticks, boolean far) {
        return (t, i) -> {
            int phase = i % 80 - 40;
            if (phase < 0 || phase >= ticks) {
                return;
            }
            Random r = new Random(i * 31L + n);
            if (phase == 0) {
                t.velocity(0.4D, 0.36D, 0.1D);
            }
            float s = far ? 0.0F : 0.1F;
            for (int k = 0; k < n; k++) {
                t.explosion(s * (r.nextFloat() - 0.5F), s * r.nextFloat(), s * (r.nextFloat() - 0.5F));
            }
        };
    }

    static VelocityWindowTest play(int delay, int jitter, boolean antiKb, long seed, Script script) {
        VelocityWindowTest t = new VelocityWindowTest();
        t.jitterRandom = new Random(seed * 31L + 7L);
        t.delay = delay;
        t.jitter = jitter;
        t.antiKb = antiKb;
        t.run(1200, seed, script);
        return t;
    }

    @Test
    void legitPassesEveryPair() {
        for (int gap = 0; gap <= 3; gap++) {
            for (int same = 0; same <= 1; same++) {
                for (int d = 0; d <= 6; d++) {
                    for (int j = 0; j <= 2; j += 2) {
                        VelocityWindowTest t = play(d, j, false, 1000 + gap * 100 + same * 50 + d * 7 + j, pairs(gap,
                                same == 1));
                        String what = "gap " + gap + (same == 1 ? " same" : "") + " delay " + d + " jitter " + j;
                        assertEquals(0, t.failures.size(), what + ": " + t.failures);
                        assertTrue(t.checks.judged() > 900, what + " judged " + t.checks.judged());
                    }
                }
            }
        }
    }

    @Test
    void legitPassesABurst() {
        for (int d = 0; d <= 6; d++) {
            for (int j = 0; j <= 2; j += 2) {
                VelocityWindowTest t = play(d, j, false, 2000 + d * 7 + j, BURST);
                assertEquals(0, t.failures.size(), "delay " + d + " jitter " + j + ": " + t.failures);
            }
        }
    }

    /** Before 2026-12-22 the second explosion's transaction replaced the first's: VelocityC/J followed the first push. */
    @Test
    void legitPassesTntAfterAKnockback() {
        for (int d = 0; d <= 6; d++) {
            for (int j = 0; j <= 2; j++) {
                VelocityWindowTest t = play(d, j, false, 6000 + d * 7 + j, TNT);
                String what = "delay " + d + " jitter " + j;
                assertEquals(0, t.failures.size(), what + ": " + t.failures);
                assertEquals(0, t.velocityFailures.size(), what + ": " + t.velocityFailures);
            }
        }
    }

    /**
     * More knockbacks at once than one tick tries results for: until 2026-12-23 the closest wrong one counted as taken,
     * and the one the client took a tick later failed.
     */
    @Test
    void legitPassesACrowd() {
        for (int n = 4; n <= 12; n += 2) {
            for (int d = 0; d <= 6; d++) {
                for (int j = 0; j <= 2; j++) {
                    VelocityWindowTest t = play(d, j, false, 7000 + n * 100 + d * 7 + j, crowd(n));
                    assertEquals(0, t.failures.size(), n + " at once, delay " + d + " jitter " + j + ": " + t.failures);
                }
            }
        }
    }

    /**
     * Until 2026-12-28 the queue held 16 and forgot the oldest: a player hit while a cannon fired somewhere near failed,
     * and so did one pushed by more than 16 blasts at once.
     */
    @Test
    void legitPassesASalvo() {
        for (int n : new int[]{8, 17, 40}) {
            for (int ticks = 1; ticks <= 4; ticks += 3) {
                for (int d = 0; d <= 6; d += 2) {
                    for (int j = 0; j <= 2; j++) {
                        long seed = 9000 + n * 100 + ticks * 50 + d * 7 + j;
                        String what = n + " a tick for " + ticks + ", delay " + d + " jitter " + j;
                        VelocityWindowTest near = play(d, j, false, seed, salvo(n, ticks, false));
                        assertEquals(0, near.failures.size(), what + ": " + near.failures);
                        VelocityWindowTest far = play(d, j, false, seed, salvo(n, ticks, true));
                        assertEquals(0, far.failures.size(), "far, " + what + ": " + far.failures);
                        assertTrue(far.checks.judged() > 1190, "far, " + what + " judged " + far.checks.judged());
                    }
                }
            }
        }
    }

    /** A knockback every tick for 3 s to a client 3 s behind: more on their way than the queue holds. */
    @Test
    void legitPassesMoreThanTheQueueHolds() {
        Script hits = (t, i) -> {
            if (i % 200 >= 40 && i % 200 < 100) {
                t.velocity(0.4D * Math.cos(i), 0.36D, 0.4D * Math.sin(i));
            }
        };
        for (int j = 0; j <= 2; j++) {
            VelocityWindowTest t = play(60, j, false, 9900 + j, hits);
            assertEquals(0, t.failures.size(), "jitter " + j + ": " + t.failures);
            VelocityWindowTest cheat = play(60, 0, true, 9900 + j, hits);
            assertTrue(cheat.windowFailures > 100, "window failures " + cheat.windowFailures);
        }
    }

    @Test
    void ignoredKnockbackInASalvoFails() {
        for (int n : new int[]{8, 17, 40}) {
            for (int d = 0; d <= 6; d++) {
                for (int far = 0; far <= 1; far++) {
                    VelocityWindowTest t = play(d, 0, true, 9500 + n * 10 + d, salvo(n, 1, far == 1));
                    // 15 salvos.
                    assertTrue(t.windowFailures >= 15, n + (far == 1 ? " far" : " near") + " blasts, delay " + d
                            + " window failures " + t.windowFailures);
                }
            }
        }
    }

    @Test
    void ignoredCrowdFailsInTheWindow() {
        for (int d = 0; d <= 6; d++) {
            VelocityWindowTest t = play(d, 0, true, 8000 + d, crowd(7));
            // 15 crowds.
            assertTrue(t.windowFailures >= 15, "delay " + d + " window failures " + t.windowFailures);
        }
    }

    @Test
    void ignoredPairsFailInTheWindow() {
        for (int gap = 0; gap <= 2; gap++) {
            for (int d = 0; d <= 6; d++) {
                VelocityWindowTest t = play(d, 0, true, 3000 + gap * 100 + d, pairs(gap, false));
                // 20 pairs: each must fail at least once.
                assertTrue(t.windowFailures >= 20, "gap " + gap + " delay " + d + " window failures "
                        + t.windowFailures + " judged " + t.checks.judged());
            }
        }
    }

    @Test
    void ignoredBurstFailsInTheWindow() {
        for (int d = 0; d <= 6; d++) {
            VelocityWindowTest t = play(d, 0, true, 4000 + d, BURST);
            // 15 bursts.
            assertTrue(t.windowFailures >= 15, "delay " + d + " window failures " + t.windowFailures);
        }
    }

    @Test
    void report() {
        if (System.getenv("VELOCITY_REPORT") == null) {
            return;
        }
        StringBuilder b = new StringBuilder("\nscenario delay jitter | legitFail legitJudged | cheatWindowFail cheatJudged\n");
        for (int sc = 0; sc < 5; sc++) {
            for (int d = 0; d <= 6; d++) {
                for (int j = 0; j <= 2; j += 2) {
                    Script s = sc < 3 ? pairs(sc, false) : sc == 3 ? pairs(0, true) : BURST;
                    VelocityWindowTest l = play(d, j, false, 5000 + sc * 100 + d * 7 + j, s);
                    VelocityWindowTest c = play(d, j, true, 5000 + sc * 100 + d * 7 + j, s);
                    b.append(sc < 3 ? "gap" + sc : sc == 3 ? "same" : "burst").append(' ').append(d).append(' ')
                            .append(j).append(" | ").append(l.failures.size()).append(' ').append(l.checks.judged())
                            .append(" | ").append(c.windowFailures).append(' ').append(c.checks.judged()).append('\n');
                }
            }
        }
        System.out.println(b);
    }
}
