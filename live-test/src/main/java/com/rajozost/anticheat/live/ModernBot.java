package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;
import com.rajozost.anticheat.live.net.Connection;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A bot that joins as a 1.12.2, 1.16.5, 1.20.1 or 1.21.4 client (through ViaVersion on the server): its own handshake, login and
 * (1.21.4) configuration phase, its own packet ids and layouts, and its release's client rules where they differ from
 * 1.8.9 ({@code docs/CLIENT-1.9.md}, {@link Protocols}): the movement packet only when something changed (1.21.4: and
 * a tick end packet every tick), a position at least every 20 ticks, the move threshold, the motion cutoff 0.003, the
 * attack before its swing, the sprint hit only with a charged attack, the pick without the 0.1 border and with the
 * current yaw (1.13+ look formula for 1.21.4), the teleport confirmed before its answer, transactions as pings
 * (1.17+), the input packet (1.21.2+) and the chunk batch acknowledgement (1.20.2+).
 *
 * <p>The game logic is {@link Bot}'s: packets are read into the 1.8 layout the bot handles, and the bot's 1.8 packets
 * are written in this release's layout. Chunks and block changes are read by {@link ModernChunks} (1.13+ states
 * through the release's block table).
 */
public final class ModernBot extends Bot {

    public static final int V1_12_2 = 340;
    public static final int V1_16_5 = 754;
    public static final int V1_20_1 = 763;
    public static final int V1_21_4 = 769;

    // Clientbound packets, by meaning: ids per release (ViaVersion's ClientboundPackets1_12_1, 1_16_2, 1_19_4 (1.20
    // and 1.20.1 changed none), 1_21_2 (1.21.4 changed none)); -1: the release has no such packet.
    private static final int KEEP_ALIVE = 0;
    private static final int DISCONNECT = 1;
    private static final int LOGIN = 2;
    private static final int POSITION = 3;
    private static final int TRANSACTION = 4; // 1.17+: ping
    private static final int ADD_PLAYER = 5; // 1.20.2+: add entity
    private static final int MOVE_POS = 6;
    private static final int MOVE_POS_ROT = 7;
    private static final int MOVE_ROT = 8;
    private static final int TELEPORT_ENTITY = 9;
    private static final int POSITION_SYNC = 10;
    private static final int REMOVE_ENTITIES = 11;
    private static final int MOTION = 12;
    private static final int HEALTH = 13;
    private static final int HELD = 14;
    private static final int ATTRIBUTES = 15;
    private static final int ENTITY_DATA = 16;
    private static final int CHUNK = 17;
    private static final int BLOCK = 18;
    private static final int MULTI_BLOCK = 19;
    private static final int BATCH_FINISHED = 20;
    private static final int RESPAWN = 21;
    private static final int ADD_MOB = 22; // 1.19+: add entity
    private static final int WINDOW_OPEN = 23;
    private static final int WINDOW_CLOSE = 24;
    private static final int WINDOW_CONTENT = 25;
    private static final int WINDOW_SLOT = 26;
    private static final int[][] IN = {
        // 1.12.2
        {0x1F, 0x1A, 0x23, 0x2F, 0x11, 0x05, 0x26, 0x27, 0x28, 0x4C, -1, 0x32, 0x3E, 0x41, 0x3A, 0x4E, 0x3C, 0x20,
            0x0B, 0x10, -1, 0x35, 0x03, 0x13, 0x12, 0x14, 0x16},
        // 1.16.5
        {31, 25, 36, 52, 17, 4, 39, 40, 41, 86, -1, 54, 70, 73, 63, 88, 68, 32, 11, 59, -1, 57, 2, 45, 18, 19, 21},
        // 1.20.1
        {35, 26, 40, 60, 50, 3, 43, 44, 45, 104, -1, 62, 84, 87, 77, 106, 82, 36, 10, 67, -1, 65, 1, 48, 17, 18, 20},
        // 1.21.4
        {39, 29, 44, 66, 55, 1, 47, 48, 50, 119, 32, 71, 95, 98, 99, 124, 93, 40, 9, 78, 12, 76, -1, 53, 18, 19, 21},
    };

