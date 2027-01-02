package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockChange;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerKeepAlive;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerMultiBlockChange;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.blocks.Unanswered;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.spigot.engine.ServerEngine;

import io.netty.channel.Channel;

import java.util.concurrent.Executor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The anti-cheat's own packets to one client: transactions, canaries, keep-alive probes, what follows a setback,
 * and blocks the server's answer to a click leaves out.
 * Nothing goes out before the client has a world.
 */
final class OwnPackets implements Unanswered.Answer {

    static final int PROBE_SILENCE_MS = 100;
    static final int PROBE_EVERY_MS = 100;
    static final int PROBE_MAX_SILENCE_MS = 10_000;
    /** FakeLagC: a probe at least this often while the player ticks normally. */
    static final int PROBE_STEADY_MS = 250;
    private static final int PROBE_CAPACITY = 128;
    /** Probe ids count down from here; the server's own ids are its clock in milliseconds. */
    private static final long PROBE_ID_BASE = -1_000_000_000L;
    private static final int PROBE_ID_MASK = 0xFFFFF;
    private static final int FIRST_TRANSACTION = 16_384;
    static final int CANARY_MIN_TICKS = 40;
    static final int CANARY_MAX_TICKS = 120;

    private final User user;
    private final ServerEngine engine;
    private final PlayerContext context;
    /** Not from the first id, where other anti-cheats begin. */
    private final AtomicInteger transactionCounter = new AtomicInteger(FIRST_TRANSACTION);
    /** Whose pings wait for an answer. */
    final PingLog pings = new PingLog();
    /** Main thread only: ticks until the next canary. */
    private int canaryCountdown = CANARY_MIN_TICKS;
    private final AtomicBoolean postTransactionScheduled = new AtomicBoolean();
    private volatile boolean inWorld;
    private volatile int tick;
    private volatile long lastFlyingNanos = -1;
    // Keep-alive probes (BlinkB) written and not yet answered; main thread writes, network thread takes.
    private final long[] probes = new long[PROBE_CAPACITY];
    private int probeNext;
    private long lastProbeNanos;
    private final AtomicInteger probeCounter = new AtomicInteger();
    /** Main thread: {@link #eventLoop()}. */
    private Executor eventLoop;
    private boolean eventLoopLooked;

    OwnPackets(User user, ServerEngine engine, PlayerContext context) {
        this.user = user;
        this.engine = engine;
        this.context = context;
    }

    /** The first packet of the server's tick {@code number} was just written. */
    void tickBegan(int number) {
        tick = number;
    }

    /** The last server tick whose first packet was written. */
    int tick() {
        return tick;
    }

    /**
     * Writes one own transaction ping. Ids are negative, cycling through -1 .. -32767, which keeps them apart from
     * inventory transactions (positive) and lets {@code LatencyTracker} recognise them. {@link PingLog} tells them from
     * another plugin's.
     */
    void sendTransaction() {
        if (!inWorld) {
            // Before the client has a player entity (before its first movement packet), an S32 would crash it:
            // handleConfirmTransaction dereferences thePlayer.
            return;
        }
        user.sendPacket(nextTransaction());
    }

    /**
     * Network thread, while the player's own {@code S12} is being written: writes one own transaction ahead of it,
     * without a flush, so the velocity's flush carries both. Transaction v then sits right before the velocity instead
     * of at the start of the tick (milliseconds earlier on a busy server, where a frame boundary can fall between).
     */
    void writeTransactionBeforeSend() {
        if (inWorld) {
            user.writePacket(nextTransaction());
        }
    }

    /** Main tick: the transaction {@link #sendTransaction} would write now (the {@link Pinger} writes it), or null. */
    PacketWrapper<?> transactionPacket() {
        return inWorld ? nextTransaction() : null;
    }

    private PacketWrapper<?> nextTransaction() {
        return engine.transaction(nextId());
    }

    private short nextId() {
        short id;
        do {
            id = (short) -(1 + (transactionCounter.getAndIncrement() & 0x7FFFFFFF) % 32767);
        } while (!pings.make(id));
        return id;
    }

