package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.ClientSays;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * A minimal 1.21.11 client: joins, answers teleports, keep-alives, pings and chunk batches as vanilla does, and walks
 * in a small circle on the flat world, with a pause now and then in which it sends nothing but {@code CLIENT_TICK_END}.
 * Its ticks are as long as the server's {@code /tick} makes them. From {@link #fight} on it follows a named player with
 * the mouse and clicks as a hand does ({@link ModernHand}, {@link #click}), and sneaks now and then; {@link #startWork}
 * makes it build. It has no physics: only for what does not judge movement ({@code LiveModernServerTest}). Packet ids are
 * protocol 774's.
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
    private static final int S_MOVE_ENTITY_ROT = 0x36;
    private static final int S_PING = 0x3B;
    private static final int S_LOOK_AT = 0x45;
    private static final int S_POSITION = 0x46;
    private static final int S_ROTATION = 0x47;
    private static final int S_REMOVE_ENTITIES = 0x4B;
    private static final int S_SET_ENTITY_DATA = 0x61;
    private static final int S_SET_PASSENGERS = 0x69;
    private static final int S_START_CONFIGURATION = 0x74;
    private static final int S_TICKING_STATE = 0x7D;
    private static final int S_UPDATE_ATTRIBUTES = 0x81;
    static final int C_TELEPORT_CONFIRM = 0x00;
    private static final int C_CHUNK_BATCH_RECEIVED = 0x0A;
    static final int C_TICK_END = 0x0C;
    private static final int C_CONFIGURATION_ACKNOWLEDGED = 0x0F;
    private static final int C_CONTAINER_CLICK = 0x11;
    private static final int C_CONTAINER_CLOSE = 0x12;
    static final int C_INTERACT = 0x19;
    static final int C_KEEP_ALIVE = 0x1B;
    static final int C_POSITION = 0x1D;
    static final int C_POSITION_LOOK = 0x1E;
    static final int C_LOOK = 0x1F;
    static final int C_ON_GROUND = 0x20;
    private static final int C_PLAYER_ACTION = 0x28;
    private static final int C_PLAYER_COMMAND = 0x29;
    private static final int C_PLAYER_INPUT = 0x2A;
    private static final int C_PLAYER_LOADED = 0x2B;
    static final int C_PONG = 0x2C;
    private static final int C_SET_CARRIED_ITEM = 0x34;
    private static final int C_SWING = 0x3C;
    private static final int C_USE_ITEM_ON = 0x3F;
    private static final int C_USE_ITEM = 0x40;

    /** {@code BuiltInRegistries.ENTITY_TYPE} and {@code ATTRIBUTE} ids. */
    private static final int PLAYER_TYPE = 155;
    private static final int ATTRIBUTE_ENTITY_RANGE = 10;
    private static final int ATTRIBUTE_SCALE = 25;
    /** {@code Input}: the sneak key. */
    private static final int SHIFT = 32;
    /** {@code ServerboundPlayerActionPacket.Action}. */
    private static final int DIG_START = 0;
    private static final int DIG_ABORT = 1;
    private static final int RELEASE_USE_ITEM = 5;
    private static final int SWAP_HANDS = 6;
    /** {@code ServerboundPlayerCommandPacket.Action}. */
    private static final int START_SPRINTING = 1;
    private static final int STOP_SPRINTING = 2;
    private static final int UP = 1;
    /** How much farther than the server allows {@link Cheat#REACH} hits, and how far {@link Cheat#HITBOX} grows boxes. */
    private static final double CHEAT_REACH = 1.2D;
    private static final double CHEAT_BOX = 0.3D;
    /** Half a player's width. */
    private static final double SIDE = 0.3D;
    /** {@code LocalPlayer.sendPosition}: a shorter move is not sent. */
    private static final double MOVED_SQUARED = Protocols.movementThresholdSquared(Connection.BOTS);
    /** How often {@link Cheat#SNAP} looks at its target, in ticks. */
    private static final int SNAP_TICKS = 6;

    private static final long CONFIGURATION_DELAY_MS = 300L;
    private static final long TICK_NANOS = 50_000_000L;
    /** Between two frames (about 200 a second). */
    private static final long FRAME_MS = 5L;

    /** A cheat, from {@link #cheat} on; also a player name in the live test (16 characters at most). */
    public enum Cheat {
        NONE, TIMER_FAST, TIMER_SLOW, DROPS_PINGS, IGNORES_TP, REACH, HITBOX,
        /** An aura that never swings. */
        NO_SWING,
        /** An aura that hits everyone near it in one tick. */
        MULTI,
        /** An aura that looks at its target only for the tick of its hit, and back. */
        SNAP,
        /** An autoclicker: one click in every tick, aimed by hand. */
        CLICKER,
        /** Clicks the middle of a block's top wherever it looks, as a surround or an AutoCrystal without rotations. */
        PLACER
    }

    /** What a client does in place of the walk, and the packets it reads for it. All on the client's thread. */
    public interface Script {
        /** A play packet, from its first byte; right before the client handles it. */
        void packet(int id, Buf in);

        /** The clicks of a tick, before its position goes out. */
        void tick(int tick, Connection out) throws IOException;

        /** Where it looks after the tick, {@code now} being where the mouse of a fight left it. */
        float yaw(int tick, float now);

        /** Asked right after {@link #yaw}. */
        default float pitch(int tick, float now) {
            return now;
        }

        /** What a module sends after the tick's movement and before its end, where the game itself sends nothing. */
        default void afterMovement() throws IOException {
        }

        /** The player's move of the tick, after the clicks: null if it stands still. */
        default Move move(int tick) throws IOException {
            return null;
        }

        /** The server turned the head. */
        default void turned(float yaw, float pitch) {
        }

        /** The server put the player there. */
        default void placed(double x, double y, double z) {
        }

        /** The server's pose for the player ({@code Pose} id). */
        default void told(int pose) {
        }

        /** The height of its eye now. */
        default double eye() {
            return 1.62F;
        }

        /** Held shift in the move of the tick. */
        default boolean sneaks() {
            return false;
        }

        /** The keys of the tick's move ({@code Input}'s flags). */
        default int heldKeys() {
            return sneaks() ? SHIFT : 0;
        }

        /** Sprints after the move of the tick. */
        default boolean sprints() {
            return false;
        }

        /** Another player or a mob as it is shown, before the move of the tick. */
        default void beside(Aabb box, boolean player) {
        }

        /** A boat, which stands in the way of the move of the tick. */
        default void stands(Aabb box) {
        }

        /** The same once it has ticked, after the player: from there it pushes it. */
        default void pushes(Aabb box) {
        }

        /** In a fight, before the clicks of a tick: where it sees the other player. */
        default void sees(double x, double y, double z) {
        }

        /** The yaw that the mouse of a fight turns on from: another than {@code sent}, if a module sent that. */
        default float camera(float sent) {
            return sent;
        }

        /** How often it clicks in this tick of a fight, looking there; {@code clicks}: the hand of the others. */
        default int clicks(int clicks, float yaw, float pitch) {
            return clicks;
        }

        /**
         * A click in a fight, along the look: the other player is {@code distance} away, farther than its reach if the
         * crosshair is not on it. True if the click hits it.
         */
        default boolean hits(double x, double y, double z, Vec3 look, double distance, double reach) {
            return distance <= reach;
        }

        /** Another player's box comes before the other player's along the look: true if the click hits that one, as the game's. */
        default boolean hitsFirst() {
            return true;
        }
    }

    /** Where a move ended. */
    public static final class Move {
        final double[] feet;
        final boolean onGround;
        /** {@code horizontalCollision}. */
        final boolean wall;

        public Move(double x, double y, double z, boolean onGround, boolean wall) {
            feet = new double[] {x, y, z};
            this.onGround = onGround;
            this.wall = wall;
        }
    }

    public final String name;
    /** Null: it walks. */
    private final Script script;
    private final Connection connection;
    private final Thread ticks;
    private volatile String closed;
    private volatile int pings;
    private volatile int sentTicks;
    private volatile int teleports;
    private volatile int rotations;
    private volatile int configurations;
    private volatile Cheat cheat = Cheat.NONE;
    private volatile long tickNanos = TICK_NANOS;
    /**
     * What came to keep the connection before the world did, for a client without a configuration phase: while the server
     * is in its own, ViaVersion loses some of the answers, and over one that is missing Paper throws the client out. In
     * the game it takes them all.
     */
    private List<Buf> early = Connection.BOTS < Connection.PROTOCOL_1_20_2 ? new ArrayList<>() : null;
    /** In the configuration phase again: the server's packets are its packets, and the walk pauses. */
    private volatile boolean configuring;
    private volatile LineModule line;
    /** The last teleport (feet); the circle goes round it. */
    private volatile double[] at;
    /** Where the client stands. */
    private double[] position = new double[3];
    private int dropped;

    /** Read but not handled: that waits for the next frame ({@link #frames}). */
    private final Queue<Object[]> received = new ConcurrentLinkedQueue<>();
    /** Packets between two bundle delimiters: handled together, so no tick sees half of them. Null outside a bundle. */
    private List<Object[]> bundle;
    private final Map<Integer, ModernPlayer> players = new HashMap<>();
    /** Everything else, and what of it lives. */
    private final Map<Integer, ModernPlayer> strangers = new HashMap<>();
    private final Map<Integer, ModernPlayer> mobs = new HashMap<>();
    private final ModernHand hand;
    private int selfId;
    /** {@link #fight}: the nearest cow, and after some seconds the one that is nearest then. */
    public static final String COWS = "cows";
    private static final int HUNT_TICKS = 200;
    private volatile boolean hunts;
    private int prey = -1;
    /** The player it fights, or null. */
    private volatile UUID opponent;
    private double range = 3.0D;
    private float scale = 1.0F;
    private float nextScale = 1.0F;
    private boolean sneaking;
    /** {@code LocalPlayer.lastSentInput} and {@code wasSprinting}. */
    private int sentKeys;
    private boolean sentSprint;
    private float yaw;
    private float pitch;
    private float sentYaw;
    private float sentPitch;
    /** {@code LocalPlayer.xLast}, {@code yLast} and {@code zLast}: the last position a tick sent. */
    private double[] sentPosition = new double[3];
    /** Ticks since then. */
    private int positionReminder;
    private int sentFlags;
    /** The tick {@link #work} started in, -1 when it is not at it. */
    private volatile int working = -1;
    private int sequence;
    /** This tick's view was turned to a block, or stays where it is: the mouse does not turn it. */
    private boolean aimed;
    /** Where on the block the look of {@link #aim} ends. */
    private final float[] cursor = new float[3];
    private volatile int hits;
    private volatile int farHits;

    /** Joins; the walk starts at the server's first teleport. */
    public ModernClient(String host, int port, String name) throws IOException {
        this(host, port, name, null);
    }

    /** Stands where it was teleported to and does what {@code script} does. */
    public ModernClient(String host, int port, String name, Script script) throws IOException {
        this(host, port, name, script, ClientSays.VANILLA);
    }

    /** As above; {@code says}: what it tells the server of itself. */
    public ModernClient(String host, int port, String name, Script script, ClientSays says) throws IOException {
        this.name = name;
        this.script = script;
        hand = new ModernHand(new Random(name.hashCode()));
        connection = login(host, port, name, says);
        connection.startReading(name + "-read", this);
        ticks = new Thread(this::frames, name + "-ticks");
        ticks.setDaemon(true);
        ticks.start();
    }

    /** Logs in, once more where the server at times never reads what a client sends right after its Login Success. */
    private static Connection login(String host, int port, String name, ClientSays says) throws IOException {
        try {
            return Connection.loginModern(host, port, name, uuid(name), says);
        } catch (SocketTimeoutException e) {
            if (!ModernServer.chosen().losesLogins()) {
                throw e;
            }
            System.out.println(name + " logs in again: the server did not read its first login");
            return Connection.loginModern(host, port, name, uuid(name), says);
        }
    }

    private static UUID uuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** The server's pings answered so far. */
    public int pings() {
        return pings;
    }

    /** The server's teleports answered so far. */
    public int teleports() {
        return teleports;
    }

    /** The server's rotations answered so far. */
    public int rotations() {
        return rotations;
    }

    /** How often the server sent this client back to the configuration phase and out of it again. */
    public int configurations() {
        return configurations;
    }

    public void cheat(Cheat cheat) {
        this.cheat = cheat;
    }

    /** From now on it fights the player of that name, or {@link #COWS} (null: nobody), and sneaks now and then. */
    public void fight(String name) {
        hunts = COWS.equals(name);
        opponent = name == null ? null : uuid(name);
    }

    /** Its game and its connection have this between them from now on. */
    public void line(LineModule module) {
        module.on(connection);
        connection.gate(module);
        line = module;
    }

    /** Runs {@link #work} once, from the next tick on. */
    public void startWork() {
        working = Integer.MAX_VALUE;
    }

    public boolean working() {
        return working != -1;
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
    public void onPacket(int id, Buf in) {
        if (id == S_KEEP_ALIVE && !configuring) {
            // On the network thread, whatever the game does (ClientCommonPacketListenerImpl.handleKeepAlive).
            try {
                keepAlive(in);
            } catch (IOException e) {
                onClosed(e.toString());
            }
            return;
        }
        received.add(new Object[]{id, in});
    }

    private synchronized void keepAlive(Buf in) throws IOException {
        if (early != null) {
            early.add(in);
            return;
        }
        connection.send(C_KEEP_ALIVE, new Buf().writeLong(in.readLong()));
    }

    /** The world came: {@link #early}. */
    private synchronized void joined() throws IOException {
        List<Buf> kept = early;
        early = null;
        if (kept != null && !ModernServer.chosen().forgetsKeepAlives()) {
            for (Buf in : kept) {
                keepAlive(in);
            }
        }
    }

    private void receive(int id, Buf in) {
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
                return;
            }
            if (script != null) {
                script.packet(id, Buf.wrap(in.array(), in.readerIndex(), in.readable()));
            }
            if (id == S_LOGIN) {
                joined();
            }
            if (id == S_START_CONFIGURATION) {
                configuring = true;
                at = null;
                players.clear();
                strangers.clear();
                mobs.clear();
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
                keepAlive(in); // came as the configuration ended
            } else if (id == S_CHUNK_BATCH_FINISHED) {
                connection.send(C_CHUNK_BATCH_RECEIVED, new Buf().writeFloat(20F));
            } else if (id == S_POSITION && cheat != Cheat.IGNORES_TP) {
                int teleport = in.readVarInt();
                double[] to = {in.readDouble(), in.readDouble(), in.readDouble()};
                in.skip(3 * 8); // the motion it sets
                float toYaw = in.readFloat();
                float toPitch = in.readFloat();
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
                turn((relative & 8) != 0 ? yaw + toYaw : toYaw, (relative & 16) != 0 ? pitch + toPitch : toPitch);
                // handleMovePlayer: the position right after the confirmation, not on the ground.
                connection.send(C_POSITION_LOOK, feet(to).writeFloat(yaw).writeFloat(pitch).writeByte(0));
                at = to;
                position = to;
                if (script != null) {
                    script.placed(to[0], to[1], to[2]);
                }
            } else if (id == S_ROTATION) {
                float toYaw = in.readFloat();
                boolean relativeYaw = in.readBoolean();
                float toPitch = in.readFloat();
                turn(relativeYaw ? yaw + toYaw : toYaw, in.readBoolean() ? pitch + toPitch : toPitch);
                // handleRotatePlayer: answered at once, not on the ground.
                connection.send(C_LOOK, new Buf().writeFloat(yaw).writeFloat(pitch).writeByte(0));
                rotations++;
            } else if (id == S_LOOK_AT) {
                // LocalPlayer.lookAt from the eyes; no answer.
                boolean eyes = in.readVarInt() == 1;
                double x = in.readDouble() - position[0];
                double y = in.readDouble() - position[1] - (eyes ? eye() : 0.0D);
                double z = in.readDouble() - position[2];
                turn((float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D),
                        (float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z))));
            } else if (id == S_DISCONNECT) {
                closed = "kicked";
            } else {
                entity(id, in);
            }
        } catch (IOException | InterruptedException e) {
            onClosed(e.toString());
        }
    }

    private void turn(float toYaw, float toPitch) {
        yaw = toYaw;
        pitch = Math.max(-90.0F, Math.min(90.0F, toPitch));
        if (script != null) {
            script.turned(yaw, pitch);
        }
    }

    /** What the client knows of itself and of other players. */
    private void entity(int id, Buf in) {
        if (id == S_LOGIN) {
            selfId = in.readInt();
            range = 3.0D;
            scale = nextScale = 1.0F;
            // A new LocalPlayer, which has sent nothing.
            sentPosition = new double[3];
            sentYaw = 0.0F;
            sentPitch = 0.0F;
            positionReminder = 0;
            sentFlags = 0;
            sentKeys = 0;
            sentSprint = false;
        } else if (id == S_ADD_ENTITY) {
            int entity = in.readVarInt();
            UUID uuid = in.readUuid();
            if (in.readVarInt() == PLAYER_TYPE) {
                players.put(entity, new ModernPlayer(uuid, in.readDouble(), in.readDouble(), in.readDouble()));
            } else {
                ModernPlayer other = ModernPlayer.other(uuid, in.readDouble(), in.readDouble(), in.readDouble());
                strangers.put(entity, other);
                if (other.boat()) {
                    mobs.put(entity, other);
                }
            }
        } else if (id == S_REMOVE_ENTITIES) {
            for (int n = in.readVarInt(); n > 0; n--) {
                int entity = in.readVarInt();
                players.remove(entity);
                ModernPlayer gone = strangers.remove(entity);
                if (gone != null) {
                    gone.carries(Collections.emptyList());
                }
                mobs.remove(entity);
            }
        } else if (id == S_SET_PASSENGERS) {
            ModernPlayer vehicle = strangers.get(in.readVarInt());
            List<ModernPlayer> riders = new ArrayList<>();
            for (int n = in.readVarInt(); n > 0; n--) {
                riders.add(strangers.get(in.readVarInt()));
            }
            riders.removeIf(Objects::isNull);
            if (vehicle != null) {
                vehicle.carries(riders);
            }
        } else if (id == S_UPDATE_ATTRIBUTES) {
            int entity = in.readVarInt();
            if (strangers.containsKey(entity)) {
                mobs.put(entity, strangers.get(entity)); // only what lives has some
            }
            attributes(entity, in);
        } else if (id == S_MOVE_ENTITY_POS || id == S_MOVE_ENTITY_POS_ROT || id == S_ENTITY_POSITION_SYNC
                || id == S_MOVE_ENTITY_ROT || id == S_SET_ENTITY_DATA) {
            int entity = in.readVarInt();
            ModernPlayer p = players.containsKey(entity) ? players.get(entity) : strangers.get(entity);
            if (p == null) {
                int pose = script != null && entity == selfId && id == S_SET_ENTITY_DATA ? ModernPlayer.pose(in) : -1;
                if (pose != -1) {
                    script.told(pose);
                }
                return;
            }
            if (id == S_ENTITY_POSITION_SYNC) {
                p.view.sync(in.readDouble(), in.readDouble(), in.readDouble());
            } else if (id == S_SET_ENTITY_DATA) {
                if (players.containsKey(entity)) {
                    p.data(in);
                }
            } else if (id == S_MOVE_ENTITY_ROT) {
                p.view.rotation(); // starts its interpolation again, from where it is shown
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
        int target = target(tick);
        if (target == -1) {
            hand.reset();
            return;
        }
        ModernPlayer player = foes().get(target);
        Aabb box = player.box();
        if (cheat == Cheat.SNAP) {
            snap(tick, target, box);
            return;
        }
        if (script != null) {
            script.sees(player.view.x, player.view.y, player.view.z);
            yaw = script.camera(yaw);
        }
        hand.yaw = yaw;
        hand.pitch = pitch;
        hand.follow(position[0], position[1] + eye(), position[2], player.view.x, player.view.y, player.view.z,
                box.maxY - box.minY, cheat == Cheat.HITBOX ? SIDE + CHEAT_BOX * 0.5D : 0.0D);
        yaw = hand.yaw;
        pitch = hand.pitch;
        int clicks = script == null ? hand.clicks() : script.clicks(hand.clicks(), yaw, pitch);
        if (cheat == Cheat.CLICKER) {
            clicks = 1;
        }
        for (int i = 0; i < clicks; i++) {
            if (cheat == Cheat.MULTI) {
                for (Map.Entry<Integer, ModernPlayer> e : players.entrySet()) {
                    if (nearest(e.getValue().box()) <= range) {
                        attack(e.getKey());
                        swing(0);
                    }
                }
                continue;
            }
            double distance = distance(box);
            if (script == null ? distance <= range + (cheat == Cheat.REACH ? CHEAT_REACH : 0.0D)
                    : script.hits(position[0], position[1] + eye(), position[2], look(), distance, range)) {
                int first = cheat != Cheat.NONE ? target : first(target, distance);
                attack(first == target || script == null || script.hitsFirst() ? first : target);
                if (distance > 3.0D) {
                    farHits++;
                }
                if (cheat == Cheat.NO_SWING) {
                    continue;
                }
            } else if (cheat == Cheat.NO_SWING) {
                continue;
            }
            swing(0);
        }
    }

    private Map<Integer, ModernPlayer> foes() {
        return hunts ? mobs : players;
    }

    /** Whom it fights, or -1 if it is not shown any. */
    private int target(int tick) {
        if (hunts && mobs.containsKey(prey) && tick % HUNT_TICKS != 0) {
            return prey;
        }
        int target = -1;
        double nearest = Double.POSITIVE_INFINITY;
        for (Map.Entry<Integer, ModernPlayer> e : foes().entrySet()) {
            double far = hunts ? nearest(e.getValue().box()) : e.getValue().uuid.equals(opponent) ? 0.0D : nearest;
            if (far < nearest) {
                target = e.getKey();
                nearest = far;
            }
        }
        prey = target;
        return target;
    }

    /** {@code GameRenderer.pick}: who comes first along the look, {@code target} being {@code distance} away. */
    private int first(int target, double distance) {
        int first = target;
        for (Map.Entry<Integer, ModernPlayer> e : foes().entrySet()) {
            double d = e.getKey() == target ? distance : distance(e.getValue().box());
            if (d < distance) {
                distance = d;
                first = e.getKey();
            }
        }
        return first;
    }

    /** {@link Cheat#SNAP}: straight at its target for the tick of a hit, 60 degrees beside it in all others. */
    private void snap(int tick, int target, Aabb box) throws IOException {
        double x = (box.minX + box.maxX) / 2.0D - position[0];
        double y = (box.minY + box.maxY) / 2.0D - position[1] - eye();
        double z = (box.minZ + box.maxZ) / 2.0D - position[2];
        float at = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D);
        if (tick % SNAP_TICKS != 0) {
            turn(at - 60.0F, 5.0F);
            return;
        }
        turn(at, (float) -Math.toDegrees(Math.atan2(y, Math.hypot(x, z))));
        if (distance(box) <= range) {
            attack(target);
            swing(0);
        }
    }

    private double eye() {
        return script != null ? script.eye() : (sneaking ? 1.27F : 1.62F) * scale;
    }

    private Vec3 look() {
        return LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, yaw, pitch, new Vec3());
    }

    /** How many blocks along the look the box begins, grown for {@link Cheat#HITBOX}. */
    private double distance(Aabb box) {
        double grow = cheat == Cheat.HITBOX ? CHEAT_BOX : 0.0D;
        Vec3 look = look();
        Aabb picked = new Aabb().set(box.minX - grow, box.minY - grow, box.minZ - grow, box.maxX + grow, box.maxY + grow,
                box.maxZ + grow);
        return look.length() * Intersections.rayEntryDistance(position[0], position[1] + eye(), position[2], look.x,
                look.y, look.z, picked);
    }

    /** From the eye to the nearest point of the box. */
    private double nearest(Aabb box) {
        double y = position[1] + eye();
        double dx = position[0] - Math.max(box.minX, Math.min(box.maxX, position[0]));
        double dy = y - Math.max(box.minY, Math.min(box.maxY, y));
        double dz = position[2] - Math.max(box.minZ, Math.min(box.maxZ, position[2]));
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private void attack(int entity) throws IOException {
        connection.send(C_INTERACT, new Buf().writeVarInt(entity).writeVarInt(1).writeBoolean(sneaking));
        hits++;
    }

    /**
     * A player with obsidian, a sword and a bow in the first three hotbar slots, end crystals in the off hand and arrows:
     * places the obsidian, puts a crystal on it with the sword in hand (every hand and use the client tries before that),
     * swaps the hands and back, digs at the obsidian, draws the bow, and clicks in the inventory. Three blocks east of
     * the last teleport, on the ground of a flat world.
     */
    private void work(int tick, double[] c) throws IOException {
        if (cheat == Cheat.PLACER && tick % 10 == 0) {
            useOn(0, (int) Math.floor(c[0]) + 2, (int) Math.floor(c[1]) - 1, (int) Math.floor(c[2]), 0.5F, 1.0F, 0.5F);
            swing(0);
        }
        if (working == -1 || working == Integer.MAX_VALUE && position[0] - c[0] < 0.4D) {
            return; // its reach is 4.5 blocks, and the circle takes it a block to either side
        }
        if (working == Integer.MAX_VALUE) {
            working = tick;
        }
        int x = (int) Math.floor(c[0]) + 3;
        int y = (int) Math.floor(c[1]);
        int z = (int) Math.floor(c[2]) - 1;
        int step = tick - working;
        if (step == 0) {
            useOn(0, x, y - 1, z);
            swing(0);
        } else if (step == 5) {
            hold(1);
        } else if (step == 10) {
            useOn(0, x, y, z);
            use(0);
            useOn(1, x, y, z);
            swing(1);
        } else if (step == 15 || step == 20) {
            action(SWAP_HANDS, 0, 0, 0, 0);
        } else if (step == 25) {
            aim(x, y, z);
            action(DIG_START, x, y, z, UP);
            swing(0);
        } else if (step > 25 && step < 30) {
            swing(0);
        } else if (step == 30) {
            action(DIG_ABORT, x, y, z, 0);
        } else if (step == 35) {
            hold(2);
        } else if (step == 40) {
            use(0);
        } else if (step == 55) {
            action(RELEASE_USE_ITEM, 0, 0, 0, 0);
        } else if (step == 60) {
            // Window 0, no state id, the sword's slot, the left button, PICKUP; nothing changed, nothing carried.
            aimed = true;
            connection.send(C_CONTAINER_CLICK, new Buf().writeVarInt(0).writeVarInt(0).writeShort(37).writeByte(0)
                    .writeVarInt(0).writeVarInt(0).writeBoolean(false));
        } else if (step > 60 && step < 65) {
            aimed = true; // the mouse is on the inventory
        } else if (step == 65) {
            connection.send(C_CONTAINER_CLOSE, new Buf().writeVarInt(0));
            working = -1;
        }
    }

    private void hold(int slot) throws IOException {
        connection.send(C_SET_CARRIED_ITEM, new Buf().writeShort(slot));
    }

    private void swing(int hand) throws IOException {
        connection.send(C_SWING, new Buf().writeVarInt(hand));
    }

    private void use(int hand) throws IOException {
        aimed = true; // the tick ends with the look of the use
        connection.send(C_USE_ITEM, new Buf().writeVarInt(hand).writeVarInt(++sequence).writeFloat(yaw).writeFloat(pitch));
    }

    /** Turns to a spot near the middle of the block's top; the pick follows the look to it. */
    private void aim(int x, int y, int z) {
        double dx = x + 0.53D - position[0];
        double dy = y + 1.0D - position[1] - eye();
        double dz = z + 0.53D - position[2];
        yaw = (float) -Math.toDegrees(Math.atan2(dx, dz));
        pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        Vec3 look = LookVector.variant(Protocols.lookFormula(Connection.BOTS), 0, yaw, pitch, new Vec3());
        double t = dy / look.y;
        cursor[0] = (float) (position[0] + look.x * t - x);
        cursor[1] = (float) (position[1] + eye() + look.y * t - y);
        cursor[2] = (float) (position[2] + look.z * t - z);
        aimed = true;
    }

    /** The main hand turns to the block's top; the off hand's click is on the same point. */
    private void useOn(int hand, int x, int y, int z) throws IOException {
        if (hand == 0) {
            aim(x, y, z);
        }
        useOn(hand, x, y, z, cursor[0], cursor[1], cursor[2]);
    }

    private void useOn(int hand, int x, int y, int z, float atX, float atY, float atZ) throws IOException {
        connection.send(C_USE_ITEM_ON, new Buf().writeVarInt(hand).writePosition14(x, y, z).writeVarInt(UP)
                .writeFloat(atX).writeFloat(atY).writeFloat(atZ).writeBoolean(false).writeBoolean(false)
                .writeVarInt(++sequence));
    }

    private void action(int action, int x, int y, int z, int face) throws IOException {
        connection.send(C_PLAYER_ACTION, new Buf().writeVarInt(action).writePosition14(x, y, z).writeByte(face)
                .writeVarInt(action == DIG_START ? ++sequence : 0));
    }

    /** {@code LocalPlayer.tick}: the keys go out when they change, before the position. */
    private void keys(int keys) throws IOException {
        sneaking = (keys & SHIFT) != 0;
        if (keys != sentKeys) {
            sentKeys = keys;
            connection.send(C_PLAYER_INPUT, new Buf().writeByte(keys));
        }
    }

    /** {@code sendIsSprintingIfNeeded}, after the keys. */
    private void sprint(boolean now) throws IOException {
        if (now != sentSprint) {
            sentSprint = now;
            connection.send(C_PLAYER_COMMAND, new Buf().writeVarInt(selfId)
                    .writeVarInt(now ? START_SPRINTING : STOP_SPRINTING).writeVarInt(0));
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

    /**
     * {@code Minecraft.runTick}: how many ticks the time since the last frame makes ({@code DeltaTracker.Timer.advanceTime}),
     * then the packets that came meanwhile, then the ticks, at most 10; the rest are lost.
     */
    private void frames() {
        long last = System.nanoTime();
        double due = 0.0D;
        int tick = 0;
        try {
            while (closed == null) {
                LineModule module = line;
                boolean reads = module == null || module.frame();
                double speed = cheat == Cheat.TIMER_FAST ? 1.1D : cheat == Cheat.TIMER_SLOW ? 0.8D : 1.0D;
                long now = System.nanoTime();
                due += (now - last) * speed / tickNanos;
                last = now;
                int run = (int) due;
                due -= run;
                run = module == null ? run : module.ticks(run);
                for (Object[] p = reads ? received.peek() : null; p != null; p = received.peek()) {
                    if (module != null && !module.reads((Integer) p[0], (Buf) p[1], selfId)) {
                        break;
                    }
                    received.poll();
                    receive((Integer) p[0], (Buf) p[1]);
                }
                for (int i = 0; i < Math.min(10, run); i++) {
                    tick(tick++);
                }
                Thread.sleep(FRAME_MS);
            }
        } catch (IOException | InterruptedException e) {
            // disconnected
        } catch (RuntimeException e) {
            onClosed(e.toString()); // the script's mistake: the test names it
            throw e;
        }
    }

    private void tick(int t) throws IOException {
        double[] c = at;
        if (c == null) {
            return;
        }
        click(t);
        work(t, c);
        for (ModernPlayer p : players.values()) {
            ticks(p, true);
        }
        for (ModernPlayer p : mobs.values()) {
            if (!p.rides()) {
                ticks(p, false);
                p.riders().forEach(r -> ticks(r, false)); // from the last tick's seat (ClientLevel.tickPassenger)
                p.seats();
            }
        }
        scale = nextScale;
        if (script == null) {
            keys(opponent != null && t % 60 >= 40 ? SHIFT : 0);
        }
        if (script != null) {
            script.tick(t, connection);
            Move move = script.move(t);
            keys(script.heldKeys());
            sprint(script.sprints());
            position = c;
            yaw = script.yaw(t, yaw);
            pitch = script.pitch(t, pitch);
            if (move != null) {
                position = move.feet;
                sendPosition((move.onGround ? 1 : 0) | (move.wall ? 2 : 0));
                connection.send(C_TICK_END, new Buf());
                sentTicks++;
                return;
            }
        } else if (t % 200 < 150) {
            // A fighter runs, 0.2 blocks a tick, and stands 50 of 200 ticks.
            boolean fighting = opponent != null;
            double a = fighting ? t / 5.0 : t / 20.0;
            position = new double[]{c[0] + Math.sin(a), c[1], c[2] + Math.cos(a) - 1};
            if (!fighting && !aimed) {
                yaw += hand.wander();
            }
        }
        aimed = false;
        sendPosition(1);
        if (script != null) {
            script.afterMovement();
        }
        connection.send(C_TICK_END, new Buf());
        sentTicks++;
    }

    private void ticks(ModernPlayer other, boolean player) {
        if (script != null) {
            script.beside(other.box(), player);
            if (other.boat()) {
                script.stands(other.box());
            }
        }
        other.tick();
        if (script != null) {
            script.pushes(other.pushing());
        }
    }

    /**
     * {@code LocalPlayer.sendPosition}: the position when it is farther than that from the last one a tick sent (the
     * answer to a teleport is none of those) or after 20 ticks without one, the rotation when it changed.
     *
     * @param flags 1 on the ground, 2 against a wall
     */
    private void sendPosition(int flags) throws IOException {
        double dx = position[0] - sentPosition[0];
        double dy = position[1] - sentPosition[1];
        double dz = position[2] - sentPosition[2];
        boolean moved = ++positionReminder >= 20 || dx * dx + dy * dy + dz * dz > MOVED_SQUARED;
        boolean turned = yaw != sentYaw || pitch != sentPitch;
        if (moved) {
            connection.send(turned ? C_POSITION_LOOK : C_POSITION, (turned ? feet(position).writeFloat(yaw).writeFloat(pitch)
                    : feet(position)).writeByte(flags));
            sentPosition = position;
            positionReminder = 0;
        } else if (turned) {
            connection.send(C_LOOK, new Buf().writeFloat(yaw).writeFloat(pitch).writeByte(flags));
        } else if (flags != sentFlags) {
            connection.send(C_ON_GROUND, new Buf().writeByte(flags));
        }
        sentFlags = flags;
        sentYaw = yaw;
        sentPitch = pitch;
    }

    private static Buf feet(double[] p) {
        return new Buf().writeDouble(p[0]).writeDouble(p[1]).writeDouble(p[2]);
    }
}
