package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/**
 * A minimal 1.21.11 client: joins, answers teleports, keep-alives, pings and chunk batches as vanilla does, and walks
 * in a small circle on the flat world, with a pause now and then in which it sends nothing but {@code CLIENT_TICK_END}.
 * Its ticks are as long as the server's {@code /tick} makes them. From {@link #fight} on it hits the nearest player as
 * vanilla does ({@link #click}), and sneaks now and then. It has no physics: only for what does not judge movement
 * ({@code LiveModernServerTest}). Packet ids are protocol 774's.
 */
public final class ModernClient implements Connection.Listener {

    private static final int S_BUNDLE_DELIMITER = 0x00;
    private static final int S_ADD_ENTITY = 0x01;
    private static final int S_CHUNK_BATCH_FINISHED = 0x0B;
    private static final int S_DISCONNECT = 0x20;
    private static final int S_ENTITY_POSITION_SYNC = 0x23;
    private static final int S_KEEP_ALIVE = 0x2B;
    private static final int S_LOGIN = 0x30;
    private static final int S_MOVE_ENTITY_POS = 0x33;
    private static final int S_MOVE_ENTITY_POS_ROT = 0x34;
    private static final int S_PING = 0x3B;
    private static final int S_POSITION = 0x46;
    private static final int S_REMOVE_ENTITIES = 0x4B;
    private static final int S_SET_ENTITY_DATA = 0x61;
    private static final int S_START_CONFIGURATION = 0x74;
    private static final int S_TICKING_STATE = 0x7D;
    private static final int S_UPDATE_ATTRIBUTES = 0x81;
    private static final int C_TELEPORT_CONFIRM = 0x00;
    private static final int C_CHUNK_BATCH_RECEIVED = 0x0A;
    private static final int C_TICK_END = 0x0C;
    private static final int C_CONFIGURATION_ACKNOWLEDGED = 0x0F;
    private static final int C_INTERACT = 0x19;
    private static final int C_KEEP_ALIVE = 0x1B;
    private static final int C_POSITION = 0x1D;
    private static final int C_POSITION_LOOK = 0x1E;
    private static final int C_LOOK = 0x1F;
    private static final int C_PLAYER_INPUT = 0x2A;
    private static final int C_PLAYER_LOADED = 0x2B;
    private static final int C_PONG = 0x2C;
    private static final int C_SWING = 0x3C;

    /** {@code BuiltInRegistries.ENTITY_TYPE} and {@code ATTRIBUTE} ids. */
    private static final int PLAYER_TYPE = 155;
    private static final int ATTRIBUTE_ENTITY_RANGE = 10;
    private static final int ATTRIBUTE_SCALE = 25;
    /** {@code Input}: the sneak key. */
    private static final int SHIFT = 32;
    /** How much farther than the server allows {@link Cheat#REACH} hits, and how far {@link Cheat#HITBOX} grows boxes. */
    private static final double CHEAT_REACH = 1.2D;
    private static final double CHEAT_BOX = 0.3D;

    private static final long CONFIGURATION_DELAY_MS = 300L;
    private static final long TICK_NANOS = 50_000_000L;

    /** A cheat, from {@link #cheat} on; also a player name in the live test (16 characters at most). */
    public enum Cheat {
        NONE, TIMER_FAST, TIMER_SLOW, DROPS_PINGS, IGNORES_TP, REACH, HITBOX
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

    /** Packets between two bundle delimiters: handled together, so no tick sees half of them. Null outside a bundle. */
    private List<Object[]> bundle;
    private final Map<Integer, ModernPlayer> players = new HashMap<>();
    private final Random random;
    private int selfId;
    private volatile boolean fighting;
    private double range = 3.0D;
    private float scale = 1.0F;
    private float nextScale = 1.0F;
    private boolean sneaking;
    private float yaw;
    private float pitch;
    private float sentYaw;
    private float sentPitch;
    private int nextClick;
    private volatile int hits;
    private volatile int farHits;

