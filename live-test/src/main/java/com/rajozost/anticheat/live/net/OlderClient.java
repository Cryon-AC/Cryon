package com.rajozost.anticheat.live.net;

import java.io.IOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Has the bots of {@code ModernClient}, which know the play packets of 1.21.11, speak those of 1.21.1 or 1.20.6: each of its
 * packets gets the id and the layout of the other one, and what a client of 1.21.1 never sends or sends in another
 * order goes out as it sends it. Only the packets that a walking bot reads and sends.
 */
final class OlderClient {

    /** The protocol of 1.21 and 1.21.1. */
    static final int PROTOCOL = 767;
    /** The protocol of 1.20.5 and 1.20.6, whose play packets are 1.21.1's but for {@link OldItems}. */
    static final int PROTOCOL_1_20_6 = 766;
    private static final boolean OLDEST = Connection.BOTS == PROTOCOL_1_20_6;

    /** Writes a packet of 1.21.1. */
    interface Wire {
        void write(int id, Buf payload) throws IOException;
    }

    private static final int ADD_ENTITY = 0x01;
    private static final int EXPLODE = 0x24;
    private static final int CHUNK = 0x2C;
    private static final int LOGIN = 0x30;
    private static final int POSITION = 0x46;
    private static final int SET_ENTITY_DATA = 0x61;
    private static final int SET_ENTITY_MOTION = 0x63;
    private static final int UPDATE_ATTRIBUTES = 0x81;
    /** What the server sends that keeps its layout: the id there and here. */
    private static final int[][] READS = {{0x00, 0x00}, {0x01, ADD_ENTITY}, {0x05, 0x04}, {0x09, 0x08}, {0x0C, 0x0B},
            {0x1D, 0x20}, {0x20, EXPLODE}, {0x21, 0x25}, {0x26, 0x2B}, {0x27, CHUNK}, {0x2B, LOGIN}, {0x2E, 0x33},
            {0x2F, 0x34}, {0x30, 0x36}, {0x35, 0x3B}, {0x3F, 0x45}, {0x40, POSITION}, {0x42, 0x4B}, {0x43, 0x4C},
            {0x47, 0x50}, {0x49, 0x52}, {0x58, SET_ENTITY_DATA}, {0x5A, SET_ENTITY_MOTION}, {0x5D, 0x66}, {0x69, 0x74},
            // ClientboundTeleportEntityPacket: from 1.21.2 on ClientboundEntityPositionSyncPacket has its part.
            {0x70, 0x23}, {0x71, 0x7D}, {0x75, UPDATE_ATTRIBUTES}, {0x76, 0x82}, {0x13, OldItems.CONTENT},
            {0x15, OldItems.SLOT}};

