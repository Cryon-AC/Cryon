package com.rajozost.anticheat.live.net;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Has the bots of {@code ModernClient}, which know the play packets of 1.21.11, speak those of an older release: each of
 * its packets gets the id and the layout of the other one, and what a client of that release sends in another order goes
 * out as it sends it. Only the packets that a walking bot reads and sends.
 */
abstract class Dialect {

    /** Writes a packet of the older release. */
    interface Wire {
        void write(int id, Buf payload) throws IOException;
    }

    /** What the server sends, by its id in 1.21.11. */
    static final int ADD_ENTITY = 0x01;
    static final int EXPLODE = 0x24;
    static final int CHUNK = 0x2C;
    static final int SECTION_BLOCKS = 0x52;
    static final int LOGIN = 0x30;
    static final int POSITION = 0x46;
    static final int ROTATION = 0x47;
    static final int SET_ENTITY_DATA = 0x61;
    static final int SET_ENTITY_MOTION = 0x63;
    static final int UPDATE_ATTRIBUTES = 0x81;
    static final int EFFECT = 0x82;
    static final int REMOVE_EFFECT = 0x4C;

    /** What the bots send. */
    static final int TELEPORT_CONFIRM = 0x00;
    static final int TICK_END = 0x0C;
    static final int MOVE = 0x1D;
    static final int MOVE_LOOK = 0x1E;
    static final int LOOK = 0x1F;
    static final int ON_GROUND = 0x20;
    static final int PLAYER_COMMAND = 0x29;
    static final int PLAYER_INPUT = 0x2A;
    static final int PLAYER_LOADED = 0x2B;
    static final int USE_ITEM_ON = 0x3F;
    static final int USE_ITEM = 0x40;

    static final int SECTIONS = 24;
    static final int PLAYER_HERE = 155;
    static final int ROCKET_HERE = 53;
    private static final int POSE = 20;
    private static final int SHIFT = 32;

    private final Map<Integer, Integer> reads = new HashMap<>();
    private final Map<Integer, Integer> writes = new HashMap<>();
    private final Set<Integer> players = new HashSet<>();
    private final int playerType;
    final int rocketType;
    private int self = -1;
    /** The id of the packet read last, there. */
    private int wire;
    private boolean sneaks;
    private boolean sentSneaks;

    /** {@code reads}: the id there and here. {@code writes}: here and there. {@code playerType}, {@code rocketType}: entity types. */
    Dialect(int[][] reads, int[][] writes, int playerType, int rocketType) {
        for (int[] r : reads) {
            this.reads.put(r[0], r[1]);
        }
        for (int[] w : writes) {
            this.writes.put(w[0], w[1]);
        }
        this.playerType = playerType;
        this.rocketType = rocketType;
    }

    /** Of the bots' release, null for their own. */
    static Dialect ofTheBots() {
        return Connection.BOTS < Connection.PROTOCOL_1_20_2 ? EarlierClient.ofTheBots()
                : Connection.BOTS == NbtClient.PROTOCOL ? new NbtClient()
                : Connection.BOTS <= OlderClient.PROTOCOL ? new OlderClient()
                : Connection.BOTS == EarlyMover.PROTOCOL ? new EarlyMover() : null;
    }

    // ---- What the server sends -------------------------------------------------------------------------------------

    /** The id a 1.21.11 client knows the packet by, or -1 if the bots do not read it. */
    final int id(int id) {
        wire = id;
        return reads.getOrDefault(id, -1);
    }

    final int wire() {
        return wire;
    }

    /** What the client says once it has joined, if that was not in the configuration phase. */
    void joined(Wire to) throws IOException {
    }

    /** The payload of the packet {@link #id} says, in the layout of 1.21.11. */
    Buf read(int id, Buf in) {
        switch (id) {
            case ADD_ENTITY: {
                int entity = in.readVarInt();
                Buf out = new Buf().writeVarInt(entity).writeUuid(in.readUuid());
                int type = in.readVarInt();
                boolean player = type == playerType;
                spawned(entity, player);
                doubles(in, out.writeVarInt(player ? PLAYER_HERE : type == rocketType ? ROCKET_HERE : 0), 3);
                in.skip(3); // its look, after its motion in 1.21.11
                return out.writeByte(0).writeByte(0).writeByte(0).writeByte(0).writeVarInt(in.readVarInt());
            }
            case LOGIN:
                self = Buf.wrap(in.array(), in.readerIndex(), in.readable()).readInt();
                players.clear();
                players.add(self);
                sneaks = false;
                sentSneaks = false;
                return in;
            case CHUNK:
                return chunk(in);
            case SET_ENTITY_DATA:
                return data(in);
            case SET_ENTITY_MOTION: {
                // As doubles (ModernRunner): 1.21.11's own packet is less exact.
                Buf out = new Buf().writeVarInt(in.readVarInt());
                for (int i = 0; i < 3; i++) {
                    out.writeDouble(in.readShort() / 8000.0D);
                }
                return out;
            }
            default:
                return in;
        }
    }