    /** Joins; the walk starts at the server's first teleport. */
    public ModernClient(String host, int port, String name) throws IOException {
        this.name = name;
        random = new Random(name.hashCode());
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

    /** From now on (or no longer) it clicks at the nearest player and sneaks now and then. */
    public void fight(boolean on) {
        fighting = on;
    }

    /** Attack packets sent so far, and those of them from farther than 3 blocks. */
    public int hits() {
        return hits;
    }

    public int farHits() {
        return farHits;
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
        if (!configuring && id == S_BUNDLE_DELIMITER) {
            List<Object[]> packets = bundle;
            bundle = packets == null ? new ArrayList<>() : null;
            if (packets != null) {
                for (Object[] p : packets) {
                    handle((Integer) p[0], (Buf) p[1]);
                }
            }
        } else if (bundle != null) {
            bundle.add(new Object[]{id, in});
        } else {
            handle(id, in);
        }
    }

    private void handle(int id, Buf in) {
        try {
            if (configuring) {
                if (connection.answerConfiguration(id, in)) {
                    configuring = false;
                    configurations++;
                }
            } else if (id == S_START_CONFIGURATION) {
                configuring = true;
                at = null;
                players.clear();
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
                yaw = pitch = sentYaw = sentPitch = 0F;
                at = to;
                position = to;
            } else if (id == S_DISCONNECT) {
                closed = "kicked";
            } else {
                entity(id, in);
            }
        } catch (IOException | InterruptedException e) {
            onClosed(e.toString());
        }
    }

    /** What the client knows of itself and of other players. */
    private void entity(int id, Buf in) {
        if (id == S_LOGIN) {
            selfId = in.readInt();
            range = 3.0D;
            scale = nextScale = 1.0F;
        } else if (id == S_ADD_ENTITY) {
            int entity = in.readVarInt();
            in.readUuid();
            if (in.readVarInt() == PLAYER_TYPE) {
                players.put(entity, new ModernPlayer(in.readDouble(), in.readDouble(), in.readDouble()));
            }
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                players.remove(in.readVarInt());
            }
        } else if (id == S_UPDATE_ATTRIBUTES) {
            attributes(in.readVarInt(), in);
        } else if (id == S_MOVE_ENTITY_POS || id == S_MOVE_ENTITY_POS_ROT || id == S_ENTITY_POSITION_SYNC
                || id == S_SET_ENTITY_DATA) {
            ModernPlayer p = players.get(in.readVarInt());
            if (p == null) {
                return;
            }
            if (id == S_ENTITY_POSITION_SYNC) {
                p.view.sync(in.readDouble(), in.readDouble(), in.readDouble());
            } else if (id == S_SET_ENTITY_DATA) {
                p.data(in);
            } else {
                p.view.delta(in.readShort(), in.readShort(), in.readShort());
            }
        }
    }

    private void attributes(int entity, Buf in) {
        for (int n = in.readVarInt(); n > 0; n--) {
            int attribute = in.readVarInt();
            double value = in.readDouble();
            // The fighters have no modifiers (survival, bare hands); only their number and layout matter.
            for (int m = in.readVarInt(); m > 0; m--) {
                in.readString();
                in.readDouble();
                in.readVarInt();
            }
            if (attribute == ATTRIBUTE_ENTITY_RANGE && entity == selfId) {
                range = value;
            } else if (attribute == ATTRIBUTE_SCALE && entity == selfId) {
                nextScale = (float) value;
            } else if (attribute == ATTRIBUTE_SCALE && players.containsKey(entity)) {
                players.get(entity).scale(value);
            }
        }
    }