    // Serverbound, by meaning (ServerboundPackets1_12_1, 1_16_2, 1_19_4, 1_21_4).
    private static final int S_TELEPORT = 0;
    private static final int S_CLIENT_COMMAND = 1;
    private static final int S_SETTINGS = 2;
    private static final int S_TRANSACTION = 3; // 1.17+: pong
    private static final int S_CLOSE = 4;
    private static final int S_PAYLOAD = 5;
    private static final int S_INTERACT = 6;
    private static final int S_KEEP_ALIVE = 7;
    private static final int S_POS = 8;
    private static final int S_POS_ROT = 9;
    private static final int S_ROT = 10;
    private static final int S_STATUS = 11;
    private static final int S_ACTION = 12;
    private static final int S_COMMAND = 13;
    private static final int S_HELD = 14;
    private static final int S_SWING = 15;
    private static final int S_USE_ON = 16;
    private static final int S_USE = 17;
    private static final int S_TICK_END = 18;
    private static final int S_INPUT = 19;
    private static final int S_LOADED = 20;
    private static final int S_BATCH = 21;
    private static final int S_CLICK = 22;
    private static final int[][] OUT = {
        {0x00, 0x03, 0x04, 0x05, 0x08, 0x09, 0x0A, 0x0B, 0x0D, 0x0E, 0x0F, 0x0C, 0x14, 0x15, 0x1A, 0x1D, 0x1F, 0x20,
            -1, -1, -1, -1, 0x07},
        {0, 4, 5, 7, 10, 11, 14, 16, 18, 19, 20, 21, 27, 28, 37, 44, 46, 47, -1, -1, -1, -1, 9},
        {0, 7, 8, 32, 12, 13, 16, 18, 20, 21, 22, 23, 29, 30, 40, 47, 49, 50, -1, -1, -1, -1, 11},
        {0, 10, 12, 43, 17, 20, 24, 26, 28, 29, 30, 31, 39, 40, 51, 58, 60, 61, 11, 41, 42, 9, 16},
    };

    public final int protocol;
    private final int[] in;
    private final int[] out;
    private final boolean v21;
    /** 1.17+: the 1.8 server's transactions arrive as pings. */
    private final boolean pongs;
    /** 1.14+: the block position layout. */
    private final boolean pos14;
    /** 1.19+: block actions carry a prediction sequence number. */
    private final boolean sequences;
    private int sequence;
    final ModernChunks chunks;
    private final ModernWindows windows;
    /** The mobs it was told of, by entity id: the 1.8 type. Network thread. */
    private final Map<Integer, Integer> mobs = new java.util.HashMap<>();
    /** Types of entities it does not know, for whoever adds one to the arenas. */
    public final java.util.Set<Integer> unknownTypes = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** Ping ids (1.17+) by the transaction action the bot was handed for them. */
    private final Map<Short, Integer> pings = new ConcurrentHashMap<>();
    private short nextPing;
    /** Teleport ids in arrival order, confirmed as the bot answers each teleport. */
    private final java.util.concurrent.ConcurrentLinkedQueue<Integer> teleportIds =
            new java.util.concurrent.ConcurrentLinkedQueue<>();
    /** 1.21.4: the entity type of a player, once one is seen. Network thread. */
    private int playerType = -1;
    private boolean loadedSent;
    private int chunkBatches;
    // LocalPlayer.sendPosition state
    private double lastX = Double.NaN;
    private double lastY;
    private double lastZ;
    private float lastYaw;
    private float lastPitch;
    private boolean lastGround;
    private boolean lastCollision;
    private int positionReminder;
    private int lastInput;
    /** Attribute registry ids seen in 1.21.4 attribute updates, with their base values (for the report). */
    public final Map<Integer, Double> attributeBases = new ConcurrentHashMap<>();

