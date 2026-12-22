package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * A minimal 1.21.11 client: joins, answers teleports, keep-alives, pings and chunk batches as vanilla does, and walks
 * in a small circle on the flat world at 20 ticks per second, every tick ended by {@code CLIENT_TICK_END}. It has no
 * physics: only for what does not judge movement ({@code LiveModernServerTest}). Packet ids are protocol 774's.
 */
public final class ModernClient implements Connection.Listener {

    private static final int S_CHUNK_BATCH_FINISHED = 0x0B;
    private static final int S_DISCONNECT = 0x20;
    private static final int S_KEEP_ALIVE = 0x2B;
    private static final int S_PING = 0x3B;
    private static final int S_POSITION = 0x46;
    private static final int C_TELEPORT_CONFIRM = 0x00;
    private static final int C_CHUNK_BATCH_RECEIVED = 0x0A;
    private static final int C_TICK_END = 0x0C;
    private static final int C_KEEP_ALIVE = 0x1B;
    private static final int C_POSITION_LOOK = 0x1E;
    private static final int C_PLAYER_LOADED = 0x2B;
    private static final int C_PONG = 0x2C;

    public final String name;
    private final Connection connection;
    private final Thread ticks;
    private volatile String closed;
    private volatile int pings;
    private volatile int sentTicks;
    /** The last teleport (feet); the circle goes round it. */
    private volatile double[] at;

    /** Joins; the walk starts at the server's first teleport. */
    public ModernClient(String host, int port, String name) throws IOException {
        this.name = name;
        connection = Connection.loginModern(host, port, name,
                UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8)));
        connection.startReading(name + "-read", this);
        ticks = new Thread(this::walk, name + "-ticks");
        ticks.setDaemon(true);
        ticks.start();
    }

    /** The server's pings answered so far. */
    public int pings() {
        return pings;
    }

    public int ticks() {
        return sentTicks;
    }

    /** Why the connection ended, or null while it is open. */
    public String closed() {
        return closed;
    }

    public void disconnect() {
        ticks.interrupt();
        connection.close();
    }

    @Override
    public void onPacket(int id, Buf in) {
        try {
            if (id == S_PING) {
                connection.send(C_PONG, new Buf().writeInt(in.readInt()));
                pings++;
            } else if (id == S_KEEP_ALIVE) {
                connection.send(C_KEEP_ALIVE, new Buf().writeLong(in.readLong()));
            } else if (id == S_CHUNK_BATCH_FINISHED) {
                connection.send(C_CHUNK_BATCH_RECEIVED, new Buf().writeFloat(20F));
            } else if (id == S_POSITION) {
                int teleport = in.readVarInt();
                double[] to = {in.readDouble(), in.readDouble(), in.readDouble()};
                connection.send(C_TELEPORT_CONFIRM, new Buf().writeVarInt(teleport));
                if (at == null) {
                    connection.send(C_PLAYER_LOADED, new Buf());
                }
                at = to;
            } else if (id == S_DISCONNECT) {
                closed = "kicked";
            }
        } catch (IOException e) {
            onClosed(e.toString());
        }
    }

    @Override
    public void onReadDrained() {
        // Each answer is sent at once.
    }

    @Override
    public void onClosed(String reason) {
        if (closed == null) {
            closed = reason;
        }
    }

    private void walk() {
        long next = System.nanoTime();
        try {
            for (int t = 0; closed == null; t++) {
                double[] c = at;
                if (c != null) {
                    double a = t / 20.0;
                    connection.send(C_POSITION_LOOK, new Buf().writeDouble(c[0] + Math.sin(a)).writeDouble(c[1])
                            .writeDouble(c[2] + Math.cos(a) - 1).writeFloat(t % 360).writeFloat(0F).writeByte(1));
                    connection.send(C_TICK_END, new Buf());
                    sentTicks++;
                }
                next += 50_000_000L;
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
                }
            }
        } catch (IOException | InterruptedException e) {
            // disconnected
        }
    }
}
