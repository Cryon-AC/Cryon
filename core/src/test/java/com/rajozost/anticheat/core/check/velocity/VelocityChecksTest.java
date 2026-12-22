package com.rajozost.anticheat.core.check.velocity;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.Protocols;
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
    /** Open air over a plain, full floor (default slipperiness, no edge anywhere). */
    private static final MotionView OPEN_AIR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }

        @Override
        public boolean solidFloor(double minX, double minZ, double maxX, double maxZ, double feetY, long acked) {
            return true;
        }
    };
    /** The same without a proven floor: sneaking on the ground is not judged (as before 2026-12-20). */
    private static final MotionView NO_FLOOR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };
    /** What the client does in the tick it applies a knockback. */
    static final int KEYS_RANDOM = 0;
    /** Jump reset: forward held, sprinting, a jump when on the ground. */
    static final int KEYS_JUMP_RESET = 1;
    /** No keys: a cut hides best behind an input the client did not make. */
    static final int KEYS_NONE = 2;
    /** Sneak tap: sneaking starts in the knockback tick (where an edge could stop the move), random keys. */
    static final int KEYS_SNEAK = 3;
    /**
     * Phantom sprint jump: no keys and no jump, but the 0.2 a sprint jump adds along the yaw (towards the attacker) is
     * added anyway whenever the knockback alone lifts the client to the jump height or above (0.435), where the height
     * cannot tell a jump.
     */
    static final int KEYS_PHANTOM_JUMP = 4;
    /** The view the simulation drains with. */
    private static MotionView view = OPEN_AIR;
    /** Swing + C02 on an id the server never spawned, sent in every knockback tick (they slow nothing on the client). */
    private static int bogusAttacks;
    /**
     * A delayed cut (Vape "Ticks", Drip "Delay", hurt-time modes): the knockback tick takes all of it, then at the start
     * of the tick {@code delayTicks} later the motion is multiplied by {@code delayHorizontal} / {@code delayVertical}
     * (the vertical only while it rises), only on knockbacks that found the client on the ground with
     * {@code delayGroundOnly}. 0: off.
     */
    private static int delayTicks;
    private static double delayHorizontal = 1.0D;
    private static double delayVertical = 1.0D;
    private static boolean delayGroundOnly;
    /** Fewest server ticks between two knockbacks (0: any, as the tests were measured), so the client lands between. */
    private static int kbMinGap;
    /**
     * 0: a 1.8.9 client. Otherwise a client of that protocol through ViaVersion: its motion cutoff (0.003, from 1.21.5
     * the horizontal one by length), and it skips idle ticks: nothing is sent in a tick that moved at most its move
     * threshold from the last sent position, kept its rotation and its ground (a position every 20 ticks anyway). The
     * yaw then stays put in half of the ticks and the keys are let go of in a third, so such ticks happen.
     */
    private static int clientProtocol;

    static final class Result {
        long judged;
        long failedA;
        long failedB;
        long failedF;
        long failedH;
        long failedJ;
        int confirmedJ;
        int confirmedA;
        int confirmedB;
        int confirmedF;
        int confirmedH;
        int confirmedC;
        /** Knockbacks VelocityH judged in the air ticks after, and those it found cut. */
        long afterJudged;
        long afterCuts;
        int hits;
        int delayedCuts;
        /** Ticks a 1.9+ client sent nothing for (idle). */
        int skipped;
        /** VelocityJ: ticks followed in height, and first air ticks after the ground followed horizontally. */
        long verticalJudged;
        long groundAfterJudged;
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
        return simulate(seed, seconds, horizontal, vertical, downMs, jitterMs, KEYS_RANDOM, 1);
    }

    static Result simulate(long seed, int seconds, double horizontal, double vertical, int downMs, int jitterMs,
                           int kbKeys) {
        return simulate(seed, seconds, horizontal, vertical, downMs, jitterMs, kbKeys, 1);
    }

    /** @param maxBurst most knockbacks in one server tick (FFA: several attackers, rods, arrows at once) */
    static Result simulate(long seed, int seconds, double horizontal, double vertical, int downMs, int jitterMs,
                           int kbKeys, int maxBurst) {
        return simulate(seed, seconds, horizontal, vertical, downMs, jitterMs, kbKeys, maxBurst, 1.0D);
    }

    /**
     * @param shave what the cheat keeps of the horizontal motion in every airborne tick up to 10 ticks after a
     *              knockback (1 = vanilla; LiquidBounce AACPush divides by 1.014)
     */
    static Result simulate(long seed, int seconds, double horizontal, double vertical, int downMs, int jitterMs,
                           int kbKeys, int maxBurst, double shave) {
        Random rnd = new Random(seed);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        if (clientProtocol != 0) {
            ctx.clientVersion(0, clientProtocol);
        }
        boolean modern = clientProtocol != 0;
        double cutoff = modern ? 0.003D : 0.005D;
        boolean cutByLength = clientProtocol >= 770;
        double moveSq = clientProtocol >= 758 ? 2.0E-4D * 2.0E-4D : 9.0E-4D;
        Result r = new Result();
        VelocityChecks checks = new VelocityChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.VELOCITY_E || v.check == CheckType.VELOCITY_I) {
                // Jump timing: KEYS_JUMP_RESET jumps in every knockback tick by construction (a module).
                return;
            }
            if (v.check == CheckType.VELOCITY_A) {
                r.failedA++;
            } else if (v.check == CheckType.VELOCITY_F) {
                r.failedF++;
            } else if (v.check == CheckType.VELOCITY_H) {
                r.failedH++;
            } else if (v.check == CheckType.VELOCITY_J) {
                r.failedJ++;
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
        MotionView drainView = view;
        ctx.addTickListener((p, n) -> checks.drain(drainView));

        PriorityQueue<Event> wire = new PriorityQueue<>();
        long[] order = {0};
        // Packets to the client, in TCP order: {arrival at the client, kind, payload...}.
        List<double[]> downlink = new ArrayList<>();
        long lastDown = 0;
        long lastUp = 0;
        short[] txId = {-1};

        wire.add(new Event(0, order[0]++, () -> ctx.serverJoinGame(0, 7)));
        // The player the simulated client hits back: only a hit on a player the client has slows it.
        wire.add(new Event(0, order[0]++, () -> ctx.serverSpawnPlayer(0, 99, 0, 64 * 32, 0)));
        // Server: a tick every 50 ms with a tick-start transaction; knockback now and then, then a transaction.
        long end = seconds * 1000L * MS;
        int sinceServerKb = Integer.MAX_VALUE / 2;
        for (long t = MS; t < end; t += 50 * MS) {
            List<double[]> packets = new ArrayList<>();
            packets.add(new double[]{0, txId[0]--});
            int burst = rnd.nextInt(12) == 0 ? 1 + rnd.nextInt(maxBurst) : 0;
            if (++sinceServerKb < kbMinGap) {
                burst = 0;
            } else if (burst > 0) {
                sinceServerKb = 0;
            }
            for (int b = 0; b < burst; b++) {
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
        float sentYaw = Float.NaN;
        boolean sentGround = true;
        int next = 0;
        boolean sprinting = false;
        boolean sneaking = false;
        int shaveTicks = 0;
        int sinceKb = Integer.MAX_VALUE / 2;
        boolean delayArmed = false;
        for (long ct = 17 * MS; ct < end; ct += 50 * MS) {
            List<Runnable> out = new ArrayList<>();
            boolean kbTick = false;
            float kbYaw = 0;
            sinceKb++;
            while (next < downlink.size() && downlink.get(next)[0] <= ct) {
                double[] p = downlink.get(next++);
                if (p[1] == 0) {
                    short id = (short) p[2];
                    out.add(() -> ctx.clientTransaction(0, 0, id, true));
                } else {
                    // handleEntityVelocity, then whatever the cheat keeps.
                    r.hits++;
                    kbTick = true;
                    kbYaw = (float) (Math.toDegrees(Math.atan2(-p[2], p[4])) + 180.0D);
                    mx = p[2] / 8000.0D * horizontal;
                    my = p[3] / 8000.0D * vertical;
                    mz = p[4] / 8000.0D * horizontal;
                    sinceKb = 0;
                    delayArmed = delayTicks > 0 && (!delayGroundOnly || onGround);
                }
            }
            if (delayArmed && sinceKb == delayTicks) {
                mx *= delayHorizontal;
                mz *= delayHorizontal;
                if (my > 0.0D) {
                    my *= delayVertical;
                }
                r.delayedCuts++;
            }
            // ---- one tick (EntityLivingBase.onLivingUpdate, simplified to flat open ground) ----
            if (kbTick) {
                shaveTicks = 10;
            } else if (shaveTicks > 0) {
                shaveTicks--;
                if (!onGround) {
                    mx *= shave;
                    mz *= shave;
                }
            }
            if (!modern || rnd.nextBoolean()) {
                yaw += (float) (rnd.nextGaussian() * 20);
            }
            if (kbTick && kbKeys != KEYS_RANDOM) {
                // Facing the attacker: the knockback points backwards, along a key direction (within a few degrees).
                yaw = kbYaw + (float) (rnd.nextGaussian() * 4);
            }
            if (rnd.nextInt(20) == 0) {
                sneaking = !sneaking;
                int action = sneaking ? PlayerContext.ACTION_START_SNEAKING : PlayerContext.ACTION_STOP_SNEAKING;
                out.add(() -> ctx.clientEntityAction(0, action));
            }
            int forward = rnd.nextInt(3) - 1;
            int strafe = rnd.nextInt(3) - 1;
            if (modern && rnd.nextInt(3) == 0) {
                // Hands off the keys more often, so idle ticks (sent as nothing) come up.
                forward = 0;
                strafe = 0;
            }
            sprinting = forward == 1 && !sneaking && rnd.nextInt(4) != 0;
            boolean forceJump = false;
            boolean phantom = false;
            if (kbTick && kbKeys == KEYS_JUMP_RESET) {
                forward = 1;
                strafe = 0;
                if (sneaking) {
                    sneaking = false;
                    out.add(() -> ctx.clientEntityAction(0, PlayerContext.ACTION_STOP_SNEAKING));
                }
                sprinting = true;
                forceJump = true;
            } else if (kbTick && kbKeys == KEYS_NONE) {
                forward = 0;
                strafe = 0;
                sprinting = false;
            } else if (kbTick && kbKeys == KEYS_PHANTOM_JUMP) {
                forward = 0;
                strafe = 0;
                sprinting = false;
                phantom = onGround && my >= 0.42D;
            } else if (kbTick && kbKeys == KEYS_SNEAK && !sneaking) {
                sneaking = true;
                sprinting = false;
                out.add(() -> ctx.clientEntityAction(0, PlayerContext.ACTION_START_SNEAKING));
            }
            int attacks = kbTick && kbKeys != KEYS_RANDOM ? 0 : rnd.nextInt(6) == 0 ? 1 + rnd.nextInt(2) : 0;
            for (int a = 0; kbTick && a < bogusAttacks; a++) {
                out.add(() -> ctx.clientSwing(0));
                out.add(() -> ctx.clientAttack(0, 12345));
            }
            for (int a = 0; a < attacks; a++) {
                out.add(() -> ctx.clientSwing(0));
                out.add(() -> ctx.clientAttack(0, 99));
                if (sprinting) {
                    mx *= 0.6D;
                    mz *= 0.6D;
                    sprinting = false;
                }
            }
            if (cutByLength) {
                if (mx * mx + mz * mz < cutoff * cutoff) {
                    mx = 0;
                    mz = 0;
                }
            } else {
                if (Math.abs(mx) < cutoff) {
                    mx = 0;
                }
                if (Math.abs(mz) < cutoff) {
                    mz = 0;
                }
            }
            if (Math.abs(my) < cutoff) {
                my = 0;
            }
            float f = yaw * (float) Math.PI / 180.0F;
            double sin = VanillaMath.sin(f);
            double cos = VanillaMath.cos(f);
            boolean keysHeld = !(kbTick && (kbKeys == KEYS_NONE || kbKeys == KEYS_PHANTOM_JUMP));
            if (onGround && (forceJump || (keysHeld && rnd.nextInt(8) == 0))) {
                // 1.21.2+ keeps a higher motion (a knockback's).
                my = clientProtocol >= Protocols.V1_21_2 ? Math.max((double) 0.42F, my) : (double) 0.42F;
                if (sprinting) {
                    mx -= sin * 0.2F;
                    mz += cos * 0.2F;
                }
            }
            if (phantom) {
                mx -= sin * 0.2F;
                mz += cos * 0.2F;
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
            // moveEntityWithHeading picks the friction from onGround before the move (a float product).
            double friction = onGround ? (double) (0.6F * 0.91F) : (double) 0.91F;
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
            my = (my - 0.08D) * (double) 0.98F;
            boolean moved = (x - lastX) * (x - lastX) + (y - lastY) * (y - lastY) + (z - lastZ) * (z - lastZ) > moveSq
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
            if (!modern) {
                out.add(() -> ctx.clientFlying(0, moved, fx, fy, fz, true, fyaw, 0, g));
            } else if (moved || yaw != sentYaw || g != sentGround) {
                // LocalPlayer.sendPosition: position and/or rotation, or only the ground when it changed.
                boolean look = yaw != sentYaw;
                sentYaw = yaw;
                sentGround = g;
                out.add(() -> ctx.clientFlying(0, moved, fx, fy, fz, look, fyaw, 0, g));
            } else {
                r.skipped++;
            }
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
        r.confirmedF = checks.violations(CheckType.VELOCITY_F);
        r.confirmedH = checks.violations(CheckType.VELOCITY_H);
        r.confirmedJ = checks.violations(CheckType.VELOCITY_J);
        r.verticalJudged = checks.verticalJudged();
        r.groundAfterJudged = checks.groundAfterJudged();
        r.confirmedC = checks.violations(CheckType.VELOCITY_C);
        r.afterJudged = checks.afterJudged();
        r.afterCuts = checks.afterCuts();
        return r;
    }

    @Test
    void legitimateClientsNeverFail() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        for (int[] n : networks) {
            for (long seed = 1; seed <= 30; seed++) {
                Result r = simulate(seed, 120, 1.0D, 1.0D, n[0], n[1]);
                assertTrue(r.judged > 100, "too few velocities judged: " + r.judged);
                assertEquals(0, r.failedA + r.failedB + r.failedF + r.failedH + r.failedJ, "net " + n[0] + "+" + n[1] + " seed " + seed + ": "
                        + r.details);
            }
        }
    }

    /**
     * 1.9+ clients through ViaVersion (version branches): 1.12.2 (cutoff 0.003, threshold 0.03), 1.18.2 (threshold
     * 0.0002) and 1.21.5 (horizontal cutoff by length), all skipping idle ticks. Legit ones never fail; anti-knockback is
     * confirmed as for 1.8.
     */
    @Test
    void modernClientsAreJudgedOnTheirOwnRules() {
        int[][] networks = {{10, 0}, {40, 30}, {100, 120}, {150, 250}};
        try {
            for (int protocol : new int[]{340, 758, 770}) {
                clientProtocol = protocol;
                for (int[] n : networks) {
                    for (long seed = 1; seed <= 10; seed++) {
                        Result r = simulate(seed, 120, 1.0D, 1.0D, n[0], n[1]);
                        if (seed == 1) {
                            System.out.printf("protocol %d net %d+%d: %d of 2400 ticks skipped, %d judged%n", protocol,
                                    n[0], n[1], r.skipped, r.judged);
                        }
                        assertTrue(r.judged > 50, "too few velocities judged: " + r.judged);
                        assertEquals(0, r.failedA + r.failedB + r.failedF + r.failedH + r.failedJ, "protocol "
                                + protocol + " net " + n[0] + "+" + n[1] + " seed " + seed + ": " + r.details);
                    }
                }
                double[][] cheats = {{0.0D, 0.0D}, {0.5D, 1.0D}, {0.8D, 1.0D}, {1.0D, 0.5D}};
                for (double[] c : cheats) {
                    Result r = simulate(3, 60, c[0], c[1], 40, 30);
                    System.out.printf("protocol %d, horizontal %.0f%% vertical %.0f%%: %d hits, VelocityA %d / %d, "
                                    + "VelocityB %d / %d%n", protocol, c[0] * 100, c[1] * 100, r.hits, r.failedA,
                            r.confirmedA, r.failedB, r.confirmedB);
                    if (c[0] <= 0.8D) {
                        assertTrue(r.confirmedB > 0, protocol + ": horizontal " + c[0] + " not confirmed");
                    }
                    if (c[1] <= 0.5D) {
                        assertTrue(r.confirmedA > 0, protocol + ": vertical " + c[1] + " not confirmed");
                    }
                }
            }
        } finally {
            clientProtocol = 0;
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

    /**
     * Review 2026-12-20: every C02 used to allow one more x0.6, also on an id the client was never sent. A cut to
     * 0.6^4 behind four such attacks, or to 0.6 behind one, must still be confirmed.
     */
    @Test
    void attacksOnUnknownIdsExcuseNoCut() {
        double[][] cheats = {{0.6D * 0.6D * 0.6D * 0.6D, 4}, {0.6D, 1}};
        try {
            for (double[] c : cheats) {
                bogusAttacks = (int) c[1];
                Result r = simulate(3, 60, c[0], 1.0D, 40, 30);
                System.out.printf("horizontal %.1f%% behind %d unknown attacks: VelocityB %d failed / %d confirmed%n",
                        c[0] * 100, bogusAttacks, r.failedB, r.confirmedB);
                assertTrue(r.confirmedB > 0, "horizontal " + c[0] + " behind " + bogusAttacks + " not confirmed");
            }
            bogusAttacks = 4;
            Result legit = simulate(4, 60, 1.0D, 1.0D, 40, 30);
            assertEquals(0, legit.failedA + legit.failedB + legit.failedF + legit.failedH, legit.details.toString());
        } finally {
            bogusAttacks = 0;
        }
    }

    /**
     * Closet anti-knockback: a few percent cut, hidden in a jump reset or behind keys the client did not press, facing
     * the attacker (the knockback along a key direction). VelocityB accepts any input length up to 0.13, so a cut
     * passes as "half a W"; VelocityF knows the lengths the keys give.
     */
    @Test
    void closetCutsAreConfirmed() {
        double[] kept = {0.98D, 0.95D, 0.9D, 0.85D};
        int[] modes = {KEYS_JUMP_RESET, KEYS_NONE};
        for (int mode : modes) {
            for (double h : kept) {
                Result r = simulate(5, 60, h, 1.0D, 40, 30, mode);
                System.out.printf("%s horizontal %.0f%%: %d hits, VelocityB %d failed / %d confirmed, VelocityF %d "
                                + "failed / %d confirmed%n", mode == KEYS_JUMP_RESET ? "jump reset" : "no keys", h * 100,
                        r.hits, r.failedB, r.confirmedB, r.failedF, r.confirmedF);
                assertTrue(r.confirmedB + r.confirmedF > 0, "mode " + mode + " horizontal " + h + " not confirmed");
                if (mode == KEYS_NONE) {
                    assertTrue(r.confirmedF > 0, "VelocityF: horizontal " + h + " not confirmed");
                }
            }
        }
    }

    /**
     * A sprint jump's 0.2 along the yaw without the jump, on the knockbacks that lift the client to the jump height
     * themselves (a sprint hit or a custom knockback): with both axes clear the height is the plain move, so only the
     * jump motion is a jump.
     */
    @Test
    void phantomSprintJumpIsConfirmed() {
        Result r = simulate(5, 120, 1.0D, 1.0D, 40, 30, KEYS_PHANTOM_JUMP);
        System.out.printf("phantom sprint jump: %d hits, VelocityB %d failed / %d confirmed, VelocityF %d failed / %d "
                + "confirmed%n", r.hits, r.failedB, r.confirmedB, r.failedF, r.confirmedF);
        assertTrue(r.confirmedB > 0, "phantom sprint jump not confirmed: " + r.details);
    }

    @Test
    void sneakTapCutsAreConfirmedOnAFullFloor() {
        for (double h : new double[]{0.95D, 0.9D, 0.8D}) {
            Result r = simulate(5, 60, h, 1.0D, 40, 30, KEYS_SNEAK);
            System.out.printf("sneak tap, horizontal %.0f%%: %d hits, VelocityB %d / %d, VelocityF %d / %d%n", h * 100,
                    r.hits, r.failedB, r.confirmedB, r.failedF, r.confirmedF);
            assertTrue(r.confirmedB + r.confirmedF > 0, "horizontal " + h + " not confirmed");
            // Without a proven floor the edge may explain the knockback tick: only VelocityF's cuts are gone (the hole
            // before 2026-12-20; VelocityC still follows the air ticks after).
            view = NO_FLOOR;
            try {
                Result old = simulate(5, 60, h, 1.0D, 40, 30, KEYS_SNEAK);
                System.out.printf("  without a floor: VelocityB/C %d, VelocityF %d%n", old.failedB, old.failedF);
                assertTrue(old.failedF < r.failedF, "no floor, horizontal " + h);
            } finally {
                view = OPEN_AIR;
            }
        }
        for (int seed = 0; seed < 20; seed++) {
            Result legit = simulate(seed, 120, 1.0D, 1.0D, 60, 80, KEYS_SNEAK);
            assertEquals(0, legit.failedA + legit.failedB + legit.failedF + legit.failedH, legit.details.toString());
        }
    }

    @Test
    void legitimateJumpResetsAndReleasedKeysNeverFail() {
        int[] modes = {KEYS_JUMP_RESET, KEYS_NONE};
        for (int mode : modes) {
            for (long seed = 1; seed <= 20; seed++) {
                Result r = simulate(seed, 120, 1.0D, 1.0D, 60, 80, mode);
                assertEquals(0, r.failedA + r.failedB + r.failedF + r.failedH + r.failedJ, "mode " + mode + " seed " + seed + ": " + r.details);
            }
        }
    }

    /**
     * FFA and teams: up to three knockbacks from different attackers in one server tick (each followed by a
     * transaction), so the client applies them in the same frame and only the last one moves it.
     */
    @Test
    void severalAttackersInOneTickNeverFail() {
        int[][] networks = {{10, 0}, {60, 80}, {150, 250}};
        for (int[] n : networks) {
            for (long seed = 1; seed <= 20; seed++) {
                for (int mode = KEYS_RANDOM; mode <= KEYS_NONE; mode++) {
                    // Up to 8 at once on the worst line: more velocities in flight than the check keeps.
                    Result r = simulate(seed, 120, 1.0D, 1.0D, n[0], n[1], mode, n[0] >= 150 ? 8 : 3);
                    assertEquals(0, r.failedA + r.failedB + r.failedF + r.failedH + r.failedJ, "net " + n[0] + "+" + n[1] + " mode " + mode
                            + " seed " + seed + ": " + r.details);
                }
            }
        }
    }

    /**
     * VelocityH: the first tick taken in full, then a little shaved off the motion in every air tick after it, which
     * VelocityC's bound (one air input of any length up to 0.026) lets pass.
     */
    @Test
    void airShavingIsConfirmed() {
        double[] keep = {0.995D, 1.0D / 1.014D, 0.98D, 0.95D};
        for (int mode = KEYS_RANDOM; mode <= KEYS_NONE; mode++) {
            for (double k : keep) {
                Result r = simulate(11, 60, 1.0D, 1.0D, 40, 30, mode, 1, k);
                System.out.printf("mode %d keeps %.4f per air tick: %d hits, VelocityB/C %d failed, B %d / C %d "
                                + "confirmed, VelocityH %d of %d cut, %d failed / %d confirmed%n", mode, k, r.hits,
                        r.failedB, r.confirmedB, r.confirmedC, r.afterCuts, r.afterJudged, r.failedH, r.confirmedH);
                assertTrue(r.confirmedH > 0, "mode " + mode + " keep " + k + " not confirmed");
            }
        }
    }

    @Test
    void legitimateAirTicksAreAllJudgedExactly() {
        long judged = 0;
        for (long seed = 1; seed <= 10; seed++) {
            for (int mode = KEYS_RANDOM; mode <= KEYS_NONE; mode++) {
                Result r = simulate(seed, 120, 1.0D, 1.0D, 60, 80, mode);
                assertEquals(0, r.afterCuts, "seed " + seed + " mode " + mode + ": " + r.details);
                judged += r.afterJudged;
            }
        }
        assertTrue(judged > 1000, "too few knockbacks judged in the air: " + judged);
    }

    @Test
    void closetCutsAreConfirmedInFfa() {
        Result r = simulate(7, 60, 0.95D, 1.0D, 40, 30, KEYS_NONE, 3);
        System.out.printf("FFA no keys horizontal 95%%: %d hits, VelocityB %d / %d, VelocityF %d / %d%n", r.hits,
                r.failedB, r.confirmedB, r.failedF, r.confirmedF);
        assertTrue(r.confirmedB + r.confirmedF > 0);
    }

    /**
     * VelocityJ (2026-12-21): a cut one tick after a knockback that found the client on the ground (a "delay" of one
     * tick, hurt-time 8 modes), which no Velocity check followed (VelocityC needs the move before it to start in the
     * air, and every tick after follows from the cut one), and a cut of the height in the air ticks after (only the
     * first tick's height was judged). Red team: both passed A/B/C/F/H at any share.
     */
    @Test
    void delayedCutsAreConfirmed() {
        // {delay, horizontal kept, vertical kept, ground hits only}
        double[][] cuts = {{1, 0.0, 1.0, 1}, {1, 0.5, 1.0, 1}, {1, 0.8, 1.0, 1}, {1, 1.0, 0.5, 0}, {1, 1.0, 0.0, 0},
                {2, 1.0, 0.5, 0}, {3, 1.0, 0.8, 0}, {1, 0.5, 0.5, 1}};
        try {
            kbMinGap = 30;
            for (double[] c : cuts) {
                delayTicks = (int) c[0];
                delayHorizontal = c[1];
                delayVertical = c[2];
                delayGroundOnly = c[3] == 1;
                for (int mode = KEYS_RANDOM; mode <= KEYS_NONE; mode++) {
                    Result r = simulate(5, 120, 1.0D, 1.0D, 40, 30, mode);
                    System.out.printf("delay %d keeps %.0f%% horizontal, %.0f%% vertical%s, mode %d: %d cuts, "
                                    + "VelocityC %d / H %d / J %d confirmed (J %d failed)%n", delayTicks,
                            delayHorizontal * 100, delayVertical * 100, delayGroundOnly ? " on ground hits" : "",
                            mode, r.delayedCuts, r.confirmedC, r.confirmedH, r.confirmedJ, r.failedJ);
                    assertTrue(r.delayedCuts > 15, "too few cuts: " + r.delayedCuts);
                    assertTrue(r.confirmedJ > 0, "delay " + delayTicks + " " + c[1] + "/" + c[2] + " mode " + mode
                            + " not confirmed");
                }
            }
        } finally {
            delayTicks = 0;
            delayHorizontal = 1.0D;
            delayVertical = 1.0D;
            delayGroundOnly = false;
            kbMinGap = 0;
        }
    }

    /** A few percent cut one tick after a ground hit passes VelocityJ's bound (one air input); VelocityH's exact keys. */
    @Test
    void smallDelayedCutsOnGroundHitsAreConfirmed() {
        try {
            delayTicks = 1;
            delayGroundOnly = true;
            kbMinGap = 30;
            for (double k : new double[]{0.9D, 0.95D, 0.98D}) {
                delayHorizontal = k;
                Result r = simulate(13, 240, 1.0D, 1.0D, 40, 30, KEYS_NONE);
                System.out.printf("delay 1 keeps %.0f%% on ground hits, no keys: %d cuts, VelocityH %d of %d cut, "
                                + "%d confirmed, J %d confirmed%n", k * 100, r.delayedCuts, r.afterCuts, r.afterJudged,
                        r.confirmedH, r.confirmedJ);
                assertTrue(r.confirmedH + r.confirmedJ > 0, "keep " + k + " not confirmed");
            }
        } finally {
            delayTicks = 0;
            delayHorizontal = 1.0D;
            delayGroundOnly = false;
            kbMinGap = 0;
        }
    }

    /** The ticks VelocityJ adds are judged on a legit client (and never fail: legitimateClientsNeverFail). */
    @Test
    void legitimateTicksAfterAKnockbackAreFollowedInHeight() {
        long vertical = 0;
        long ground = 0;
        try {
            for (int gap : new int[]{0, 30}) {
                kbMinGap = gap;
                for (long seed = 1; seed <= 10; seed++) {
                    for (int mode = KEYS_RANDOM; mode <= KEYS_NONE; mode++) {
                        Result r = simulate(seed, 120, 1.0D, 1.0D, 60, 80, mode);
                        assertEquals(0, r.failedJ + r.failedH, "gap " + gap + " seed " + seed + " mode " + mode + ": "
                                + r.details);
                        vertical += r.verticalJudged;
                        ground += r.groundAfterJudged;
                    }
                }
            }
        } finally {
            kbMinGap = 0;
        }
        System.out.printf("legit: %d ticks followed in height, %d first air ticks after the ground%n", vertical,
                ground);
        assertTrue(vertical > 5000, "too few heights judged: " + vertical);
        assertTrue(ground > 500, "too few first air ticks judged: " + ground);
    }
}
