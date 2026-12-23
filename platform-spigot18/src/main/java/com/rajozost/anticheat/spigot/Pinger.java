package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.Arrays;
import java.util.concurrent.Executor;

/**
 * Main tick, first: one transaction per player at the start of the tick (the scheduler runs before the world and the
 * entity tracker), plus BadPacketsQ's canaries and the keep-alive probes. What to send and every id are decided here,
 * on the main thread, as before; the writes go to each connection's network thread in one task per event loop instead
 * of one per player. A write from the main thread is a task on that event loop anyway (and wakes it), and tasks keep
 * their order, so every packet still precedes whatever the main thread sends that player later in the tick.
 */
final class Pinger implements Runnable {

    private final SessionRegistry sessions;
    private final CheckService checks;
    private final ServerEngine engine;
    // Main thread scratch: this tick's writes, grouped by event loop.
    private Executor[] loops = new Executor[8];
    private User[][] users = new User[8][];
    private PacketWrapper<?>[][] packets = new PacketWrapper<?>[8][];
    private int[] counts = new int[8];
    private int loopCount;

    Pinger(SessionRegistry sessions, CheckService checks) {
        this.sessions = sessions;
        this.checks = checks;
        this.engine = sessions.engine();
    }

    @Override
    public void run() {
        long now = System.nanoTime();
        boolean silent = checks.config().get(CheckType.BLINK_B).enabled;
        boolean steady = checks.config().get(CheckType.BADPACKETS_B).enabled
                || checks.config().get(CheckType.PINGSPOOF_G).enabled;
        boolean canary = checks.config().get(CheckType.BADPACKETS_Q).enabled;
        for (Session session : sessions.all()) {
            PacketWrapper<?> transaction = session.transactionPacket();
            PacketWrapper<?> canaryPacket = canary ? session.canaryPacket() : null;
            PacketWrapper<?> probe = (silent || steady) && session.check(LagChecks.class) != null
                    ? session.probePacket(now, silent, steady) : null;
            if (transaction == null && canaryPacket == null && probe == null) {
                continue;
            }
            User user = session.user();
            Executor loop = session.eventLoop();
            if (loop == null) {
                // Event loop unknown: written from here, as PacketEvents does it (one task each).
                send(user, transaction);
                send(user, canaryPacket);
                send(user, probe);
                continue;
            }
            int b = batch(loop);
            add(b, user, transaction);
            add(b, user, canaryPacket);
            add(b, user, probe);
        }
        for (int b = 0; b < loopCount; b++) {
            int n = counts[b];
            User[] u = Arrays.copyOf(users[b], n);
            PacketWrapper<?>[] p = Arrays.copyOf(packets[b], n);
            Arrays.fill(users[b], 0, n, null);
            Arrays.fill(packets[b], 0, n, null);
            counts[b] = 0;
            Executor loop = loops[b];
            loops[b] = null;
            loop.execute(() -> {
                for (int i = 0; i < u.length; i++) {
                    send(u[i], p[i]);
                }
            });
        }
        loopCount = 0;
    }

    private void send(User user, PacketWrapper<?> packet) {
        if (packet == null) {
            return;
        }
        try {
            engine.send(user, packet);
        } catch (RuntimeException closed) {
            // A connection that closed meanwhile: the others still get theirs.
        }
    }

    private int batch(Executor loop) {
        for (int b = 0; b < loopCount; b++) {
            if (loops[b] == loop) {
                return b;
            }
        }
        if (loopCount == loops.length) {
            int size = loops.length * 2;
            loops = Arrays.copyOf(loops, size);
            users = Arrays.copyOf(users, size);
            packets = Arrays.copyOf(packets, size);
            counts = Arrays.copyOf(counts, size);
        }
        loops[loopCount] = loop;
        if (users[loopCount] == null) {
            users[loopCount] = new User[32];
            packets[loopCount] = new PacketWrapper<?>[32];
        }
        return loopCount++;
    }

    private void add(int b, User user, PacketWrapper<?> packet) {
        if (packet == null) {
            return;
        }
        int n = counts[b];
        if (n == users[b].length) {
            users[b] = Arrays.copyOf(users[b], n * 2);
            packets[b] = Arrays.copyOf(packets[b], n * 2);
        }
        users[b][n] = user;
        packets[b][n] = packet;
        counts[b] = n + 1;
    }

    /** Netty's {@code Channel.eventLoop()} (an {@link Executor}) through the public interface, or null. */
    static Executor eventLoopOf(Object channel) {
        if (channel == null) {
            return null;
        }
        try {
            Class<?> type = Class.forName("io.netty.channel.Channel", false, channel.getClass().getClassLoader());
            Object loop = type.getMethod("eventLoop").invoke(channel);
            return loop instanceof Executor ? (Executor) loop : null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }
}
