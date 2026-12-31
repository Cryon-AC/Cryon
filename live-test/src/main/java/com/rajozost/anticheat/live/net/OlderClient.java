package com.rajozost.anticheat.live.net;

import java.io.IOException;

/**
 * 1.21.1's and 1.20.6's: no keys and no end of a tick, a packet for the ground alone only when it changed, the motion of
 * the axes in a teleport as its bits.
 */
class OlderClient extends Dialect {

    /** The protocol of 1.21 and 1.21.1. */
    static final int PROTOCOL = 767;
    /** The protocol of 1.20.5 and 1.20.6, whose play packets are 1.21.1's but for {@link OldItems}. */
    static final int PROTOCOL_1_20_6 = 766;
    private static final boolean OLDEST = Connection.BOTS <= PROTOCOL_1_20_6;

    /** What the server sends: the id there and here. */
    private static final int[][] READS = {{0x00, 0x00}, {0x01, ADD_ENTITY}, {0x05, 0x04}, {0x09, 0x08}, {0x0C, 0x0B},
            {0x1D, 0x20}, {0x1F, 0x22}, {0x20, EXPLODE}, {0x21, 0x25}, {0x26, 0x2B}, {0x27, CHUNK}, {0x2B, LOGIN}, {0x2E, 0x33},
            {0x2F, 0x34}, {0x30, 0x36}, {0x35, 0x3B}, {0x3F, 0x45}, {0x40, POSITION}, {0x42, 0x4B}, {0x43, 0x4C},
            {0x47, 0x50}, {0x49, 0x52}, {0x58, SET_ENTITY_DATA}, {0x5A, SET_ENTITY_MOTION}, {0x5D, 0x66}, {0x5F, 0x69},
            {0x69, 0x74},
            // ClientboundTeleportEntityPacket: from 1.21.2 on ClientboundEntityPositionSyncPacket has its part.
            {0x70, 0x23}, {0x71, 0x7D}, {0x75, UPDATE_ATTRIBUTES}, {0x76, 0x82}, {0x13, OldItems.CONTENT},
            {0x15, OldItems.SLOT}};
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x0A, 0x08}, {0x19, 0x16}, {0x1B, 0x18},
            {MOVE, 0x1A}, {MOVE_LOOK, 0x1B}, {LOOK, 0x1C}, {ON_GROUND, 0x1D}, {0x28, 0x24}, {PLAYER_COMMAND, 0x25},
            {0x2C, 0x27}, {0x34, 0x2F}, {0x3C, 0x36}, {USE_ITEM_ON, 0x38}, {USE_ITEM, 0x39}};

    private static final int PLAYER = 128;
    private static final int ROCKET = 41;

    private boolean onGround;
    /** The next movement packet answers a teleport: it says nothing of the ground the player was on. */
    private boolean answers;

    OlderClient() {
        this(READS, WRITES, PLAYER, ROCKET);
    }

    OlderClient(int[][] reads, int[][] writes, int playerType, int rocketType) {
        super(reads, writes, playerType, rocketType);
    }

    @Override
    Buf read(int id, Buf in) {
        switch (id) {
            case LOGIN:
                onGround = false;
                return super.read(id, in);
            case EXPLODE:
                return explosion(in);
            case POSITION:
                return position(in);
            case UPDATE_ATTRIBUTES:
                return attributes(before(in));
            case OldItems.CONTENT:
            case OldItems.SLOT:
                return OLDEST ? OldItems.armor(id == OldItems.CONTENT, in, this::enchantments) : in;
            default:
                return super.read(id, in);
        }
    }

    /** The packet of a client's attributes as 1.21.1 has it. */
    Buf before(Buf in) {
        return OLDEST ? OldItems.attributes(in) : in;
    }

    /** The levels of Soul Speed, Depth Strider and Swift Sneak on an item. */
    int[] enchantments(Buf in) {
        return OldItems.enchantments(in);
    }

    private static Buf explosion(Buf in) {
        Buf out = doubles(in, new Buf(), 3).writeFloat(in.readFloat());
        int blocks = in.readVarInt();
        in.skip(3 * blocks);
        out.writeInt(blocks).writeBoolean(true);
        for (int i = 0; i < 3; i++) {
            out.writeDouble(in.readFloat());
        }
        int does = in.readable() == 0 ? 0 : in.readVarInt(); // 1.20.3+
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

    private static Buf attributes(Buf in) {
        Buf out = new Buf().writeVarInt(in.readVarInt());
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            int id = in.readVarInt();
            // camera_distance (1.21.6) and tempt_range (1.21.2) came in between.
            out.writeVarInt(id + (id >= 30 ? 2 : id >= 8 ? 1 : 0)).writeDouble(in.readDouble());
            modifiers(in, out);
        }
        return out;
    }

    @Override
    void write(int id, Buf payload, Wire to) throws IOException {
        Buf in = Buf.wrap(payload.array(), payload.readerIndex(), payload.readable());
        if (id == PLAYER_INPUT) {
            keys(in.readByte());
            return;
        }
        if (id == PLAYER_LOADED) {
            return;
        }
        if (id == TICK_END) {
            sneak(to); // a tick that sent no movement
            return;
        }
        int there = there(id);
        if (id == TELEPORT_CONFIRM) {
            answers = true;
        } else if (id >= MOVE && id <= ON_GROUND) {
            in = move(id, in, to);
        } else if (id == PLAYER_COMMAND) {
            in = command(in);
        } else if (id == USE_ITEM_ON) {
            // Hand, position, face, cursor, inside; no world border hit; the number.
            Buf out = new Buf().writeVarInt(in.readVarInt()).writeLong(in.readLong()).writeVarInt(in.readVarInt())
                    .writeFloat(in.readFloat()).writeFloat(in.readFloat()).writeFloat(in.readFloat())
                    .writeBoolean(in.readBoolean());
            in.readBoolean();
            in = out.writeVarInt(in.readVarInt());
        } else if (id == USE_ITEM && OLDEST) {
            in = OldItems.use(in, there(MOVE_LOOK), to);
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
}
