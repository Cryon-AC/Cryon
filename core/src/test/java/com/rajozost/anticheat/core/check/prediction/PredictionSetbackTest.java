package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * PredictionA's setback, played out: a server that sets back on every PredictionA failure (to
 * {@link PredictionChecks#takeSetbackTarget}, {@code S08} then {@code S12} with the target's motion) and a 1.8.9 client
 * that processes them {@code delay} ticks later. A cheat must gain nothing over a legit client with the same keys; a
 * legit client is never set back, at any delay, with knockback.
 */
class PredictionSetbackTest {

    enum Cheat { NONE, SPEED, FLY, ANTI_KB, HIGH_JUMP }

    interface Packet {
        void apply(PlayerPhysics c);
    }

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private int failures;
    private String firstFailure;
    private boolean setbackAsked;
    private boolean sprintSent;
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            if (failures++ == 0) {
                firstFailure = v.detail;
            }
            setbackAsked = true;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final PlayerPhysics client = new PlayerPhysics();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private final double[] target = new double[6];
    private long nanos = 1_000_000_000L;
    private int tick;
    private short id = -1;
    int delay;
    Cheat cheat = Cheat.NONE;
    boolean setbacks = true;
    int setbackCount;
    double maxY;

    PredictionSetbackTest() {
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
        client.x = 0.5;
        client.y = 0.0;
        client.z = 0.5;
        client.onGround = true;
    }

    private void send(Packet p) {
        inFlight.addLast(new Object[]{tick + delay, p});
    }

    /** The server's knockback: S12, as {@code EntityTrackerEntry} sends it. */
    private void velocity(double x, double y, double z) {
        int ix = (int) (x * 8000.0D);
        int iy = (int) (y * 8000.0D);
        int iz = (int) (z * 8000.0D);
        ctx.serverEntityVelocity(nanos, 1, ix, iy, iz);
        send(c -> {
            if (cheat == Cheat.ANTI_KB) {
                return;
            }
            c.motionX = ix / 8000.0D;
            c.motionY = iy / 8000.0D;
            c.motionZ = iz / 8000.0D;
        });
    }

    /** S08 (absolute): the client moves there, clears its motion and answers with C06 (on-ground false). */
    private void teleport(double x, double y, double z) {
        ctx.serverPlayerPosLook(nanos, x, y, z, 0.0F, 0.0F, 0);
        send(c -> {
            c.x = x;
            c.y = y;
            c.z = z;
            c.motionX = 0.0D;
            c.motionY = 0.0D;
            c.motionZ = 0.0D;
            ctx.clientFlying(nanos, true, x, y, z, true, c.yaw, 0.0F, false);
        });
    }

    /** Server tick: the setback asked for, then the knockback of the scenario, then the transaction. */
    private void serverTick(int i, int knockbackEvery) {
        if (setbackAsked) {
            setbackAsked = false;
            if (setbacks && checks.takeSetbackTarget(target)) {
                setbackCount++;
                teleport(target[0], target[1], target[2]);
                // S12 after S08: the client applies the motion the teleport cleared (the anti-KB cheat ignores it
                // too, as it ignores every S12 for itself).
                if (target[3] != 0.0D || target[4] != 0.0D || target[5] != 0.0D) {
                    velocity(target[3], target[4], target[5]);
                }
            }
        }
        if (knockbackEvery > 0 && i % knockbackEvery == knockbackEvery / 2) {
            velocity(0.4D, 0.36D, 0.0D);
        }
        ctx.serverTransaction(nanos, 0, id, false);
        short sent = id--;
        send(c -> ctx.clientTransaction(nanos, 0, sent, true));
    }

    /** The client holds forward with sprint (walks when {@code walk}), jumps now and then, turns a little. */
    void run(int ticks, long seed, int knockbackEvery, boolean walk) {
        Random r = new Random(seed);
        boolean jump = false;
        for (int i = 0; i < ticks; i++) {
            serverTick(i, knockbackEvery);
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Packet) inFlight.removeFirst()[1]).apply(client);
            }
            if (r.nextInt(12) == 0) {
                jump = !jump;
            }
            client.yaw += (float) (r.nextGaussian() * 4.0);
            boolean sprint = !walk;
            client.airSprinting = client.sprinting;
            client.sprinting = sprint;
            client.sneaking = false;
            client.moveSpeed = (float) (sprint ? 0.1D * 1.3D : 0.1D) * (cheat == Cheat.SPEED ? 1.3F : 1.0F);
            client.jumpBoost = 0;
            client.jumpTicks = 0;
            if (sprint != sprintSent) {
                sprintSent = sprint;
                ctx.clientEntityAction(nanos, sprint ? ConnectionEvents.ACTION_START_SPRINTING
                        : ConnectionEvents.ACTION_STOP_SPRINTING);
            }
            boolean wasGround = client.onGround;
            client.tick(world, walk ? 0 : 1, 0, jump, false);
            if (cheat == Cheat.FLY && !client.onGround && client.motionY < 0.0D) {
                client.motionY = 0.0D; // glide: no fall
            }
            if (cheat == Cheat.HIGH_JUMP && wasGround && !client.onGround && client.motionY > 0.0D) {
                client.y += 0.3D; // higher jump
            }
            maxY = Math.max(maxY, client.y);
            ctx.clientFlying(nanos, true, client.x, client.y, client.z, true, client.yaw, 0.0F, client.onGround);
            nanos += 50_000_000L;
            tick++;
        }
    }

    double distance() {
        return Math.hypot(client.x - 0.5, client.z - 0.5);
    }

    @Test
    void legitIsNeverSetBack() {
        for (int d = 0; d <= 5; d++) {
            PredictionSetbackTest t = new PredictionSetbackTest();
            t.delay = d;
            t.run(1200, 100 + d, 60, false);
            assertEquals(0, t.failures, "delay " + d + ": " + t.firstFailure);
            assertEquals(0, t.setbackCount, "delay " + d);
            assertTrue(t.checks.judged() > 900, "delay " + d + " judged " + t.checks.judged());
        }
    }

    @Test
    void speedGainsNothing() {
        for (int d = 0; d <= 4; d++) {
            PredictionSetbackTest legit = new PredictionSetbackTest();
            legit.delay = d;
            legit.run(600, 200 + d, 0, false);
            PredictionSetbackTest cheat = new PredictionSetbackTest();
            cheat.delay = d;
            cheat.cheat = Cheat.SPEED;
            cheat.run(600, 200 + d, 0, false);
            PredictionSetbackTest free = new PredictionSetbackTest();
            free.delay = d;
            free.cheat = Cheat.SPEED;
            free.setbacks = false;
            free.run(600, 200 + d, 0, false);
            assertTrue(cheat.setbackCount > 10, "delay " + d + " setbacks " + cheat.setbackCount);
            assertTrue(free.distance() > legit.distance() * 1.05D, "the cheat works without setbacks");
            assertTrue(cheat.distance() <= legit.distance() + 1E-6, "delay " + d + ": cheat " + cheat.distance()
                    + " legit " + legit.distance());
        }
    }

    @Test
    void flyAndHighJumpGainNoHeight() {
        for (Cheat c : new Cheat[]{Cheat.FLY, Cheat.HIGH_JUMP}) {
            for (int d = 0; d <= 4; d++) {
                PredictionSetbackTest legit = new PredictionSetbackTest();
                legit.delay = d;
                legit.run(600, 300 + d, 0, false);
                PredictionSetbackTest cheat = new PredictionSetbackTest();
                cheat.delay = d;
                cheat.cheat = c;
                cheat.run(600, 300 + d, 0, false);
                assertTrue(cheat.setbackCount > 5, c + " delay " + d + " setbacks " + cheat.setbackCount);
                // The client may stand at most a few held-back ticks of its own cheat above a legit jump.
                assertTrue(cheat.maxY <= legit.maxY + (c == Cheat.HIGH_JUMP ? 0.31D : 0.05D),
                        c + " delay " + d + ": cheat " + cheat.maxY + " legit " + legit.maxY);
                // In the end it is on the ground, where a legit client is.
                assertTrue(cheat.client.y < 1.3D, c + " delay " + d + " y " + cheat.client.y);
            }
        }
    }

    @Test
    void antiKnockbackTakesTheKnockbackAnyway() {
        for (int d = 0; d <= 4; d++) {
            PredictionSetbackTest legit = new PredictionSetbackTest();
            legit.delay = d;
            legit.run(1000, 400 + d, 100, true);
            PredictionSetbackTest cheat = new PredictionSetbackTest();
            cheat.delay = d;
            cheat.cheat = Cheat.ANTI_KB;
            cheat.run(1000, 400 + d, 100, true);
            PredictionSetbackTest free = new PredictionSetbackTest();
            free.delay = d;
            free.cheat = Cheat.ANTI_KB;
            free.setbacks = false;
            free.run(1000, 400 + d, 100, true);
            assertTrue(cheat.setbackCount >= 10, "delay " + d + " setbacks " + cheat.setbackCount);
            double legitX = legit.client.x;
            double freeX = free.client.x;
            assertTrue(legitX > freeX + 3.0D, "knockback moves a legit client: " + legitX + " vs " + freeX);
            // The setback puts the client where the knockback took it: most of the legit push is kept.
            assertTrue(cheat.client.x - freeX >= 0.35D * (legitX - freeX), "delay " + d + ": cheat x "
                    + cheat.client.x + ", legit " + legitX + ", without setbacks " + freeX);
        }
    }
}