    /**
     * {@code Minecraft.tick}: the mouse has turned the view, {@code GameRenderer.pick} looks along it from the last tick's
     * eye at the players as they are shown, and {@code startAttack} hits what it found before anything moves.
     */
    private void click(int tick) throws IOException {
        if (!fighting || tick < nextClick) {
            return;
        }
        double eye = position[1] + (sneaking ? 1.27F : 1.62F) * scale;
        int target = -1;
        double nearest = Double.POSITIVE_INFINITY;
        for (Map.Entry<Integer, ModernPlayer> e : players.entrySet()) {
            double d = Math.hypot(e.getValue().view.x - position[0], e.getValue().view.z - position[2]);
            if (d < nearest) {
                nearest = d;
                target = e.getKey();
            }
        }
        if (target == -1) {
            return;
        }
        nextClick = tick + 3 + random.nextInt(8);
        Aabb box = players.get(target).box();
        double x = box.minX + random.nextDouble() * (box.maxX - box.minX) - position[0];
        double y = box.minY + random.nextDouble() * (box.maxY - box.minY) - eye;
        double z = box.minZ + random.nextDouble() * (box.maxZ - box.minZ) - position[2];
        double length = Math.hypot(x, z);
        yaw = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D);
        if (cheat == Cheat.HITBOX) {
            // Past the box's side by a part of what the cheat adds to it.
            yaw += (float) Math.toDegrees(Math.atan2(box.maxX - box.minX + CHEAT_BOX * 0.5D, length));
        }
        pitch = (float) -Math.toDegrees(Math.atan2(y, length));
        Vec3 look = LookVector.variant(Protocols.lookFormula(Connection.PROTOCOL_1_21_11), 0, yaw, pitch, new Vec3());
        double grow = cheat == Cheat.HITBOX ? CHEAT_BOX : 0.0D;
        Aabb picked = new Aabb().set(box.minX - grow, box.minY - grow, box.minZ - grow, box.maxX + grow, box.maxY + grow,
                box.maxZ + grow);
        double distance = Intersections.rayEntryDistance(position[0], eye, position[2], look.x, look.y, look.z, picked);
        if (distance < range + (cheat == Cheat.REACH ? CHEAT_REACH : 0.0D)) {
            connection.send(C_INTERACT, new Buf().writeVarInt(target).writeVarInt(1).writeBoolean(sneaking));
            hits++;
            if (distance > 3.0D) {
                farHits++;
            }
        }
        connection.send(C_SWING, new Buf().writeVarInt(0));
    }

    /** {@code LocalPlayer.tick}: the keys go out when they change, before the position. */
    private void sneak(int tick) throws IOException {
        boolean key = fighting && tick % 60 >= 40;
        if (key != sneaking) {
            sneaking = key;
            connection.send(C_PLAYER_INPUT, new Buf().writeByte(key ? SHIFT : 0));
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
                        click(t);
                        for (ModernPlayer p : players.values()) {
                            p.tick();
                        }
                        scale = nextScale;
                        sneak(t);
                        if (t % 200 < 150) {
                            // A fighter runs, 0.2 blocks a tick.
                            double a = fighting ? t / 5.0 : t / 20.0;
                            position = new double[]{c[0] + Math.sin(a), c[1], c[2] + Math.cos(a) - 1};
                            if (!fighting) {
                                yaw = t % 360;
                                pitch = 0F;
                            }
                            still = 20;
                        } else {
                            still++;
                        }
                        still = sendPosition(still);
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

    /**
     * {@code LocalPlayer.sendPosition}: the position when it changed or after 20 ticks without one, the rotation when it
     * changed. Returns the ticks since the last position.
     */
    private int sendPosition(int still) throws IOException {
        boolean turned = yaw != sentYaw || pitch != sentPitch;
        if (still >= 20) {
            connection.send(turned ? C_POSITION_LOOK : C_POSITION, (turned ? feet(position).writeFloat(yaw).writeFloat(pitch)
                    : feet(position)).writeByte(1));
        } else if (turned) {
            connection.send(C_LOOK, new Buf().writeFloat(yaw).writeFloat(pitch).writeByte(1));
        }
        sentYaw = yaw;
        sentPitch = pitch;
        return still >= 20 ? 0 : still;
    }

    private static Buf feet(double[] p) {
        return new Buf().writeDouble(p[0]).writeDouble(p[1]).writeDouble(p[2]);
    }
}
