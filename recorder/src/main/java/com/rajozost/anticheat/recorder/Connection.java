package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.replay.ConnectionEventsTee;
import com.rajozost.anticheat.replay.FightRecorder;
import com.rajozost.anticheat.replay.RecordingStore;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;

import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/** One player's connection while it is recorded. Everything but {@link #touch} runs on its network thread. */
final class Connection {

    /** 30-60 s of calm before the first hit, 15 s after the last; a fight over 10 minutes goes on in the next file. */
    private static final FightRecorder.Limits LIMITS = new FightRecorder.Limits(30L, 15L, 600L, 1 << 20);

    final Channel channel;
    final String name;
    final PlayerContext context;
    final ConnectionEvents sink;
    final ClientVersion version;
    /** The client's food level as last told, -1 before. */
    int food = -1;
    private final int entityId;
    private final FightRecorder recorder;
    /** Everyone who is recorded now, by entity id. */
    private final ConcurrentHashMap<Integer, Connection> others;
    private final Logger log;
    /** Another player's hit on this one, for this connection's own thread to pick up. */
    private volatile boolean touched;
    private boolean ended;

    Connection(Channel channel, int entityId, Players.Entry player, ClientVersion version, RecordingStore store,
               ConcurrentHashMap<Integer, Connection> others, Logger log) {
        this.channel = channel;
        this.entityId = entityId;
        this.name = player.name();
        this.version = version;
        this.others = others;
        this.log = log;
        // The context gets the number too: the real name and UUID stay out of everything that records.
        this.context = new PlayerContext(player.recordedAs(), name);
        this.recorder = new FightRecorder(context, () -> store.open(name), name, player.recordedAs(), version::comment,
                LIMITS);
        this.sink = new ConnectionEventsTee(recorder, context);
    }

    /** What the server told the client in its join, before this connection was followed. */
    void begin(Runnable join) {
        others.put(entityId, this);
        guarded("the join", join);
    }

    /** Every client packet, before anything else on the server sees it. */
    void client(ByteBuf packet) {
        if (ended || !packet.isReadable()) {
            return;
        }
        int start = packet.readerIndex();
        try {
            long now = System.nanoTime();
            pickUp(now);
            ClientPackets.read(this, packet, now);
        } catch (RuntimeException broken) {
            // A client may send anything; the server gets the packet as it is and judges it itself.
        } finally {
            packet.readerIndex(start);
        }
    }

    /** Every server packet, as the client gets it (ViaVersion's own translation comes after). */
    void server(ByteBuf packet) {
        if (ended || !packet.isReadable()) {
            return;
        }
        int start = packet.readerIndex();
        try {
            long now = System.nanoTime();
            pickUp(now);
            ServerPackets.read(this, packet, now);
        } catch (RuntimeException e) {
            // From here on the recording would be wrong about what the client saw.
            log.warning("Stopped recording " + name + ": cannot read packet 0x"
                    + Integer.toHexString(packet.getUnsignedByte(start)) + " (" + e + ")");
            end();
        } finally {
            packet.readerIndex(start);
        }
    }

    private void guarded(String what, Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            log.warning("Stopped recording " + name + ": " + what + " failed (" + e + ")");
            end();
        }
    }

    private void pickUp(long now) {
        if (touched) {
            touched = false;
            recorder.hit(now);
        }
    }

    /** This player hits another: both are recorded. */
    void hits(int target, long now) {
        recorder.hit(now);
        Connection other = others.get(target);
        if (other != null && other != this) {
            other.touch();
        }
    }

    /** Any thread. */
    private void touch() {
        touched = true;
    }

    void end() {
        if (!ended) {
            ended = true;
            others.remove(entityId, this);
            recorder.close();
        }
    }
}
