package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.ModernServer;
import com.rajozost.anticheat.core.sim.SimClient;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayDeque;
import java.util.Random;
import java.util.UUID;
import java.util.function.LongConsumer;

/**
 * A 1.9+ client of one release for check tests: 50 ms ticks, a transaction from the server every tick, a ping with
 * jitter and kept order, and {@code LocalPlayer.sendPosition}: nothing in a tick that did not move, turn or land (unless
 * the translator ends every tick). A target stands 2 blocks east of where it starts; it moves north and south only.
 */
public final class ModernClient {

    public static final int SELF = 1;
    public static final int TARGET = 42;
    public static final int[] RELEASES = {Protocols.V1_9, 340, Protocols.V1_13, 754, Protocols.V1_18_2,
        Protocols.V1_21, 769, Protocols.V1_21_5, Protocols.V1_21_11};
    private static final long MS = 1_000_000L;

    public final PlayerContext player = new PlayerContext(UUID.randomUUID(), "p");
    private final ConnectionEvents ctx;
    public final Random r;
    private final ArrayDeque<Packet> up = new ArrayDeque<>();
    /** Transactions on their way down: {delivery, id, knockback before it}. */
    private final ArrayDeque<long[]> down = new ArrayDeque<>();
    private final boolean skips;
    private final double threshold;
    private final int pingMs;
    private final int jitterMs;
    private long tick;
    private long lastUp;
    private long lastDown;
    private short id = -1;
    private boolean hitNext;
    private boolean holding;
    private int delayMs;
    private boolean ground = true;
    private double z = 0.5D;
    private double sentZ = 0.5D;
    private float yaw = -90.0F;
    private int reminder;
    /** Ticks without a flying packet. */
    public int idle;
    /** Client ticks since the last own knockback arrived; large before the first. */
    public int sinceKnockback = 1 << 20;

    private static final class Packet {
        long at;
        final LongConsumer send;

        Packet(long at, LongConsumer send) {
            this.at = at;
            this.send = send;
        }
    }

    public ModernClient(int protocol, boolean tickEnd, int pingMs, int jitterMs, long seed, Object... listeners) {
        this(new SimClient(protocol, false, tickEnd), 20.0F, pingMs, jitterMs, seed, listeners);
    }

    /** {@code attackSpeed}: what ViaVersion or a modern server gives it. */
    public ModernClient(SimClient client, float attackSpeed, int pingMs, int jitterMs, long seed, Object... listeners) {
        int protocol = client.protocol;
        ctx = ModernServer.of(client.server, player);
        r = new Random(seed * 31L + protocol);
        this.pingMs = pingMs;
        this.jitterMs = jitterMs;
        skips = client.skipsTicks();
        threshold = Protocols.movementThreshold(protocol);
        ctx.clientVersion(0L, protocol);
        if (client.tickEnd) {
            ctx.clientTickEnd(0L);
        }
        ctx.serverViaAttackSpeed(0L, attackSpeed);
        for (Object listener : listeners) {
            player.addListeners(listener);
        }
        ctx.serverJoinGame(0L, SELF);
        ctx.serverSpawnPlayer(0L, TARGET, 80, 64 * 32, 16);
        for (int i = 0; i < 60; i++) {
            begin();
            end(0.1D, true);
        }
    }

    /** The server hits the player in its next tick: {@code S12} before that tick's transaction. */
    public void hitPlayer() {
        hitNext = true;
    }

    /** What the client sends from now on arrives {@code ms} later than its connection makes it (order kept); 0 ends it. */
    public void delay(int ms) {
        delayMs = ms;
    }

    /** Holds everything the client sends (true), or lets it all out in one burst (false). */
    public void hold(boolean hold) {
        if (holding && !hold) {
            lastUp = Math.max(lastUp, tick * 50L * MS + pingMs * MS / 2);
            for (Packet p : up) {
                if (p.at == Long.MAX_VALUE) {
                    p.at = lastUp;
                }
            }
        }
        holding = hold;
    }

    /** The client's frame: the server's packets that arrived. Clicks and item use follow, then {@link #end}. */
    public void begin() {
        tick++;
        sinceKnockback++;
        long t = tick * 50L * MS;
        long server = t - 25L * MS;
        while (!up.isEmpty() && up.peek().at <= server) {
            Packet p = up.poll();
            p.send.accept(p.at);
        }
        lastDown = Math.max(lastDown, server + pingMs * MS / 2 + r.nextInt(jitterMs + 1) * MS);
        if (hitNext) {
            // The plugin writes one before a knockback as well.
            transaction(server, false);
            ctx.serverEntityVelocity(server, SELF, 0, 3000, 2000);
        }
        transaction(server, hitNext);
        hitNext = false;
        lastUp = Math.max(lastUp, t + (pingMs / 2 + delayMs) * MS + r.nextInt(jitterMs + 1) * MS);
        while (!down.isEmpty() && down.peek()[0] <= t) {
            long[] p = down.poll();
            if (p[2] != 0) {
                sinceKnockback = 0;
            }
            send(at -> ctx.clientTransaction(at, 0, (short) p[1], true));
        }
    }

    private void transaction(long server, boolean afterHit) {
        ctx.serverTransaction(server, 0, id, false);
        down.add(new long[]{lastDown, id--, afterHit ? 1 : 0});
    }

    public void send(LongConsumer packet) {
        up.add(new Packet(holding ? Long.MAX_VALUE : lastUp, packet));
    }

    public void attack() {
        send(at -> {
            ctx.clientAttack(at, TARGET);
            ctx.clientSwing(at);
        });
    }

    public void swing() {
        send(ctx::clientSwing);
    }

    public void release() {
        send(at -> ctx.clientDigging(at, ConnectionEvents.DIG_RELEASE_USE_ITEM));
    }

    public void block() {
        send(at -> {
            ctx.traceItemUse(at, ConnectionEvents.USE_BLOCK);
            ctx.clientBlockPlace(at, ConnectionEvents.PLACE_FACE_USE_ITEM);
        });
    }

    /** The tick's end: a move of {@code speed} blocks (it turns around at 0.6 blocks from the start) and a turn. */
    public void end(double speed, boolean turn) {
        z += tick / 12 % 2 == 0 ? speed : -speed;
        if (turn) {
            yaw = -90.0F + r.nextFloat() * 4.0F - 2.0F;
        }
        reminder++;
        boolean pos = Math.abs(z - sentZ) > threshold || reminder >= 20;
        if (!pos && !turn && skips) {
            idle++;
            return;
        }
        if (pos) {
            sentZ = z;
            reminder = 0;
        }
        double sent = sentZ;
        float sentYaw = yaw;
        boolean sendPos = pos;
        send(at -> ctx.clientFlying(at, sendPos, 0.5D, 64.0D, sent, turn, sentYaw, 0.0F, ground));
    }
}