    public ModernBot(String name, long seed, Script script, int protocol) {
        super(name, seed, script);
        int r = protocol == V1_12_2 ? 0 : protocol == V1_16_5 ? 1 : protocol == V1_20_1 ? 2 : protocol == V1_21_4 ? 3
                : -1;
        if (r < 0) {
            throw new IllegalArgumentException("protocol " + protocol);
        }
        this.protocol = protocol;
        in = IN[r];
        out = OUT[r];
        v21 = protocol == V1_21_4;
        pongs = protocol >= Protocols.V1_17;
        pos14 = protocol >= Protocols.V1_14;
        sequences = protocol >= 759;
        chunks = new ModernChunks(protocol);
        windows = new ModernWindows(protocol);
        tickBeforeSpawn = false;
        skipUnloaded = protocol < Protocols.V1_16_4 || Protocols.worldLoadTicks(protocol) > 0;
        sinksUnloaded = protocol < Protocols.V1_16_4;
        worldLoadTicks = Protocols.worldLoadTicks(protocol);
        pickBorder = Protocols.pickBorder(protocol);
        pickCurrentYaw = !Protocols.picksWithHeadYaw(protocol);
        lookFormula = Protocols.lookFormula(protocol);
        swingAfterAttack = Protocols.swingsAfterAttack(protocol);
        sneakEye = (float) Protocols.sneakEyeHeight(protocol);
        world.protocol = protocol; // PlayerPhysics plays the release's movement code
    }

    /** The release's name. */
    public String release() {
        return protocol == V1_12_2 ? "1.12.2" : protocol == V1_16_5 ? "1.16.5" : protocol == V1_20_1 ? "1.20.1"
                : "1.21.4";
    }

    @Override
    protected Connection open(String host, int port) throws IOException {
        return Connection.login(host, port, name, protocol);
    }

    private int meaning(int id) {
        for (int i = 0; i < in.length; i++) {
            if (in[i] == id) {
                return i;
            }
        }
        return -1;
    }

    /** The text of a disconnect packet: a chat component, as JSON or (1.20.3+) as NBT, of which the letters are kept. */
    private static String readable(Buf b) {
        StringBuilder text = new StringBuilder();
        while (b.readable() > 0 && text.length() < 300) {
            int c = b.readUnsignedByte();
            text.append(c >= 32 && c < 127 ? (char) c : ' ');
        }
        return text.toString().trim();
    }

    // ---- inbound: the release's packets into the 1.8 layout ------------------------------------------------------

