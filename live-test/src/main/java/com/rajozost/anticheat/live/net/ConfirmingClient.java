package com.rajozost.anticheat.live.net;

import java.io.IOException;

/**
 * 1.16.5's: it knows no pings and answers the transactions of a window as 1.8 does, the world has 16 sections, and many
 * numbers are short or whole ones.
 */
class ConfirmingClient extends UncountedClient {

    static final int PROTOCOL = 754;

    static final int PING = 0x3B;
    static final int PONG = 0x2C;

    private static final int ADD_MOB = 0x02;

    /** What the server sends: the id there and here. */
    private static final int[][] READS = {{0x00, ADD_ENTITY}, {ADD_MOB, ADD_ENTITY}, {0x04, ADD_ENTITY}, {0x0B, 0x08},
            {0x11, PING}, {0x13, OldItems.CONTENT}, {0x15, OldItems.SLOT}, {0x19, 0x20}, {0x1A, 0x22}, {0x1B, EXPLODE},
            {0x1C, FORGET_CHUNK}, {0x1F, 0x2B}, {0x20, CHUNK}, {0x24, LOGIN}, {0x27, 0x33}, {0x28, 0x34}, {0x29, 0x36},
            {0x33, 0x45}, {0x34, POSITION}, {0x36, 0x4B}, {0x37, REMOVE_EFFECT}, {0x39, 0x50}, {0x3B, SECTION_BLOCKS},
            {0x44, SET_ENTITY_DATA}, {0x46, SET_ENTITY_MOTION}, {0x49, 0x66}, {0x4B, 0x69}, {0x56, 0x23},
            {0x58, UPDATE_ATTRIBUTES}, {0x59, EFFECT}};
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x19, 0x0E}, {0x1B, 0x10}, {MOVE, 0x12},
            {MOVE_LOOK, 0x13}, {LOOK, 0x14}, {ON_GROUND, 0x15}, {0x28, 0x1B}, {PLAYER_COMMAND, 0x1C}, {PONG, 0x07},
            {0x34, 0x25}, {0x3C, 0x2C}, {USE_ITEM_ON, 0x2E}, {USE_ITEM, 0x2F}, {CLIENT_INFORMATION, 0x05},
            {CUSTOM_PAYLOAD, 0x0B}};

    /** Entity types. */
    private static final int PLAYER = 106;
    private static final int ROCKET = 27;

    /** Its world begins at 0, four sections above that of the bots. */
    private static final int BELOW = 4;

    ConfirmingClient() {
        this(READS, WRITES, PLAYER, ROCKET, ADD_MOB);
    }

    ConfirmingClient(int[][] reads, int[][] writes, int playerType, int rocketType, int addMob) {
        super(reads, writes, playerType, rocketType, addMob);
    }

    @Override
    Buf read(int id, Buf in) {
        switch (id) {
            case PING: {
                int window = in.readUnsignedByte();
                Buf out = new Buf().writeInt(window << 16 | in.readUnsignedShort());
                if (in.readBoolean()) {
                    throw new IllegalStateException("a transaction that is not answered");
                }
                return out;
            }
            case EXPLODE: {
                Buf out = new Buf().writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat())
                        .writeFloat(in.readFloat()).writeVarInt(in.readInt());
                return super.read(id, rest(in, out));
            }
            case OldItems.CONTENT:
                return super.read(id, rest(in, new Buf().writeByte(in.readByte()).writeVarInt(0)
                        .writeVarInt(in.readShort())));
            case OldItems.SLOT:
                return super.read(id, rest(in, new Buf().writeByte(in.readByte()).writeVarInt(0)));
            default:
                return super.read(id, in);
        }
    }

    private static Buf rest(Buf in, Buf out) {
        return out.writeBytes(in.array(), in.readerIndex(), in.readable());
    }

    @Override
    Buf before(Buf in) {
        return super.before(rest(in, new Buf().writeVarInt(in.readVarInt()).writeVarInt(in.readInt())));
    }

    /** 1.17 put one in: how long an entity has frozen. */
    @Override
    int field(Buf in) {
        int field = super.field(in);
        return field < 7 ? field : field + 1;
    }

    @Override
    Buf chunk(Buf in) {
        Buf out = new Buf(in.readable()).writeInt(in.readInt()).writeInt(in.readInt()).writeVarInt(0);
        if (!in.readBoolean()) {
            throw new IllegalStateException("a part of a chunk");
        }
        long has = has(in);
        heightmaps(in);
        biomes(in);
        return sections(has << BELOW, in, out);
    }

    /** Which of its sections hold something. */
    int has(Buf in) {
        return in.readVarInt();
    }

    void biomes(Buf in) {
        for (int biomes = in.readVarInt(); biomes > 0; biomes--) {
            in.readVarInt();
        }
    }

    @Override
    void write(int id, Buf payload, Wire to) throws IOException {
        if (id == PONG) {
            int answer = Buf.wrap(payload.array(), payload.readerIndex(), payload.readable()).readInt();
            to.write(there(PONG), new Buf().writeByte(answer >> 16).writeShort((short) answer).writeBoolean(true));
            return;
        }
        super.write(id, payload, to);
    }
}
