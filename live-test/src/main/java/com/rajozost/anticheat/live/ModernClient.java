package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * A minimal 1.21.11 client: joins, answers teleports, keep-alives, pings and chunk batches as vanilla does, and walks
 * in a small circle on the flat world, with a pause now and then in which it sends nothing but {@code CLIENT_TICK_END}.
 * Its ticks are as long as the server's {@code /tick} makes them. It has no physics: only for what does not judge
 * movement ({@code LiveModernServerTest}). Packet ids are protocol 774's.
 */
public final class ModernClient implements Connection.Listener {

    private static final int S_CHUNK_BATCH_FINISHED = 0x0B;
    private static final int S_DISCONNECT = 0x20;
    private static final int S_KEEP_ALIVE = 0x2B;
    private static final int S_PING = 0x3B;
    private static final int S_POSITION = 0x46;
    private static final int S_START_CONFIGURATION = 0x74;
    private static final int S_TICKING_STATE = 0x7D;
    private static final int C_TELEPORT_CONFIRM = 0x00;
    private static final int C_CHUNK_BATCH_RECEIVED = 0x0A;
    private static final int C_TICK_END = 0x0C;
    private static final int C_CONFIGURATION_ACKNOWLEDGED = 0x0F;
    private static final int C_KEEP_ALIVE = 0x1B;
    private static final int C_POSITION = 0x1D;
    private static final int C_POSITION_LOOK = 0x1E;
    private static final int C_PLAYER_LOADED = 0x2B;
    private static final int C_PONG = 0x2C;

    private static final long CONFIGURATION_DELAY_MS = 300L;
    private static final long TICK_NANOS = 50_000_000L;

    /** A cheat, from {@link #cheat} on; also a player name in the live test (16 characters at most). */
    public enum Cheat {
        NONE, TIMER_FAST, TIMER_SLOW, DROPS_PINGS, IGNORES_TP
    }

    public final String name;
    private final Connection connection;
    private final Thread ticks;
    private volatile String closed;
    private volatile int pings;
    private volatile int sentTicks;
    private volatile int teleports;
    private volatile int configurations;
    private volatile Cheat cheat = Cheat.NONE;
    private volatile long tickNanos = TICK_NANOS;
    /** In the configuration phase again: the server's packets are its packets, and the walk pauses. */
    private boolean configuring;
    /** The last teleport (feet); the circle goes round it. */
    private volatile double[] at;
    /** Where the client stands. */
    private double[] position = new double[3];
    private int dropped;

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

    /** The server's teleports answered so far. */
    public int teleports() {
        return teleports;
    }

    /** How often the server sent this client back to the configuration phase and out of it again. */
    public int configurations() {
        return configurations;
    }

    public void cheat(Cheat cheat) {
        this.cheat = cheat;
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
    public synchronized void onPacket(int id, Buf in) {
        try {
            if (configuring) {
                if (connection.answerConfiguration(id, in)) {
                    configuring = false;
                    configurations++;
                }
            } else if (id == S_START_CONFIGURATION) {
                configuring = true;
                at = null;
                // A round trip of a real player: what the server writes meanwhile is read in the configuration phase.
                Thread.sleep(CONFIGURATION_DELAY_MS);
                connection.send(C_CONFIGURATION_ACKNOWLEDGED, new Buf());
            } else if (id == S_PING) {
                if (cheat == Cheat.DROPS_PINGS && ++dropped % 20 == 0) {
                    return;
                }
                connection.send(C_PONG, new Buf().writeInt(in.readInt()));
                pings++;
            } else if (id == S_TICKING_STATE) {
                // Minecraft.getTickTargetMillis: a frozen game does not slow the client.
                float rate = in.readFloat();
                boolean frozen = in.readBoolean();
                tickNanos = frozen ? TICK_NANOS : Math.max(TICK_NANOS, (long) (1e9 / rate));
            } else if (id == S_KEEP_ALIVE) {
                connection.send(C_KEEP_ALIVE, new Buf().writeLong(in.readLong()));
            } else if (id == S_CHUNK_BATCH_FINISHED) {
                connection.send(C_CHUNK_BATCH_RECEIVED, new Buf().writeFloat(20F));
            } else if (id == S_POSITION && cheat != Cheat.IGNORES_TP) {
                int teleport = in.readVarInt();
                double[] to = {in.readDouble(), in.readDouble(), in.readDouble()};
                in.skip(3 * 8 + 2 * 4); // the motion and the rotation it sets
                int relative = in.readInt();
                for (int i = 0; i < 3; i++) {
                    if ((relative & 1 << i) != 0) {
                        to[i] += position[i];
                    }
                }
                connection.send(C_TELEPORT_CONFIRM, new Buf().writeVarInt(teleport));
                if (at == null) {
                    connection.send(C_PLAYER_LOADED, new Buf());
                }
                teleports++;
                // handleMovePlayer: the position right after the confirmation, not on the ground.
                connection.send(C_POSITION_LOOK, new Buf().writeDouble(to[0]).writeDouble(to[1]).writeDouble(to[2])
                        .writeFloat(0F).writeFloat(0F).writeByte(0));
                at = to;
                position = to;
            } else if (id == S_DISCONNECT) {
                closed = "kicked";
            }
        } catch (IOException | InterruptedException e) {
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
        int still = 0;
        try {
            for (int t = 0; closed == null; t++) {
                synchronized (this) {
                    double[] c = at;
                    if (c != null) {
                        if (t % 200 < 150) {
                            double a = t / 20.0;
                            position = new double[]{c[0] + Math.sin(a), c[1], c[2] + Math.cos(a) - 1};
                            connection.send(C_POSITION_LOOK, feet(position).writeFloat(t % 360).writeFloat(0F).writeByte(1));
                            still = 0;
                        } else if (++still >= 20) {
                            // LocalPlayer.sendPosition: the position again after 20 ticks without one.
                            connection.send(C_POSITION, feet(position).writeByte(1));
                            still = 0;
                        }
                        connection.send(C_TICK_END, new Buf());
                        sentTicks++;
                    }
                }
                double speed = cheat == Cheat.TIMER_FAST ? 1.1D : cheat == Cheat.TIMER_SLOW ? 0.8D : 1.0D;
                next += (long) (tickNanos / speed);
                long wait = next - System.nanoTime();
                if (wait > 0) {
                    Thread.sleep(wait / 1_000_000L, (int) (wait % 1_000_000L));
                } else if (-wait > 10 * tickNanos) {
                    // Minecraft.runTick: at most 10 ticks in one frame, the rest are lost.
                    next = System.nanoTime() - 10 * tickNanos;
                }
            }
        } catch (IOException | InterruptedException e) {
            // disconnected
        }
    }

    private static Buf feet(double[] p) {
        return new Buf().writeDouble(p[0]).writeDouble(p[1]).writeDouble(p[2]);
    }
}