    /**
     * Main thread, every tick: now and then (every {@value #CANARY_MIN_TICKS}-{@value #CANARY_MAX_TICKS} ticks, at
     * random) writes a canary for BadPacketsQ: an {@code S32} with the next own id, but accepted. The 1.8.9 client
     * reads and ignores it (1.7.10 too, and 1.9-1.16.5, whose {@code handleContainerAck} answers only an unaccepted
     * one); a client that makes its own transaction answers answers it. Not for 1.17+, where ViaVersion drops an
     * accepted {@code S32} ({@link Protocols#readsAcceptedTransactions}). Returns the canary for the {@link Pinger} to
     * write, or null.
     */
    PacketWrapper<?> canaryPacket() {
        if (!inWorld || !Protocols.readsAcceptedTransactions(context.protocol()) || --canaryCountdown > 0) {
            return null;
        }
        canaryCountdown = CANARY_MIN_TICKS
                + ThreadLocalRandom.current().nextInt(CANARY_MAX_TICKS - CANARY_MIN_TICKS + 1);
        return engine.canary(nextId());
    }

    /**
     * Main thread: the player's own velocity ({@code S12}), right after a setback teleport. Sent through PacketEvents
     * (not {@code setVelocity}, which waits for the tracker and fires PlayerVelocityEvent), so it follows the
     * {@code S08} on the wire and the outbound bridge records it like any server velocity.
     */
    void sendSelfVelocity(double x, double y, double z) {
        int id = context.selfEntityId();
        if (!inWorld || id == -1) {
            return;
        }
        user.sendPacket(new WrapperPlayServerEntityVelocity(id, new Vector3d(x, y, z)));
    }

    /**
     * Network thread, while an {@code S1B} that puts {@code rider} on {@code vehicle} (-1: none) is being written, before
     * the core reads it. A 1.9+ client shows a boat or mount it got off where it steered it, and the tracker repeats the
     * place of one that stands only once in three seconds: it is told that at once, by a move of 0.
     */
    void placeVehicle(PacketSendEvent event, int rider, int vehicle) {
        int from = context.riding().vehicle(rider);
        if (!inWorld || rider != context.selfEntityId() || from == -1 || from == vehicle
                || !Protocols.newerThan18(context.protocol())
                || !context.bodies().has(from) && context.mobs().get(from) == null) {
            return;
        }
        Object channel = event.getChannel();
        event.getTasksAfterSend().add(() -> ChannelHelper.runInEventLoop(channel,
                () -> user.writePacket(new WrapperPlayServerEntityRelativeMove(from, 0.0D, 0.0D, 0.0D, true))));
    }

    /**
     * Main thread (setback resync): one {@code S22} with these blocks of chunk column {@code chunkX, chunkZ}, through
     * PacketEvents (the outbound bridge sees it as any block change). Before the {@code S08}: both are queued on the
     * connection's event loop in call order.
     */
    void sendBlocks(int chunkX, int chunkZ, WrapperPlayServerMultiBlockChange.EncodedBlock[] blocks) {
        if (!inWorld) {
            return;
        }
        user.sendPacket(new WrapperPlayServerMultiBlockChange(new Vector3i(chunkX, 0, chunkZ), null, blocks));
    }

    /** Main thread: one {@code S23}, which the outbound bridge sees as any other. */
    @Override
    public void send(int x, int y, int z, int state) {
        if (inWorld) {
            user.sendPacket(new WrapperPlayServerBlockChange(new Vector3i(x, y, z), state));
        }
    }

    /** Network thread: as {@link #send}, without a flush: the next packet's carries it. */
    void write(int x, int y, int z, int state) {
        if (inWorld) {
            user.writePacket(new WrapperPlayServerBlockChange(new Vector3i(x, y, z), state));
        }
    }

    /** Network thread: a flying packet arrived. */
    void markFlying(long nanos) {
        lastFlyingNanos = nanos;
    }

