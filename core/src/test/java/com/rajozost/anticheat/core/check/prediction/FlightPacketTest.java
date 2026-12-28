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
import com.rajozost.anticheat.core.movement.PlayerPhysics;

import org.junit.jupiter.api.Test;

/**
 * Flight end to end through {@link PlayerContext}: the packets as the bridge reports them ({@code S39} with the
 * transaction written after it, {@code C13} before the tick's flying packet, {@code S07} respawn) behind 0-5 ticks of
 * ping. The client's abilities follow the 1.8.9 rules written out here ({@code handlePlayerAbilities} sets
 * {@code isFlying}, {@code allowFlying} and the fly speed; a double tap of jump toggles the flight and sends {@code C13};
 * landing while flying stops it and sends {@code C13}; a new entity does not fly). PredictionA must explain every
 * tick, and a fly hack must fail.
 */
class FlightPacketTest {

    interface Packet {
        void apply(Client c);
    }

    static final class Client {
        final PlayerPhysics p = new PlayerPhysics();
        boolean allow;
        boolean flying;
        /** A new EntityPlayerSP: its serverSneakState is false, so a held sneak key is sent again. */
        boolean newEntity;
    }

    enum Server {
        /** An admin's /fly: flight allowed, the client toggles it freely. */
        FLY_COMMAND,
        /** A lobby double jump: the toggle is cancelled at once (S39 not flying, not allowed) and given back on land. */
        DOUBLE_JUMP,
        /** /fly with /flyspeed changes now and then. */
        FLY_SPEED,
        /** A plugin that sends the abilities again every tick, and gives and takes the flight (a fly region). */
        EVERY_TICK
    }

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private final List<String> failures = new ArrayList<>();
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A) {
            failures.add(this.tick + ": " + v.detail);
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final Client client = new Client();
    private final ArrayDeque<Object[]> inFlight = new ArrayDeque<>();
    private long nanos = 1_000_000_000L;
    private int tick;
    private int delay;
    private short id = -1;
    /** Fly hack: flies whenever in the air, without a C13. */
    private boolean flyHack;

    FlightPacketTest() {
        ctx.addListeners(checks);
        ctx.addTickListener((pc, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
        client.p.x = 0.5;
        client.p.y = 0.0;
        client.p.z = 0.5;
        client.p.onGround = true;
    }

    private void send(Packet p) {
        inFlight.addLast(new Object[]{tick + delay, p});
    }

    private void abilities(boolean allow, boolean flying, float speed) {
        int flags = (flying ? 2 : 0) | (allow ? 4 : 0);
        ctx.serverAbilities(nanos, flags, speed, 0.1F);
        send(c -> {
            c.allow = allow;
            c.flying = flying;
            c.p.flySpeed = speed;
        });
    }

    private void respawn() {
        ctx.serverRespawn(nanos);
        send(c -> {
            c.allow = false;
            c.flying = false;
            c.p.flySpeed = 0.05F;
            c.newEntity = true;
        });
        double x = client.p.x;
        double z = client.p.z;
        ctx.serverPlayerPosLook(nanos, x, 0.0, z, 0.0F, 0.0F, 0);
        send(c -> {
            c.p.x = x;
            c.p.y = 0.0;
            c.p.z = z;
            c.p.motionX = 0.0D;
            c.p.motionY = 0.0D;
            c.p.motionZ = 0.0D;
            c.p.yaw = 0.0F;
            ctx.clientFlying(nanos, true, x, 0.0, z, true, 0.0F, 0.0F, false);
        });
    }

    private void run(int ticks, long seed, Server mode) {
        Random r = new Random(seed);
        boolean jump = false;
        boolean prevJump = false;
        boolean sneak = false;
        boolean serverAllow = true;
        int forward = 1;
        int strafe = 0;
        abilities(true, false, 0.05F);
        for (int i = 0; i < ticks; i++) {
            // ---- server tick
            if (mode == Server.FLY_SPEED && i % 150 == 75) {
                abilities(true, client.flying, r.nextBoolean() ? 0.1F : 0.05F);
            }
            if (mode == Server.EVERY_TICK) {
                serverAllow = i / 90 % 2 == 0;
                abilities(serverAllow, serverAllow, 0.05F);
            }
            if (i == ticks / 2) {
                respawn();
                abilities(true, false, 0.05F);
                serverAllow = true;
            }
            ctx.serverTransaction(nanos, 0, id, false);
            short sent = id--;
            send(c -> ctx.clientTransaction(nanos, 0, sent, true));
            // ---- client
            while (!inFlight.isEmpty() && (int) inFlight.peekFirst()[0] <= tick) {
                ((Packet) inFlight.removeFirst()[1]).apply(client);
            }
            prevJump = jump;
            if (r.nextInt(5) == 0) {
                jump = r.nextInt(3) != 0;
            }
            if (client.newEntity) {
                client.newEntity = false;
                if (sneak) {
                    ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SNEAKING);
                }
            }
            if (r.nextInt(25) == 0) {
                sneak = !sneak;
                ctx.clientEntityAction(nanos, sneak ? ConnectionEvents.ACTION_START_SNEAKING
                        : ConnectionEvents.ACTION_STOP_SNEAKING);
            }
            if (r.nextInt(10) == 0) {
                forward = r.nextInt(3) - 1;
                strafe = r.nextInt(3) - 1;
            }
            boolean c13 = false;
            if (client.allow && jump && !prevJump && r.nextInt(2) == 0) {
                client.flying = !client.flying;
                ctx.clientAbilities(nanos, (client.flying ? 2 : 0) | 4);
                c13 = true;
            }
            if (flyHack && !client.p.onGround) {
                client.flying = true;
            }
            client.p.yaw += (float) (r.nextGaussian() * 10.0);
            client.p.airSprinting = client.p.sprinting;
            client.p.sprinting = false;
            client.p.sneaking = sneak;
            client.p.moveSpeed = 0.1F;
            client.p.flying = client.flying;
            client.p.jumpTicks = 0;
            client.p.tick(world, forward, strafe, jump, false);
            if (client.p.onGround && client.flying && !flyHack) {
                client.flying = false;
                ctx.clientAbilities(nanos, client.allow ? 4 : 0);
            }
            if (mode == Server.DOUBLE_JUMP && c13 && client.flying) {
                // PlayerToggleFlightEvent cancelled: flight off, permission taken until the player lands.
                abilities(false, false, 0.05F);
                serverAllow = false;
            }
            if (System.getProperty("sim.debug") != null && seed == Long.getLong("sim.seed", -1L) && Math.abs(i - Integer.getInteger("sim.debug")) < 12) {
                System.out.printf("t%d fly=%b allow=%b c13=%b g=%b sn=%b j=%b keys=%d/%d pos=%.5f %.5f %.5f m=%.5f %.5f %.5f "
                        + "fails=%d%n", i, client.flying, client.allow, c13, client.p.onGround, sneak, jump, forward,
                        strafe, client.p.x, client.p.y, client.p.z, client.p.motionX, client.p.motionY,
                        client.p.motionZ, failures.size());
            }
            ctx.clientFlying(nanos, true, client.p.x, client.p.y, client.p.z, true, client.p.yaw, 0.0F,
                    client.p.onGround);
            if (mode == Server.DOUBLE_JUMP && !serverAllow && client.p.onGround && r.nextInt(4) == 0) {
                abilities(true, false, 0.05F);
                serverAllow = true;
            }
            nanos += 50_000_000L;
            tick++;
        }
    }

    @Test
    void legitFlightBehindLag() {
        for (Server mode : Server.values()) {
            for (int d = 0; d <= 5; d++) {
                for (long seed = 1; seed <= 3; seed++) {
                    FlightPacketTest t = new FlightPacketTest();
                    t.delay = d;
                    t.run(1500, seed * 10 + d, mode);
                    assertEquals(0, t.failures.size(), mode + " delay " + d + " seed " + seed + ": " + t.failures);
                    assertTrue(t.checks.judged() > 500, mode + " delay " + d + " judged " + t.checks.judged());
                }
            }
        }
    }

    /** Until 2026-12-28 the oldest of more than 16 on their way counted as processed: a client still flying failed. */
    @Test
    void abilitiesEveryTickBehindAFreeze() {
        for (int d = 0; d <= 40; d += 8) {
            FlightPacketTest t = new FlightPacketTest();
            t.delay = d;
            t.run(1500, 100 + d, Server.EVERY_TICK);
            assertEquals(0, t.failures.size(), "delay " + d + ": " + t.failures);
        }
    }

    @Test
    void flyHackFailsWithFlightAllowed() {
        FlightPacketTest t = new FlightPacketTest();
        t.delay = 2;
        t.flyHack = true;
        t.run(1500, 7, Server.DOUBLE_JUMP);
        assertTrue(t.failures.size() > 100, "failures " + t.failures.size());
    }
}
