package com.rajozost.anticheat.live.net;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * One connection in offline mode: handshake, login (compression, no encryption), then play packets; protocol 47 (1.8.x,
 * {@link #login}) or 1.21.11 with its configuration phase ({@link #loginModern}).
 * Frames are read on {@link #startReading}'s thread and handed to a {@link Listener}; {@link #send} may be called from
 * any thread and flushes every packet, as the 1.8.9 client's {@code NetworkManager} does ({@code writeAndFlush}).
 */
public final class Connection implements Closeable {

    /** Receives play packets on the reader thread. */
    public interface Listener {
        void onPacket(int id, Buf in);

        /** The bytes that arrived together are all decoded (Netty fires one read's packets back to back). */
        void onReadDrained();

        void onClosed(String reason);
    }

    /** What a module does with the packets the game sends. Any thread. */
    public interface Gate {
        /** True if it keeps the packet, to {@link #pass} it on later. */
        boolean takes(int id, Buf payload);
    }

    public static final int PROTOCOL_1_8 = 47;
    public static final int PROTOCOL_1_21_11 = 774;
    /**
     * The release of the modern bots: 1.21.11, or an older one with {@code -Dlive.client=1.21.3}, 1.21.1, 1.20.6,
     * 1.20.4, 1.19.4, 1.19.2, 1.18.2, 1.17.1, 1.16.5, 1.16.1, 1.15.2 or 1.14.4.
     */
    public static final int BOTS = bots(System.getProperty("live.client", "1.21.11"));

    private final Socket socket;
    private final DataInputStream in;
    private final OutputStream out;
    private int threshold = -1;
    /** The bot is 1.21.11's, the client it plays an older one: from the play phase on. */
    private volatile Dialect older;
    private final Deflater deflater = new Deflater();
    private final Inflater inflater = new Inflater();
    private volatile boolean closed;
    private volatile String fault;
    private volatile Gate gate;
    private Thread reader;

    private Connection(Socket socket) throws IOException {
        this.socket = socket;
        socket.setTcpNoDelay(true);
        in = new DataInputStream(new BufferedInputStream(socket.getInputStream(), 1 << 16));
        out = new BufferedOutputStream(socket.getOutputStream(), 1 << 14);
    }

    private static int bots(String release) {
        switch (release) {
            case "1.21.3":
                return EarlyMover.PROTOCOL;
            case "1.21.1":
                return OlderClient.PROTOCOL;
            case "1.20.6":
                return OlderClient.PROTOCOL_1_20_6;
            case "1.20.4":
                return NbtClient.PROTOCOL;
            case "1.19.4":
                return EarlierClient.PROTOCOL;
            case "1.19.2":
                return EarlierClient.PROTOCOL_1_19_2;
            case "1.18.2":
                return UncountedClient.PROTOCOL;
            case "1.17.1":
                return UncountedClient.PROTOCOL_1_17_1;
            case "1.16.5":
                return ConfirmingClient.PROTOCOL;
            case "1.16.1":
                return WholeChunkClient.PROTOCOL_1_16_1;
            case "1.15.2":
                return WholeChunkClient.PROTOCOL_1_15_2;
            case "1.14.4":
                return WholeChunkClient.PROTOCOL_1_14_4;
            default:
                return PROTOCOL_1_21_11;
        }
    }

    /** Connects and logs in as {@code name}; returns once the server sent Login Success. */
    public static Connection login(String host, int port, String name) throws IOException {
        return login(host, port, name, PROTOCOL_1_8);
    }

    /** 1.20.2: the configuration phase between login and play. */
    public static final int PROTOCOL_1_20_2 = 764;

    /** The offline-mode UUID the server gives {@code name}. */
    public static java.util.UUID offlineUuid(String name) {
        return java.util.UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Connects and logs in as {@code name} with a client of {@code protocol}; returns in the play state. 1.20.2+: the
     * login is acknowledged and the configuration phase is played like the client does it
     * ({@code ClientHandshakePacketListenerImpl.handleLoginFinished}: acknowledge, brand, client information; then
     * the known packs, keep-alives and pings answered, and the finish acknowledged).
     */
    public static Connection login(String host, int port, String name, int protocol) throws IOException {
        return login(host, port, name, protocol, null);
    }

    /** From the address {@code from} (null = any). */
    public static Connection login(String host, int port, String name, int protocol, java.net.InetAddress from)
            throws IOException {
        Socket s = new Socket();
        if (from != null) {
            s.bind(new InetSocketAddress(from, 0));
        }
        s.connect(new InetSocketAddress(host, port), 10_000);
        s.setSoTimeout(30_000);
        Connection c = new Connection(s);
        // Handshake (next state 2 = login) and Login Start (1.19.3-1.20.1: an optional UUID; 1.20.2+ the UUID).
        c.send(0x00, new Buf().writeVarInt(protocol).writeString(host).writeShort(port).writeVarInt(2));
        Buf start = new Buf().writeString(name);
        if (protocol >= PROTOCOL_1_20_2) {
            start.writeUuid(offlineUuid(name));
        } else if (protocol >= 761) {
            start.writeBoolean(true).writeUuid(offlineUuid(name)); // 1.19.3-1.20.1: an optional UUID
        }
        c.send(0x00, start);
        while (true) {
            Buf p = c.readPacket();
            int id = p.readVarInt();
            if (id == 0x03) {
                c.threshold = p.readVarInt();
            } else if (id == 0x02) {
                if (protocol >= PROTOCOL_1_20_2) {
                    c.send(0x03, new Buf()); // Login Acknowledged
                    c.configure();
                }
                return c; // Login Success
            } else if (id == 0x00) {
                String reason = p.readString();
                c.close();
                throw new IOException("login refused: " + reason);
            } else if (id == 0x01) {
                c.close();
                throw new IOException("server asked for encryption: online-mode must be false");
            } else if (id == 0x04 && protocol > PROTOCOL_1_8) {
                // Login plugin request (1.13+): a vanilla client understands none.
                c.send(0x02, new Buf().writeVarInt(p.readVarInt()).writeBoolean(false));
            }
        }
    }

    /** The configuration phase of a 1.20.5-1.21.5 client (packet ids of those releases). */
    private void configure() throws IOException {
        // Brand, then client information (1.21.2+: particle status at the end).
        Buf brand = new Buf().writeString("minecraft:brand").writeString("vanilla");
        send(0x02, brand);
        send(0x00, new Buf().writeString("en_us").writeByte(8).writeVarInt(0).writeBoolean(true).writeByte(0x7F)
                .writeVarInt(1).writeBoolean(false).writeBoolean(true).writeVarInt(0));
        while (true) {
            Buf p = readPacket();
            int id = p.readVarInt();
            switch (id) {
                case 0x02: // Disconnect
                    close();
                    throw new IOException("disconnected while configuring");
                case 0x03: // Finish Configuration
                    send(0x03, new Buf());
                    return;
                case 0x04: // Keep Alive
                    send(0x04, new Buf().writeLong(p.readLong()));
                    break;
                case 0x05: // Ping
                    send(0x05, new Buf().writeInt(p.readInt()));
                    break;
                case 0x0E: { // Select Known Packs: the vanilla client knows the server's vanilla packs
                    int n = p.readVarInt();
                    Buf known = new Buf().writeVarInt(n);
                    for (int i = 0; i < n; i++) {
                        known.writeString(p.readString()).writeString(p.readString()).writeString(p.readString());
                    }
                    send(0x07, known);
                    break;
                }
                default:
                    break; // registries, tags, features, brand
            }
        }
    }

    /**
     * Connects as a client of {@link #BOTS} and logs in as {@code name}: login, then the configuration phase as a
     * vanilla client answers it (no known data packs, so the server sends its registries whole); returns in the play
     * phase, whose packets have 1.21.11's ids and layouts for the bot whatever it speaks ({@link Dialect}).
     */
    public static Connection loginModern(String host, int port, String name, UUID uuid, ClientSays says)
            throws IOException {
        Socket s = new Socket();
        s.connect(new InetSocketAddress(host, port), 10_000);
        s.setSoTimeout(30_000);
        Connection c = new Connection(s);
        c.send(0x00, new Buf().writeVarInt(BOTS).writeString(host).writeShort(port).writeVarInt(2));
        c.send(0x00, BOTS < PROTOCOL_1_20_2 ? EarlierClient.start(name, uuid)
                : new Buf().writeString(name).writeUuid(uuid));
        for (boolean login = true; login; ) {
            Buf p = c.readPacket();
            int id = p.readVarInt();
            if (id == 0x03) {
                c.threshold = p.readVarInt();
            } else if (id == 0x02 && BOTS < PROTOCOL_1_20_2) {
                c.older = Dialect.ofTheBots();
                return c;
            } else if (id == 0x02) {
                c.send(0x03, new Buf()); // Login Acknowledged: configuration starts
                login = false;
            } else {
                c.close();
                throw new IOException("login refused: packet " + id);
            }
        }
        says.send(c);
        while (true) {
            Buf p = c.readPacket();
            if (c.answerConfiguration(p.readVarInt(), p)) {
                c.older = Dialect.ofTheBots();
                return c;
            }
        }
    }

    /**
     * Answers one packet of the configuration phase (protocol 774) as a vanilla client does; true once it ended and
     * play starts.
     */
    public boolean answerConfiguration(int packet, Buf p) throws IOException {
        // The first packet each way, for cookies, came with 1.20.5.
        int cookies = BOTS < OlderClient.PROTOCOL_1_20_6 ? 0 : 1;
        int id = packet + 1 - cookies;
        if (id == 0x03) {
            send(0x02 + cookies, new Buf()); // Finish Configuration
            return true;
        } else if (id == 0x04) {
            send(0x03 + cookies, new Buf().writeLong(p.readLong())); // Keep Alive
        } else if (id == 0x05) {
            send(0x04 + cookies, new Buf().writeInt(p.readInt())); // Ping
        } else if (id == 0x0E) {
            send(0x07, new Buf().writeVarInt(0)); // Known Packs: none
        } else if (id == 0x02) {
            throw fault("disconnected in configuration: " + letters(p));
        } else if (id > 0x13) {
            throw fault("a packet of another phase in configuration: " + packet + " " + letters(p));
        }
        return false;
    }

    /** Closes the connection as a client does that cannot go on, and keeps why: the reader sees only the end of it. */
    private IOException fault(String why) {
        fault = why;
        close();
        return new IOException(why);
    }

    /** What can be read of a packet, for a test's report. */
    private static String letters(Buf p) {
        StringBuilder s = new StringBuilder();
        for (int left = Math.min(p.readable(), 200); left > 0; left--) {
            int c = p.readByte();
            s.append(c >= ' ' && c < 0x7F ? (char) c : '.');
        }
        return s.toString();
    }

    /** Reads play packets on a new daemon thread until the connection closes. */
    public void startReading(String threadName, Listener listener) {
        try {
            socket.setSoTimeout(0);
        } catch (IOException ignored) {
            // still blocking reads
        }
        reader = new Thread(() -> {
            String reason = "connection closed";
            try {
                while (!closed) {
                    Buf p = readPacket();
                    int id = p.readVarInt();
                    if (older != null) {
                        id = older.id(id);
                        p = id == -1 ? p : older.read(id, p);
                    }
                    if (older != null && id == Dialect.LOGIN) {
                        synchronized (out) {
                            older.joined(this::write);
                            out.flush();
                        }
                    }
                    if (id != -1) {
                        listener.onPacket(id, p);
                    }
                    if (in.available() == 0) {
                        listener.onReadDrained();
                    }
                }
            } catch (EOFException e) {
                reason = "server closed the connection";
            } catch (Exception e) {
                if (!closed) {
                    reason = e.toString();
                    e.printStackTrace(System.out);
                    close(); // as a client does whose packet cannot be read
                }
            }
            closed = true;
            listener.onClosed(fault != null ? fault : reason);
        }, threadName);
        reader.setDaemon(true);
        reader.start();
    }

    private Buf readPacket() throws IOException {
        int length = readVarInt();
        byte[] frame = new byte[length];
        in.readFully(frame);
        if (threshold < 0) {
            return Buf.wrap(frame, 0, length);
        }
        Buf f = Buf.wrap(frame, 0, length);
        int dataLength = f.readVarInt();
        if (dataLength == 0) {
            return Buf.wrap(frame, f.readerIndex(), length - f.readerIndex());
        }
        byte[] raw = new byte[dataLength];
        synchronized (inflater) {
            inflater.reset();
            inflater.setInput(frame, f.readerIndex(), length - f.readerIndex());
            try {
                int n = 0;
                while (n < dataLength) {
                    int r = inflater.inflate(raw, n, dataLength - n);
                    if (r == 0 && (inflater.finished() || inflater.needsInput())) {
                        break;
                    }
                    n += r;
                }
                if (n != dataLength) {
                    throw new IOException("bad compressed packet: " + n + " != " + dataLength);
                }
            } catch (DataFormatException e) {
                throw new IOException(e);
            }
        }
        return Buf.wrap(raw, 0, dataLength);
    }

    private int readVarInt() throws IOException {
        int value = 0;
        int shift = 0;
        while (true) {
            int b = in.readByte();
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
            if (shift > 35) {
                throw new IOException("VarInt too big");
            }
        }
    }

    public void gate(Gate module) {
        gate = module;
    }

    /** Sends one packet and flushes it. */
    public void send(int id, Buf payload) throws IOException {
        Gate module = gate;
        if (module == null || !module.takes(id, payload)) {
            pass(id, payload);
        }
    }

    /** {@link #send} past the {@link Gate}. */
    public void pass(int id, Buf payload) throws IOException {
        synchronized (out) {
            if (older != null) {
                older.write(id, payload, this::write);
            } else {
                write(id, payload);
            }
            out.flush();
        }
    }

    /** Sends packets back to back, flushed once (a burst). Each entry: id, then payload. */
    public void sendBurst(int[] ids, Buf[] payloads, int count) throws IOException {
        synchronized (out) {
            for (int i = 0; i < count; i++) {
                write(ids[i], payloads[i]);
                out.flush();
            }
        }
    }

    /** The bytes of one packet on this connection, to send many times with {@link #sendFrame}. */
    public byte[] frame(int id, Buf payload) {
        synchronized (out) {
            Buf frame = encode(id, payload);
            return frame.toArray();
        }
    }

    /** Sends a frame made with {@link #frame} {@code count} times. */
    public void sendFrame(byte[] frame, int count) throws IOException {
        synchronized (out) {
            for (int i = 0; i < count; i++) {
                out.write(frame);
            }
            out.flush();
        }
    }

    private void write(int id, Buf payload) throws IOException {
        Buf frame = encode(id, payload);
        out.write(frame.array(), 0, frame.readable());
    }

    private Buf encode(int id, Buf payload) {
        Buf packet = new Buf(payload.readable() + 5);
        packet.writeVarInt(id);
        packet.writeBytes(payload.array(), payload.readerIndex(), payload.readable());
        Buf frame = new Buf(packet.readable() + 10);
        if (threshold < 0) {
            frame.writeVarInt(packet.readable());
            frame.writeBytes(packet.array(), 0, packet.readable());
        } else if (packet.readable() < threshold) {
            Buf body = new Buf(packet.readable() + 1);
            body.writeVarInt(0);
            body.writeBytes(packet.array(), 0, packet.readable());
            frame.writeVarInt(body.readable());
            frame.writeBytes(body.array(), 0, body.readable());
        } else {
            byte[] compressed = new byte[packet.readable() + 64];
            deflater.reset();
            deflater.setInput(packet.array(), 0, packet.readable());
            deflater.finish();
            int n = deflater.deflate(compressed);
            Buf body = new Buf(n + 5);
            body.writeVarInt(packet.readable());
            body.writeBytes(compressed, 0, n);
            frame.writeVarInt(body.readable());
            frame.writeBytes(body.array(), 0, body.readable());
        }
        return frame;
    }

    @Override
    public void close() {
        closed = true;
        try {
            socket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
    }
}