    /**
     * Main thread, every tick. If {@code silent}: while no flying packet has come for {@value #PROBE_SILENCE_MS} ms,
     * writes an own keep-alive every {@value #PROBE_EVERY_MS} ms (up to {@value #PROBE_MAX_SILENCE_MS} ms). The 1.8.9
     * client answers keep-alives on its network thread, so an answer that comes while ticks do not proves the
     * connection works (BlinkB). If {@code steady}: also one at least every {@value #PROBE_STEADY_MS} ms while the
     * player ticks. A keep-alive the client answers ahead of a transaction written before it, while held ticks keep
     * coming, shows a client that holds its own packets and lets keep-alives through (FakeLagC); the server writes one
     * only every 2 s. The answers are dropped before the server sees them. A 1.9+ client answers them the same way
     * (1.19.4+ hold them while the window is frozen, {@code Protocols.defersKeepAliveWhileFrozen}); it sends nothing
     * while it stands still, and ViaVersion's idle packets do not count as its flying packets ({@code InboundBridge}). Returns the keep-alive for the
     * {@link Pinger} to write, or null.
     */
    PacketWrapper<?> probePacket(long now, boolean silent, boolean steady) {
        long last = lastFlyingNanos;
        if (!inWorld || last < 0 || now - last > PROBE_MAX_SILENCE_MS * 1_000_000L) {
            return null;
        }
        long since = now - lastProbeNanos;
        boolean due = silent && now - last >= PROBE_SILENCE_MS * 1_000_000L && since >= PROBE_EVERY_MS * 1_000_000L
                || steady && since >= PROBE_STEADY_MS * 1_000_000L;
        if (!due) {
            return null;
        }
        lastProbeNanos = now;
        long id = PROBE_ID_BASE - (probeCounter.getAndIncrement() & PROBE_ID_MASK);
        synchronized (probes) {
            probes[probeNext] = id;
            probeNext = (probeNext + 1) % PROBE_CAPACITY;
        }
        return new WrapperPlayServerKeepAlive(id);
    }

    /**
     * Main thread: the connection's network thread (Netty's event loop), or null where it cannot be found. Looked up
     * once: a channel stays on one event loop for its life.
     */
    Executor eventLoop() {
        if (!eventLoopLooked) {
            eventLoopLooked = true;
            eventLoop = Pinger.eventLoopOf(user.getChannel());
        }
        return eventLoop;
    }

    /** Any thread: how many answers we have asked the client for, transactions and probes. */
    int asked() {
        return transactionCounter.get() - FIRST_TRANSACTION + probeCounter.get();
    }

    /** Whether {@code id} can be one of our transactions'; {@link PingLog} knows whether it is. */
    static boolean transactionId(int id) {
        return id < 0 && id >= -32767;
    }

    /** Whether {@code id} is one that {@link #probePacket} gives out. */
    static boolean probeId(long id) {
        return id <= PROBE_ID_BASE && id >= PROBE_ID_BASE - PROBE_ID_MASK;
    }

    /** Network thread: true (and forgotten) if {@code id} answers one of our probes. */
    boolean takeProbe(long id) {
        if (id >= 0) {
            return false; // the server's own: ViaBackwards counts them from 0 for a 1.8 client
        }
        synchronized (probes) {
            for (int i = 0; i < PROBE_CAPACITY; i++) {
                if (probes[i] == id) {
                    probes[i] = 0;
                    return true;
                }
            }
        }
        return false;
    }

    /** Marks that the client has a world and player entity (its first movement packet arrived). */
    void markInWorld() {
        inWorld = true;
    }

    /** Claims the right to schedule a post-burst transaction; false if one is already scheduled. */
    boolean claimPostTransaction() {
        return postTransactionScheduled.compareAndSet(false, true);
    }

    /** Network thread: the transaction that {@link #claimPostTransaction} gave the right to. */
    void sendPostTransaction() {
        postTransactionScheduled.set(false);
        sendTransaction();
    }

    /** Network thread, from a handler in the pipeline while it writes a packet: a transaction once that is done. */
    void sendTransactionSoon() {
        if (claimPostTransaction()) {
            ((Channel) user.getChannel()).eventLoop().execute(this::sendPostTransaction);
        }
    }
}