    private static final int TELEPORT_CONFIRM = 0x00;
    private static final int TICK_END = 0x0C;
    private static final int MOVE = 0x1D;
    private static final int MOVE_LOOK = 0x1E;
    private static final int LOOK = 0x1F;
    private static final int ON_GROUND = 0x20;
    private static final int PLAYER_COMMAND = 0x29;
    private static final int PLAYER_INPUT = 0x2A;
    private static final int PLAYER_LOADED = 0x2B;
    private static final int USE_ITEM_ON = 0x3F;
    private static final int USE_ITEM = 0x40;
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x0A, 0x08}, {0x19, 0x16}, {0x1B, 0x18},
            {MOVE, 0x1A}, {MOVE_LOOK, 0x1B}, {LOOK, 0x1C}, {ON_GROUND, 0x1D}, {0x28, 0x24}, {PLAYER_COMMAND, 0x25},
            {0x2C, 0x27}, {0x34, 0x2F}, {0x3C, 0x36}, {USE_ITEM_ON, 0x38}, {USE_ITEM, 0x39}};

    private static final int SECTIONS = 24;
    private static final int PLAYER = 128;
    private static final int PLAYER_HERE = 155;
    private static final int POSE = 21;
    private static final int SHIFT = 32;

    private final Map<Integer, Integer> reads = new HashMap<>();
    private final Map<Integer, Integer> writes = new HashMap<>();
    private final Set<Integer> players = new HashSet<>();
    private int self = -1;
    private boolean sneaks;
    private boolean sentSneaks;
    private boolean onGround;
    /** The next movement packet answers a teleport: it says nothing of the ground the player was on. */
    private boolean answers;

    OlderClient() {
        for (int[] r : READS) {
            reads.put(r[0], r[1]);
        }
        for (int[] w : WRITES) {
            writes.put(w[0], w[1]);
        }
    }

    // ---- What the server sends -------------------------------------------------------------------------------------

    /** The id a 1.21.11 client knows the packet by, or -1 if the bots do not read it. */
    int id(int id) {
        return reads.getOrDefault(id, -1);
    }

    /** The payload of the packet {@link #id} says, in the layout of 1.21.11. */
    Buf read(int id, Buf in) {
        switch (id) {
            case ADD_ENTITY: {
                int entity = in.readVarInt();
                Buf out = new Buf().writeVarInt(entity).writeUuid(in.readUuid());
                boolean player = in.readVarInt() == PLAYER;
                if (player) {
                    players.add(entity);
                } else {
                    players.remove(entity);
                }
                return doubles(in, out.writeVarInt(player ? PLAYER_HERE : 0), 3);
            }
            case LOGIN:
                self = Buf.wrap(in.array(), in.readerIndex(), in.readable()).readInt();
                players.clear();
                players.add(self);
                sneaks = false;
                sentSneaks = false;
                onGround = false;
                return in;
            case EXPLODE:
                return explosion(in);
            case CHUNK:
                return chunk(in);
            case POSITION:
                return position(in);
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
            case UPDATE_ATTRIBUTES:
                return attributes(OLDEST ? OldItems.attributes(in) : in);
            case OldItems.CONTENT:
            case OldItems.SLOT:
                return OLDEST ? OldItems.armor(id == OldItems.CONTENT, in) : in;
            default:
                return in;
        }
    }

    private static Buf doubles(Buf in, Buf out, int count) {
        for (int i = 0; i < count; i++) {
            out.writeDouble(in.readDouble());
        }
        return out;
    }

    private static Buf explosion(Buf in) {
        Buf out = doubles(in, new Buf(), 3).writeFloat(in.readFloat());
        int blocks = in.readVarInt();
        in.skip(3 * blocks);
        out.writeInt(blocks).writeBoolean(true);
        for (int i = 0; i < 3; i++) {
            out.writeDouble(in.readFloat());
        }
        int does = in.readVarInt();
        if (blocks > 0 && (does == 1 || does == 2)) {
            throw new IllegalStateException("an explosion that breaks blocks");
        }
        return out;
    }

    /** An axis whose place is relative keeps its motion, the others stand still ({@code handleMovePlayer}). */
    private static Buf position(Buf in) {
        Buf at = doubles(in, new Buf(), 3).writeDouble(0.0D).writeDouble(0.0D).writeDouble(0.0D);
        at.writeFloat(in.readFloat()).writeFloat(in.readFloat());
        int relative = in.readUnsignedByte();
        at.writeInt(relative | (relative & 7) << 5);
        return new Buf().writeVarInt(in.readVarInt()).writeBytes(at.array(), 0, at.readable());
    }

    /** A player's fields up to the pose and the hands; of other entities the bots read none. */
    private Buf data(Buf in) {
        int entity = in.readVarInt();
        Buf out = new Buf().writeVarInt(entity);
        if (!players.contains(entity)) {
            return out.writeByte(0xFF);
        }
        for (int field = in.readUnsignedByte(); field <= 8; field = in.readUnsignedByte()) {
            int serializer = in.readVarInt();
            out.writeByte(field).writeVarInt(serializer == POSE ? POSE - 1 : serializer);
            if (serializer == 0 || serializer == 8) {
                out.writeByte(in.readByte());
            } else if (serializer == 1 || serializer == POSE) {
                out.writeVarInt(in.readVarInt());
            } else if (serializer == 6 && !in.readBoolean()) {
                out.writeBoolean(false);
            } else {
                throw new IllegalStateException("entity data field " + field + " with serializer " + serializer);
            }
        }
        return out.writeByte(0xFF);
    }

    private static Buf attributes(Buf in) {
        Buf out = new Buf().writeVarInt(in.readVarInt());
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            int id = in.readVarInt();
            // camera_distance (1.21.6) and tempt_range (1.21.2) came in between.
            out.writeVarInt(id + (id >= 30 ? 2 : id >= 8 ? 1 : 0)).writeDouble(in.readDouble());
            int modifiers = in.readVarInt();
            out.writeVarInt(modifiers);
            for (int m = 0; m < modifiers; m++) {
                out.writeString(in.readString()).writeDouble(in.readDouble()).writeVarInt(in.readVarInt());
            }
        }
        return out;
    }

    /** Without its heightmaps, and without the lengths of the data. */
    private static Buf chunk(Buf in) {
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
    private static void heightmaps(Buf in) {
        in.readByte();
        for (int tag = in.readByte(); tag != 0; tag = in.readByte()) {
            if (tag != 12) {
                throw new IllegalStateException("a heightmap of type " + tag);
            }
            in.skip(in.readUnsignedShort());
            in.skip(8 * in.readInt());
        }
    }

    private static void container(Buf in, Buf out, int paletteBits) {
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

    void write(int id, Buf payload, Wire to) throws IOException {
        Buf in = Buf.wrap(payload.array(), payload.readerIndex(), payload.readable());
        if (id == PLAYER_INPUT) {
            sneaks = (in.readByte() & SHIFT) != 0;
            return;
        }
        if (id == PLAYER_LOADED) {
            return;
        }
        if (id == TICK_END) {
            sneak(to); // a tick that sent no movement
            return;
        }
        Integer there = writes.get(id);
        if (there == null) {
            throw new IOException("a packet that 1.21.1 bots do not send: " + id);
        }
        if (id == TELEPORT_CONFIRM) {
            answers = true;
        } else if (id >= MOVE && id <= ON_GROUND) {
            in = move(id, in, to);
        } else if (id == PLAYER_COMMAND) {
            // PRESS_SHIFT_KEY and RELEASE_SHIFT_KEY were the first two actions.
            in = new Buf().writeVarInt(in.readVarInt()).writeVarInt(in.readVarInt() + 2).writeVarInt(in.readVarInt());
        } else if (id == USE_ITEM_ON) {
            // Hand, position, face, cursor, inside; no world border hit; the number.
            Buf out = new Buf().writeVarInt(in.readVarInt()).writeLong(in.readLong()).writeVarInt(in.readVarInt())
                    .writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat())
                    .writeBoolean(in.readBoolean());
            in.readBoolean();
            in = out.writeVarInt(in.readVarInt());
        } else if (id == USE_ITEM && OLDEST) {
            in = OldItems.use(in, to);
        }
        if (in != null) {
            to.write(there, in);
        }
    }

    /** {@code LocalPlayer.sendPosition}: the sneak first; null if only the wall beside the player is new. */
    private Buf move(int id, Buf in, Wire to) throws IOException {
        int length = in.readable() - 1;
        boolean ground = (in.array()[in.readerIndex() + length] & 1) != 0;
        if (answers) {
            answers = false;
        } else {
            sneak(to);
            if (id == ON_GROUND && ground == onGround) {
                return null;
            }
            onGround = ground;
        }
        return new Buf().writeBytes(in.array(), in.readerIndex(), length).writeBoolean(ground);
    }

    /** {@code LocalPlayer.wasShiftKeyDown}. */
    private void sneak(Wire to) throws IOException {
        if (sneaks != sentSneaks) {
            sentSneaks = sneaks;
            to.write(0x25, new Buf().writeVarInt(self).writeVarInt(sneaks ? 0 : 1).writeVarInt(0));
        }
    }
}