    final void spawned(int entity, boolean player) {
        if (player) {
            players.add(entity);
        } else {
            players.remove(entity);
        }
    }

    static Buf doubles(Buf in, Buf out, int count) {
        for (int i = 0; i < count; i++) {
            out.writeDouble(in.readDouble());
        }
        return out;
    }

    /** Those of one attribute, whose layout stayed. */
    static void modifiers(Buf in, Buf out) {
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            out.writeString(in.readString()).writeDouble(in.readDouble()).writeVarInt(in.readVarInt());
        }
    }

    /** A player's fields up to the pose and the hands; of other entities whom a fishing hook holds. */
    private Buf data(Buf in) {
        int poseHere = pose();
        int entity = in.readVarInt();
        Buf out = new Buf().writeVarInt(entity);
        if (!players.contains(entity)) {
            if (field(in) == 8 && kind(in.readVarInt()) == 1) {
                out.writeByte(8).writeVarInt(1).writeVarInt(in.readVarInt());
            }
            return out.writeByte(0xFF);
        }
        for (int field = field(in); field <= 8; field = field(in)) {
            int serializer = kind(in.readVarInt());
            out.writeByte(field).writeVarInt(serializer == poseHere ? POSE : serializer);
            if (serializer == 0 || serializer == 8) {
                out.writeByte(in.readByte());
            } else if (serializer == 1 || serializer == poseHere) {
                out.writeVarInt(in.readVarInt());
            } else if (serializer == 6 && !in.readBoolean()) {
                out.writeBoolean(false);
            } else {
                throw new IllegalStateException("entity data field " + field + " with serializer " + serializer);
            }
        }
        return out.writeByte(0xFF);
    }

    /** The next number of an entity's fields, as 1.17 counts them. */
    int field(Buf in) {
        return in.readUnsignedByte();
    }

    /** The number that a kind of entity data has from 1.19.3 on. */
    int kind(int serializer) {
        return serializer;
    }

    /** Whether the root of its NBT has a name. */
    boolean namedRoots() {
        return false;
    }

    /** What number a pose has among the entity data's kinds. */
    int pose() {
        return POSE + 1;
    }

    /** Without its heightmaps, and without the lengths of the data. */
    Buf chunk(Buf in) {
        Buf out = new Buf(in.readable()).writeInt(in.readInt()).writeInt(in.readInt()).writeVarInt(0);
        heightmaps(in);
        out.writeVarInt(in.readVarInt());
        for (int s = 0; s < SECTIONS; s++) {
            out.writeShort(in.readShort());
            container(in, out, 8);
            container(in, out, 3);
        }
        return out;
    }

    /** A compound of long arrays. */
    final void heightmaps(Buf in) {
        in.readByte();
        if (namedRoots()) {
            in.skip(in.readUnsignedShort());
        }
        for (int tag = in.readByte(); tag != 0; tag = in.readByte()) {
            if (tag != 12) {
                throw new IllegalStateException("a heightmap of type " + tag);
            }
            in.skip(in.readUnsignedShort());
            in.skip(8 * in.readInt());
        }
    }

    static void container(Buf in, Buf out, int paletteBits) {
        int bits = in.readUnsignedByte();
        out.writeByte(bits);
        if (bits == 0) {
            out.writeVarInt(in.readVarInt());
        } else if (bits <= paletteBits) {
            int palette = in.readVarInt();
            out.writeVarInt(palette);
            for (int i = 0; i < palette; i++) {
                out.writeVarInt(in.readVarInt());
            }
        }
        for (int longs = in.readVarInt(); longs > 0; longs--) {
            out.writeLong(in.readLong());
        }
    }

    // ---- What the bot sends ----------------------------------------------------------------------------------------

    abstract void write(int id, Buf payload, Wire to) throws IOException;

    /** Its id there; an error for one that these bots do not send. */
    final int there(int id) throws IOException {
        Integer there = writes.get(id);
        if (there == null) {
            throw new IOException("a packet that bots of this release do not send: " + id);
        }
        return there;
    }

    /** The keys of a {@link #PLAYER_INPUT}. */
    final void keys(int keys) {
        sneaks = (keys & SHIFT) != 0;
    }

    /** {@code PRESS_SHIFT_KEY} and {@code RELEASE_SHIFT_KEY} were the first two actions up to 1.21.5. */
    static Buf command(Buf in) {
        return new Buf().writeVarInt(in.readVarInt()).writeVarInt(in.readVarInt() + 2).writeVarInt(in.readVarInt());
    }

    /** {@code LocalPlayer.wasShiftKeyDown}. */
    final void sneak(Wire to) throws IOException {
        if (sneaks != sentSneaks) {
            sentSneaks = sneaks;
            to.write(there(PLAYER_COMMAND), new Buf().writeVarInt(self).writeVarInt(sneaks ? 0 : 1).writeVarInt(0));
        }
    }
}
