package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.rajozost.anticheat.core.blocks.PlayerBlocks;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import java.util.Arrays;
import java.util.concurrent.Executor;

/**
 * Main tick, first: one transaction per player at the start of the tick (the scheduler runs before the world and the
 * entity tracker), plus BadPacketsQ's canaries, the keep-alive probes and the lots of KillAuraP's trap. What to send and
 * every id are decided here, on the main thread, as before; the writes go to each connection's network thread in one task
 * per event loop instead of one per player. A write from the main thread is a task on that event loop anyway (and wakes
 * it), and tasks keep their order, so every packet still precedes whatever the main thread sends that player later in the
 * tick.
 */
final class Pinger implements Runnable {

    private final SessionRegistry sessions;
    private final CheckService checks;
    private final ServerEngine engine;
    // Main thread scratch: this tick's writes, grouped by event loop.
    private Executor[] loops = new Executor[8];
    private Session[][] users = new Session[8][];
    private PacketWrapper<?>[][] packets = new PacketWrapper<?>[8][];
    private int[] counts = new int[8];
    private int loopCount;
    /** KillAuraP's lots are drawn: written before the tick's tasks are handed out. */
    private volatile boolean traps;
    /** {@link ArrowPathBlocker} works: as {@link #traps}. */
    private volatile boolean arrowPaths;
    private final WorldCopies copies;

    Pinger(SessionRegistry sessions, CheckService checks, WorldCopies copies) {
        this.copies = copies;
        this.sessions = sessions;
        this.checks = checks;
        this.engine = sessions.engine();
    }

    @Override
    public void run() {
        long now = System.nanoTime();
        int tick = copies.begin();
        boolean silent = checks.rules().config().get(CheckType.BLINK_B).enabled;
        boolean steady = checks.rules().config().get(CheckType.FAKELAG_C).enabled;
        boolean canary = checks.rules().config().get(CheckType.BADPACKETS_Q).enabled;
        traps = checks.rules().config().get(CheckType.KILLAURA_P).enabled && !checks.watch().on();
        arrowPaths = checks.settings().arrowPathBlocker() && !checks.watch().on();
        for (Session session : sessions.all()) {
            if (traps) {
                session.triggerBait.draw();
            }
            if (arrowPaths) {
                session.arrowPath.check();
            }
            PacketWrapper<?> transaction = session.packets.transactionPacket();
            PacketWrapper<?> canaryPacket = canary ? session.packets.canaryPacket() : null;
            PacketWrapper<?> probe = (silent || steady) && session.drained.lag != null
                    ? session.packets.probePacket(now, silent, steady) : null;
            if (transaction == null && canaryPacket == null && probe == null) {
                continue;
            }
            Executor loop = session.packets.eventLoop();
            if (loop == null) {
                // Event loop unknown: written from here, as PacketEvents does it (one task each).
                send(session, transaction, tick);
                send(session, canaryPacket, 0);
                send(session, probe, 0);
                continue;
            }
            int b = batch(loop);
            add(b, session, transaction);
            add(b, session, canaryPacket);
            add(b, session, probe);
        }
        for (int b = 0; b < loopCount; b++) {
            int n = counts[b];
            Session[] u = Arrays.copyOf(users[b], n);
            PacketWrapper<?>[] p = Arrays.copyOf(packets[b], n);
            Arrays.fill(users[b], 0, n, null);
            Arrays.fill(packets[b], 0, n, null);
            counts[b] = 0;
            Executor loop = loops[b];
            loops[b] = null;
            loop.execute(() -> {
                for (int i = 0; i < u.length; i++) {
                    send(u[i], p[i], i == 0 || u[i - 1] != u[i] ? tick : 0);
                }
            });
        }
        loopCount = 0;
    }

    /** {@code tick}: the server's tick this is the first packet of, or 0. */
    private void send(Session session, PacketWrapper<?> packet, int tick) {
        if (packet == null) {
            return;
        }
        try {
            if (!engine.plays(session.user())) {
                return; // its session ends with the client's answer
            }
            if (tick != 0) {
                session.triggerBait.begin(traps);
                session.arrowPath.begin(arrowPaths);
            }
            engine.send(session.user(), packet);
            if (tick == 0) {
                return;
            }
            session.packets.tickBegan(tick);
            PlayerBlocks own = session.ownBlocks();
            if (own != null) {
                own.tickBegins(tick, session.context().latency().sentSequence());
            }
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
            users[loopCount] = new Session[32];
            packets[loopCount] = new PacketWrapper<?>[32];
        }
        return loopCount++;
    }

    private void add(int b, Session session, PacketWrapper<?> packet) {
        if (packet == null) {
            return;
        }
        int n = counts[b];
        if (n == users[b].length) {
            users[b] = Arrays.copyOf(users[b], n * 2);
            packets[b] = Arrays.copyOf(packets[b], n * 2);
        }
        users[b][n] = session;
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