    @Override
    protected void receive(int id, Buf b) {
        switch (meaning(id)) {
            case KEEP_ALIVE: // answered on the network thread
                sendRaw(out[S_KEEP_ALIVE], new Buf().writeLong(b.readLong()));
                break;
            case DISCONNECT:
                disconnectReason = "kicked (" + release() + "): " + readable(b);
                break;
            case LOGIN:
                login(b);
                break;
            case POSITION:
                if (v21) {
                    position21(b);
                } else {
                    double x = b.readDouble();
                    double y = b.readDouble();
                    double z = b.readDouble();
                    float yw = b.readFloat();
                    float pt = b.readFloat();
                    int flags = b.readByte();
                    teleportIds.add(b.readVarInt());
                    deliver(0x08, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yw)
                            .writeFloat(pt).writeByte(flags));
                }
                break;
            case TRANSACTION:
                if (pongs) {
                    int pid = b.readInt();
                    short action = nextPing++;
                    pings.put(action, pid);
                    deliver(0x32, new Buf().writeByte(0).writeShort(action).writeBoolean(false));
                } else {
                    deliver(0x32, b); // the 1.8 layout
                }
                break;
            case ADD_PLAYER: {
                int eid = b.readVarInt();
                UUID uuid = b.readUuid();
                // The first player it sees has an offline UUID (version 3) and tells the type of the others.
                int type = v21 ? b.readVarInt() : 0;
                if (v21 && uuid.version() == 3) {
                    playerType = type;
                }
                double x = b.readDouble();
                double y = b.readDouble();
                double z = b.readDouble();
                if (!v21 || type == playerType) {
                    spawn(eid, uuid, x, y, z);
                } else {
                    spawnMob(eid, type, x, y, z);
                }
                break;
            }
            case ADD_MOB: {
                int eid = b.readVarInt();
                b.readUuid();
                int type = spawnMob(eid, b.readVarInt(), b.readDouble(), b.readDouble(), b.readDouble());
                if (protocol == V1_12_2 && type >= 0) {
                    b.skip(3 + 6); // rotation, motion
                    deliver(0x1C, ModernMobs.metadata(protocol, type, b, new Buf().writeVarInt(eid)));
                }
                break;
            }
            case WINDOW_OPEN:
                deliver(0x2D, windows.open(b));
                break;
            case WINDOW_CLOSE:
                deliver(0x2E, windows.close(b));
                break;
            case WINDOW_CONTENT:
                deliverIfAny(0x30, windows.content(b));
                break;
            case WINDOW_SLOT:
                deliverIfAny(0x2F, windows.slot(b));
                break;
            case MOVE_POS:
                relMove(0x15, b);
                break;
            case MOVE_POS_ROT:
                relMove(0x17, b);
                break;
            case MOVE_ROT:
                deliver(0x16, new Buf().writeVarInt(b.readVarInt()));
                break;
            case TELEPORT_ENTITY:
            case POSITION_SYNC: {
                int eid = b.readVarInt();
                teleportEntity(eid, b.readDouble(), b.readDouble(), b.readDouble());
                break;
            }
            case REMOVE_ENTITIES:
                deliver(0x13, b);
                break;
            case MOTION:
                deliver(0x12, b);
                break;
            case HEALTH:
                deliver(0x06, new Buf().writeFloat(b.readFloat()).writeVarInt(b.readVarInt()));
                break;
            case HELD:
                deliver(0x09, new Buf().writeByte(v21 ? b.readVarInt() : b.readByte()));
                break;
            case ATTRIBUTES:
                if (v21) {
                    attributes21(b);
                } else {
                    attributes(b);
                }
                break;
            case ENTITY_DATA:
                metadata(b);
                break;
            case CHUNK:
            case BLOCK:
            case MULTI_BLOCK:
                // Decoded on the client thread, in order with the rest (ClientLevel is the main thread's).
                deliver(0x100 + meaning(id), b);
                break;
            case BATCH_FINISHED:
                deliver(0x101, new Buf());
                break;
            case RESPAWN:
                deliver(0x07, new Buf());
                break;
            default:
                break;
        }
    }

    private void login(Buf b) {
        int eid = b.readInt();
        int mode;
        if (protocol == V1_12_2) {
            mode = b.readUnsignedByte();
        } else if (!v21) {
            b.readBoolean(); // hardcore
            mode = b.readUnsignedByte();
        } else {
            b.readBoolean(); // hardcore
            int dims = b.readVarInt();
            for (int i = 0; i < dims; i++) {
                b.readString();
            }
            b.readVarInt(); // max players
            b.readVarInt(); // view distance
            b.readVarInt(); // simulation distance
            b.readBoolean();
            b.readBoolean();
            b.readBoolean();
            b.readVarInt(); // dimension type
            b.readString(); // dimension name
            b.readLong(); // hashed seed
            mode = b.readUnsignedByte();
        }
        deliver(0x01, new Buf().writeInt(eid).writeByte(mode));
    }

    /** 1.21.2+ Synchronize Player Position: teleport id, position, motion, rotation, relative flags (int). */
    private void position21(Buf b) {
        int tid = b.readVarInt();
        double x = b.readDouble();
        double y = b.readDouble();
        double z = b.readDouble();
        double mx = b.readDouble();
        double my = b.readDouble();
        double mz = b.readDouble();
        float yw = b.readFloat();
        float pt = b.readFloat();
        int flags = b.readInt();
        // The translator sends no motion, relative on exactly the relative axes: an absolute one ends at 0 as in 1.8,
        // which is what the 1.8 layout plays (PositionMoveRotation.calculateAbsolute). Only the teleport it adds after
        // each respawn (position 0 0 0 relative, yaw -180) stops the motion on relative axes too.
        int stopped = flags & 7 & ~(flags >> 5);
        if (mx != 0.0D || my != 0.0D || mz != 0.0D || (flags >> 5 & 7 & ~flags) != 0) {
            throw new IllegalStateException("teleport with motion " + mx + " " + my + " " + mz + ", flags " + flags);
        }
        teleportIds.add(tid);
        if (stopped != 0) {
            deliver(0x102, new Buf().writeByte(stopped));
        }
        deliver(0x08, new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yw).writeFloat(pt)
                .writeByte(flags & 0x1F));
    }

    private void spawn(int eid, UUID uuid, double x, double y, double z) {
        deliver(0x0C, new Buf().writeVarInt(eid).writeUuid(uuid).writeInt(fixed(x)).writeInt(fixed(y))
                .writeInt(fixed(z)));
    }

    /** A mob the bots know, as 1.8 spawns it (it does not move by its motion); its 1.8 type or -1. */
    private int spawnMob(int eid, int type, double x, double y, double z) {
        int type18 = ModernMobs.type18(protocol, type);
        if (type18 < 0) {
            unknownTypes.add(type);
            return -1;
        }
        mobs.put(eid, type18);
        deliver(0x0F, new Buf().writeVarInt(eid).writeByte(type18).writeInt(fixed(x)).writeInt(fixed(y)).writeInt(fixed(z))
                .writeByte(0).writeByte(0).writeByte(0).writeShort(0).writeShort(0).writeShort(0).writeByte(0x7F));
        return type18;
    }

    private void deliverIfAny(int id, Buf b) {
        if (b != null) {
            deliver(id, b);
        }
    }

    private void teleportEntity(int eid, double x, double y, double z) {
        deliver(0x18, new Buf().writeVarInt(eid).writeInt(fixed(x)).writeInt(fixed(y)).writeInt(fixed(z)));
    }

    /** 1.9+ moves are in 1/4096; the 1.8 server's are 1/32, so ViaVersion's are whole multiples of 128. */
    private void relMove(int id18, Buf in) {
        int eid = in.readVarInt();
        int dx = Math.round(in.readShort() / 128.0F);
        int dy = Math.round(in.readShort() / 128.0F);
        int dz = Math.round(in.readShort() / 128.0F);
        Buf out = new Buf().writeVarInt(eid).writeByte(dx).writeByte(dy).writeByte(dz);
        if (id18 == 0x17) {
            out.writeByte(in.readByte()).writeByte(in.readByte());
        }
        deliver(id18, out.writeBoolean(in.readBoolean()));
    }

    private static int fixed(double v) {
        return (int) Math.floor(v * 32.0D + 0.5D);
    }

    /**
     * Entity Properties of 1.12-1.20.1 (keys {@code generic.movementSpeed}, 1.16+ {@code minecraft:generic.movement_speed};
     * 1.20.1: a VarInt count), written into the 1.8 layout with only the movement speed; the attack speed is kept.
     */
    private void attributes(Buf in) {
        int eid = in.readVarInt();
        int n = protocol >= V1_20_1 ? in.readVarInt() : in.readInt();
        Buf body = new Buf();
        int count = 0;
        for (int i = 0; i < n; i++) {
            String key = in.readString();
            double base = in.readDouble();
            int mods = in.readVarInt();
            boolean speed = key.endsWith("movementSpeed") || key.endsWith("movement_speed");
            if (eid == entityId && (key.endsWith("attackSpeed") || key.endsWith("attack_speed"))) {
                attackSpeed = base;
            }
            if (speed) {
                body.writeString("generic.movementSpeed").writeDouble(base).writeVarInt(mods);
                body.writeBytes(in.array(), in.readerIndex(), mods * 25);
                count++;
            }
            in.skip(mods * 25);
        }
        Buf out18 = new Buf().writeVarInt(eid).writeInt(count);
        out18.writeBytes(body.array(), 0, body.readable());
        deliver(0x20, out18);
    }

    /**
     * 1.21.4 Update Attributes: registry ids and resource-location modifier ids. The movement speed is the attribute
     * with a player's base 0.1, the attack speed the one {@link #ATTACK_SPEED_ID} names; the sprint modifier is
     * {@code minecraft:sprinting}, which ViaVersion sends without the namespace. Written into the 1.8 layout for the bot.
     */
    private void attributes21(Buf in) {
        int eid = in.readVarInt();
        int n = in.readVarInt();
        Buf out = new Buf().writeVarInt(eid);
        int count = 0;
        Buf body = new Buf();
        for (int i = 0; i < n; i++) {
            int attr = in.readVarInt();
            double base = in.readDouble();
            int mods = in.readVarInt();
            if (eid == entityId) {
                attributeBases.put(attr, base);
            }
            boolean speed = Math.abs(base - 0.10000000149011612D) < 1.0E-9D;
            if (eid == entityId && attr == ATTACK_SPEED_ID) {
                attackSpeed = base;
            }
            if (speed) {
                body.writeString("generic.movementSpeed").writeDouble(base).writeVarInt(mods);
                count++;
            }
            for (int m = 0; m < mods; m++) {
                String mid = in.readString();
                double amount = in.readDouble();
                int op = in.readByte();
                if (speed) {
                    UUID u = mid.equals("sprinting") || mid.equals("minecraft:sprinting") ? SPRINT_MODIFIER
                            : UUID.nameUUIDFromBytes(mid.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    body.writeUuid(u).writeDouble(amount).writeByte(op);
                }
            }
        }
        out.writeInt(count);
        out.writeBytes(body.array(), 0, body.readable());
        deliver(0x20, out);
    }

    /** 1.21.4's attack speed in the attribute registry (logged per run in {@link #attributeBases}). */
    static final int ATTACK_SPEED_ID = 4;

    /**
     * Entity metadata, its first entry: the flags (index 0, a byte), the server's sprint flag and other players' sneak
     * flag, or the health (1.12.2 index 7, 1.16.5 index 8, 1.17+ index 9; a float is type 2, from 1.19.3 type 3).
     */
    private void metadata(Buf in) {
        int eid = in.readVarInt();
        Integer mob = mobs.get(eid);
        if (mob != null) {
            deliver(0x1C, ModernMobs.metadata(protocol, mob, in, new Buf().writeVarInt(eid)));
            return;
        }
        int index = in.readUnsignedByte();
        if (index == (protocol == V1_12_2 ? 7 : pongs ? 9 : 8) && in.readVarInt() == (protocol >= 761 ? 3 : 2)) {
            deliver(0x1C, new Buf().writeVarInt(eid).writeByte(3 << 5 | 6).writeFloat(in.readFloat()).writeByte(0x7F));
            return;
        }
        if (index != 0) {
            return;
        }
        int type = in.readVarInt();
        if (type != 0) {
            return;
        }
        int flags = in.readByte();
        deliver(0x1C, new Buf().writeVarInt(eid).writeByte(0).writeByte(flags).writeByte(0x7F));
    }

    /** 1.21.4 tells the server once per join and respawn that its world is there. */
    @Override
    protected boolean playerTicks() {
        boolean ticks = super.playerTicks();
        if (v21 && ticks && !loadedSent) {
            sendRaw(out[S_LOADED], new Buf());
        }
        loadedSent = ticks;
        return ticks;
    }

    @Override
    protected boolean drainsArrivals() {
        return pos14;
    }

    @Override
    protected void handle(int id, Buf b) {
        if (id == 0x101) {
            // ChunkBatchSizeCalculator: 7 ms of work over the measured nanoseconds per chunk (3.5 at first).
            float rate = chunkBatches++ == 0 ? 3.5F : 20.0F + random.nextInt(40);
            sendRaw(out[S_BATCH], new Buf().writeFloat(rate));
            return;
        }
        if (id == 0x102) {
            int axes = b.readByte();
            p.motionX = (axes & 1) != 0 ? 0.0D : p.motionX;
            p.motionY = (axes & 2) != 0 ? 0.0D : p.motionY;
            p.motionZ = (axes & 4) != 0 ? 0.0D : p.motionZ;
            return;
        }
        if (id == 0x07) {
            newLocalPlayer();
        }
        if (id == 0x100 + CHUNK) {
            chunks.chunk(b, world);
            return;
        }
        if (id == 0x100 + BLOCK) {
            chunks.blockUpdate(b, world);
            return;
        }
        if (id == 0x100 + MULTI_BLOCK) {
            chunks.multiBlock(b, world);
            return;
        }
        super.handle(id, b);
    }

    /**
     * A respawn makes a new {@code LocalPlayer} that has sent nothing yet. 1.16+ hand it the held sneak key and the
     * sprint; the death screen has let go of both long before.
     */
    private void newLocalPlayer() {
        lastX = Double.NaN;
        lastYaw = 0.0F;
        lastPitch = 0.0F;
        lastGround = false;
        lastCollision = false;
        positionReminder = 0;
        lastInput = 0;
        loadedSent = false;
    }

    // ---- outbound: the bot's 1.8 packets in the release's layout ---------------------------------------------------

    private Buf position(Buf b, int x, int y, int z) {
        return pos14 ? b.writePosition14(x, y, z) : b.writePosition(x, y, z);
    }

    @Override
    public void send(int id, Buf in) {
        switch (id) {
            case C_KEEP_ALIVE:
            case C_CHAT:
                return; // keep-alives are answered above; no chat in the modern scenarios
            case C_CLICK_WINDOW:
                sendRaw(out[S_CLICK], windows.click(in));
                return;
            case C_CLOSE_WINDOW: {
                int window = in.readByte();
                sendRaw(out[S_CLOSE], v21 ? new Buf().writeVarInt(window) : new Buf().writeByte(window));
                return;
            }
            case C_USE_ENTITY: {
                int target = in.readVarInt();
                int type = in.readVarInt();
                Buf o = new Buf().writeVarInt(target).writeVarInt(type);
                if (type == 2) {
                    o.writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat());
                }
                if (type != 1) {
                    o.writeVarInt(0); // main hand
                }
                if (protocol >= V1_16_5) {
                    o.writeBoolean(sneakKey); // 1.16+: the shift key
                }
                sendRaw(out[S_INTERACT], o);
                return;
            }
            case C_POSITION_LOOK: { // only the teleport answer comes here (sendFlying is the release's own)
                Buf o = new Buf().writeDouble(in.readDouble()).writeDouble(in.readDouble())
                        .writeDouble(in.readDouble()).writeFloat(in.readFloat()).writeFloat(in.readFloat());
                sendRaw(out[S_POS_ROT], v21 ? o.writeByte(0) : o.writeBoolean(false));
                return;
            }
            case C_DIGGING: {
                int status = in.readByte();
                int[] pos = new int[3];
                in.readPosition(pos);
                int face = in.readByte();
                Buf o = position(new Buf().writeVarInt(status), pos[0], pos[1], pos[2]).writeByte(face);
                if (sequences) {
                    o.writeVarInt(++sequence);
                }
                sendRaw(out[S_ACTION], o);
                return;
            }
            case C_PLACE: {
                int[] pos = new int[3];
                in.readPosition(pos);
                int face = in.readUnsignedByte();
                if (face == 255) {
                    Buf o = new Buf().writeVarInt(0);
                    if (sequences) {
                        o.writeVarInt(++sequence);
                    }
                    if (v21) {
                        o.writeFloat(yaw).writeFloat(pitch);
                    }
                    sendRaw(out[S_USE], o);
                    return;
                }
                in.readItem();
                float cx = in.readByte() / 16.0F;
                float cy = in.readByte() / 16.0F;
                float cz = in.readByte() / 16.0F;
                Buf o;
                if (protocol == V1_12_2) {
                    o = position(new Buf(), pos[0], pos[1], pos[2]).writeVarInt(face).writeVarInt(0).writeFloat(cx)
                            .writeFloat(cy).writeFloat(cz);
                } else {
                    o = position(new Buf().writeVarInt(0), pos[0], pos[1], pos[2]).writeVarInt(face).writeFloat(cx)
                            .writeFloat(cy).writeFloat(cz).writeBoolean(false);
                    if (v21) {
                        o.writeBoolean(false); // world border hit
                    }
                    if (sequences) {
                        o.writeVarInt(++sequence);
                    }
                }
                sendRaw(out[S_USE_ON], o);
                return;
            }
            case C_HELD_ITEM:
                sendRaw(out[S_HELD], in);
                return;
            case C_ANIMATION:
                sendRaw(out[S_SWING], new Buf().writeVarInt(0));
                return;
            case C_ENTITY_ACTION: // the same actions 0-4 (sneak, leave bed, sprint)
                sendRaw(out[S_COMMAND], in);
                return;
            case C_TRANSACTION: {
                if (pongs) {
                    in.readByte();
                    Integer pid = pings.remove((short) in.readShort());
                    if (pid != null) {
                        sendRaw(out[S_TRANSACTION], new Buf().writeInt(pid));
                    }
                } else {
                    sendRaw(out[S_TRANSACTION], in);
                }
                return;
            }
            case C_SETTINGS:
                if (!v21) { // 1.21.4 sent it while configuring
                    Buf o = new Buf().writeString(protocol == V1_12_2 ? "en_US" : "en_us").writeByte(8).writeVarInt(0)
                            .writeBoolean(true).writeByte(0x7F).writeVarInt(1);
                    if (protocol >= V1_20_1) {
                        o.writeBoolean(false).writeBoolean(true); // text filtering, server listing
                    }
                    sendRaw(out[S_SETTINGS], o);
                }
                return;
            case C_PLUGIN_MESSAGE:
                if (!v21) {
                    sendRaw(out[S_PAYLOAD], new Buf().writeString(protocol == V1_12_2 ? "MC|Brand" : "minecraft:brand")
                            .writeString("vanilla"));
                }
                return;
            case C_STATUS: {
                int action = in.readVarInt();
                if (action <= 1) {
                    sendRaw(out[S_CLIENT_COMMAND], new Buf().writeVarInt(action));
                }
                return;
            }
            default:
                // A flying packet from a script would be the 1.8 rule: the release's own goes through sendFlying.
                return;
        }
    }

    @Override
    protected void beforeTeleportAnswer() {
        Integer tid = teleportIds.poll();
        if (tid != null) {
            sendRaw(out[S_TELEPORT], new Buf().writeVarInt(tid));
        }
    }

    @Override
    protected void beforeMovementPackets(int keyForward, int keyStrafe, boolean keyJump, boolean keySneak,
                                         boolean keySprint) {
        if (!v21) {
            return;
        }
        // 1.21.2+ LocalPlayer.tick: the keys, when they changed, before sendPosition.
        int input = (keyForward > 0 ? 1 : 0) | (keyForward < 0 ? 2 : 0) | (keyStrafe > 0 ? 4 : 0)
                | (keyStrafe < 0 ? 8 : 0) | (keyJump ? 16 : 0) | (keySneak ? 32 : 0) | (keySprint ? 64 : 0);
        if (input != lastInput) {
            lastInput = input;
            sendRaw(out[S_INPUT], new Buf().writeByte(input));
        }
    }

    /**
     * {@code LocalPlayer.sendPosition} of 1.9+: the reminder counts first, a position at 20 or past the threshold, a
     * rotation when it changed, otherwise a status packet only when onGround (1.21.2+: or the horizontal collision)
     * changed, else nothing.
     */
    @Override
    protected void sendFlying(double x, double y, double z, float yawOut, float pitchOut, boolean ground) {
        boolean collision = p.collidedHorizontally;
        positionReminder++;
        double dx = x - lastX;
        double dy = y - lastY;
        double dz = z - lastZ;
        boolean pos = Double.isNaN(lastX) || dx * dx + dy * dy + dz * dz > Protocols.movementThresholdSquared(protocol)
                || positionReminder >= 20;
        boolean look = (double) (yawOut - lastYaw) != 0.0D || (double) (pitchOut - lastPitch) != 0.0D;
        int flags = (ground ? 1 : 0) | (collision ? 2 : 0);
        if (pos && look) {
            Buf b = new Buf().writeDouble(x).writeDouble(y).writeDouble(z).writeFloat(yawOut).writeFloat(pitchOut);
            sendRaw(out[S_POS_ROT], end(b, ground, flags));
        } else if (pos) {
            Buf b = new Buf().writeDouble(x).writeDouble(y).writeDouble(z);
            sendRaw(out[S_POS], end(b, ground, flags));
        } else if (look) {
            Buf b = new Buf().writeFloat(yawOut).writeFloat(pitchOut);
            sendRaw(out[S_ROT], end(b, ground, flags));
        } else if (ground != lastGround || v21 && collision != lastCollision) {
            sendRaw(out[S_STATUS], end(new Buf(), ground, flags));
        }
        if (pos) {
            lastX = x;
            lastY = y;
            lastZ = z;
            positionReminder = 0;
        }
        if (look) {
            lastYaw = yawOut;
            lastPitch = pitchOut;
        }
        lastGround = ground;
        lastCollision = collision;
    }

    private Buf end(Buf b, boolean ground, int flags) {
        return v21 ? b.writeByte(flags) : b.writeBoolean(ground);
    }

    /** 1.21.2+: {@code Minecraft.tick} ends with the tick end packet, every tick. */
    @Override
    protected void afterTick() {
        if (v21 && spawned) {
            sendRaw(out[S_TICK_END], new Buf());
        }
    }
}
