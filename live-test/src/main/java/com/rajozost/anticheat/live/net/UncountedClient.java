package com.rajozost.anticheat.live.net;

import java.io.IOException;

/** 1.18.2's and 1.17.1's: its digs and clicks have no numbers, and mobs come with a packet of their own. */
class UncountedClient extends EarlierClient {

    static final int PROTOCOL = 758;
    static final int PROTOCOL_1_18 = 757;
    static final int PROTOCOL_1_17_1 = 756;

    private static final boolean OLDEST = Connection.BOTS == PROTOCOL_1_17_1;
    static final int ADD_MOB = 0x02;
    static final int ADD_PLAYER = 0x04;
    private static final int DIG = 0x28;
    private static final int CLICK_BLOCK = 0x2E;
    private static final int CLICK = 0x2F;

    /** What the server sends: the id there and here. The last three of 1.18.2 are one lower in 1.17.1. */
    private static final int[][] READS = {{0x00, ADD_ENTITY}, {ADD_MOB, ADD_ENTITY}, {ADD_PLAYER, ADD_ENTITY},
            {0x0C, 0x08}, {0x14, OldItems.CONTENT}, {0x16, OldItems.SLOT}, {0x1A, 0x20}, {0x1B, 0x22}, {0x1C, EXPLODE},
            {0x1D, FORGET_CHUNK}, {0x21, 0x2B}, {0x22, CHUNK}, {0x26, LOGIN}, {0x29, 0x33}, {0x2A, 0x34}, {0x2B, 0x36},
            {0x30, 0x3B}, {0x37, 0x45}, {0x38, POSITION}, {0x3A, 0x4B}, {0x3B, REMOVE_EFFECT}, {0x3D, 0x50},
            {0x3F, SECTION_BLOCKS}, {0x4D, SET_ENTITY_DATA}, {0x4F, SET_ENTITY_MOTION}, {0x52, 0x66}, {0x54, 0x69},
            {OLDEST ? 0x61 : 0x62, 0x23}, {OLDEST ? 0x63 : 0x64, UPDATE_ATTRIBUTES}, {OLDEST ? 0x64 : 0x65, EFFECT}};
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x19, 0x0D}, {0x1B, 0x0F}, {MOVE, 0x11},
            {MOVE_LOOK, 0x12}, {LOOK, 0x13}, {ON_GROUND, 0x14}, {DIG, 0x1A}, {PLAYER_COMMAND, 0x1B}, {0x2C, 0x1D},
            {0x34, 0x25}, {0x3C, 0x2C}, {USE_ITEM_ON, CLICK_BLOCK}, {USE_ITEM, CLICK}, {CLIENT_INFORMATION, 0x05},
            {CUSTOM_PAYLOAD, 0x0A}};

    /** Entity types. */
    private static final int PLAYER = 111;
    private static final int ROCKET = 28;

    UncountedClient(int[][] reads, int[][] writes, int playerType, int rocketType) {
        super(reads, writes, playerType, rocketType, ADD_PLAYER, false);
    }

    static UncountedClient ofTheBots() {
        return new UncountedClient(READS, WRITES, PLAYER, ROCKET);
    }

    @Override
    Buf read(int id, Buf in) {
        if (id != ADD_ENTITY || wire() == ADD_PLAYER) {
            return super.read(id, in);
        }
        // Its look, and the last number, that says whose it is, or a mob's motion.
        int entity = in.readVarInt();
        Buf out = new Buf().writeVarInt(entity).writeUuid(in.readUuid());
        out.writeVarInt(in.readVarInt() == rocketType && wire() != ADD_MOB ? ROCKET_HERE : 0);
        spawned(entity, false);
        doubles(in, out, 3);
        in.skip(wire() == ADD_MOB ? 3 : 2);
        return out.writeByte(0).writeByte(0).writeByte(0).writeByte(0).writeVarInt(wire() == ADD_MOB ? 0 : in.readInt());
    }

    /** In 1.17.1 only the sections that hold something, and the biomes apart from them. */
    @Override
    Buf chunk(Buf in) {
        if (!OLDEST) {
            return super.chunk(in);
        }
        Buf out = new Buf(in.readable()).writeInt(in.readInt()).writeInt(in.readInt()).writeVarInt(0);
        long[] has = new long[in.readVarInt()];
        for (int i = 0; i < has.length; i++) {
            has[i] = in.readLong();
        }
        heightmaps(in);
        for (int biomes = in.readVarInt(); biomes > 0; biomes--) {
            in.readVarInt();
        }
        return sections(has.length == 0 ? 0L : has[0], in, out);
    }

    /** Only those that hold something, by bit; without biomes. */
    static Buf sections(long has, Buf in, Buf out) {
        out.writeVarInt(in.readVarInt());
        for (int s = 0; s < SECTIONS; s++) {
            if ((has & 1L << s) != 0L) {
                out.writeShort(in.readShort());
                container(in, out, 8);
            } else {
                out.writeShort(0).writeByte(0).writeVarInt(0);
            }
            out.writeByte(0).writeVarInt(0);
        }
        return out;
    }

    @Override
    void write(int id, Buf payload, Wire to) throws IOException {
        int dig = there(DIG);
        super.write(id, payload, (there, in) -> to.write(there, there == dig ? digging(in) : click(there, in)));
    }

    private static Buf digging(Buf in) {
        return new Buf().writeVarInt(in.readVarInt()).writeLong(in.readLong()).writeByte(in.readByte());
    }

    private static Buf click(int there, Buf in) {
        switch (there) {
            case CLICK_BLOCK:
                return new Buf().writeVarInt(in.readVarInt()).writeLong(in.readLong()).writeVarInt(in.readVarInt())
                        .writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat())
                        .writeBoolean(in.readBoolean());
            case CLICK:
                return new Buf().writeVarInt(in.readVarInt());
            default:
                return in;
        }
    }
}
