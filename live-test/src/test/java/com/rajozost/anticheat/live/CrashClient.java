package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.ClientSays;
import com.rajozost.anticheat.live.net.Connection;
import java.io.IOException;

/**
 * A 1.8 or 1.21.11 connection with no game behind it: it answers what the server asks and stands still. With {@link #ask} it is a
 * bystander that measures how long the server takes to answer, through its Netty thread and its main thread.
 */
final class CrashClient implements Connection.Listener, AutoCloseable {

    private static final int S_KEEP_ALIVE = 0x00;
    private static final int S_POSITION = 0x08;
    private static final int S_TRANSACTION = 0x32;
    private static final int S_TAB_COMPLETE = 0x3A;
    private static final int C_POSITION_LOOK = 0x06;
    private static final int C_TRANSACTION = 0x0F;
    private static final int C_TAB_COMPLETE = 0x14;

    private static final int MODERN_S_SUGGESTIONS = 0x0F;
    private static final int MODERN_S_KEEP_ALIVE = 0x2B;
    private static final int MODERN_S_PING = 0x3B;
    private static final int MODERN_S_POSITION = 0x46;
    private static final int MODERN_S_CHUNKS = 0x0B;
    private static final int MODERN_C_CONFIRM = 0x00;
    private static final int MODERN_C_CHUNKS = 0x0A;
    private static final int MODERN_C_SUGGESTION = 0x0E;
    private static final int MODERN_C_KEEP_ALIVE = 0x1B;
    private static final int MODERN_C_LOADED = 0x2B;
    private static final int MODERN_C_PONG = 0x2C;

    final Connection connection;
    private final boolean modern;
    /** Why the server ended the connection, or null while it is open. */
    volatile String closed;
    volatile boolean spawned;
    private volatile long asked;
    private volatile long slowest;

    CrashClient(int port, String name, boolean modern) throws IOException {
        this.modern = modern;
        connection = modern ? Connection.loginModern("127.0.0.1", port, name, Connection.offlineUuid(name),
                ClientSays.VANILLA)
                : Connection.login("127.0.0.1", port, name);
        connection.startReading(name, this);
    }

    /** One question at a time: a tab completion, which the server answers from its main thread. */
    void ask() {
        if (closed != null || asked != 0L) {
            return;
        }
        asked = System.nanoTime();
        if (modern) {
            send(MODERN_C_SUGGESTION, new Buf().writeVarInt(1).writeString("/he"));
        } else {
            send(C_TAB_COMPLETE, new Buf().writeString("zz").writeBoolean(false));
        }
    }

    /** The longest wait for an answer since the last call, an open question included, in milliseconds. */
    long slowestMillis() {
        long open = asked;
        long worst = Math.max(slowest, open == 0L ? 0L : System.nanoTime() - open);
        slowest = 0L;
        return worst / 1_000_000L;
    }

    void send(int id, Buf payload) {
        try {
            connection.send(id, payload);
        } catch (IOException e) {
            onClosed(e.getMessage());
        }
    }

    @Override
    public void onPacket(int id, Buf in) {
        if (modern) {
            onModernPacket(id, in);
            return;
        }
        switch (id) {
            case S_KEEP_ALIVE:
                send(S_KEEP_ALIVE, new Buf().writeVarInt(in.readVarInt()));
                break;
            case S_TRANSACTION:
                send(C_TRANSACTION, new Buf().writeByte(in.readByte()).writeShort(in.readShort()).writeByte(1));
                break;
            case S_POSITION:
                send(C_POSITION_LOOK, new Buf().writeDouble(in.readDouble()).writeDouble(in.readDouble())
                        .writeDouble(in.readDouble()).writeFloat(in.readFloat()).writeFloat(in.readFloat())
                        .writeBoolean(false));
                spawned = true;
                break;
            case S_TAB_COMPLETE:
                answered();
                break;
            default:
                break;
        }
    }

    private void onModernPacket(int id, Buf in) {
        switch (id) {
            case MODERN_S_KEEP_ALIVE:
                send(MODERN_C_KEEP_ALIVE, new Buf().writeLong(in.readLong()));
                break;
            case MODERN_S_PING:
                send(MODERN_C_PONG, new Buf().writeInt(in.readInt()));
                break;
            case MODERN_S_CHUNKS:
                send(MODERN_C_CHUNKS, new Buf().writeFloat(20.0F));
                break;
            case MODERN_S_POSITION:
                send(MODERN_C_CONFIRM, new Buf().writeVarInt(in.readVarInt()));
                if (!spawned) {
                    send(MODERN_C_LOADED, new Buf());
                }
                spawned = true;
                break;
            case MODERN_S_SUGGESTIONS:
                answered();
                break;
            default:
                break;
        }
    }

    private void answered() {
        slowest = Math.max(slowest, System.nanoTime() - asked);
        asked = 0L;
    }

    @Override
    public void onReadDrained() {
        // answers go out as they are made
    }

    @Override
    public void onClosed(String reason) {
        if (closed == null) {
            closed = String.valueOf(reason);
        }
    }

    @Override
    public void close() {
        connection.close();
    }
}
