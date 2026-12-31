package com.rajozost.anticheat.live.net;

import java.io.IOException;

/**
 * 1.21.3's: the only ones that write where a teleport put them before they confirm it ({@code
 * ClientPacketListener.handleMovePlayer}). They say when they sneak and which keys they hold.
 */
final class EarlyMover extends Dialect {

    /** The protocol of 1.21.2 and 1.21.3. */
    static final int PROTOCOL = 768;

    /** What the server sends: the id there and here. */
    private static final int[][] READS = {{0x00, 0x00}, {0x01, ADD_ENTITY}, {0x05, 0x04}, {0x09, 0x08}, {0x0C, 0x0B},
            {0x1D, 0x20}, {0x1F, 0x22}, {0x20, 0x23}, {0x21, EXPLODE}, {0x22, 0x25}, {0x27, 0x2B}, {0x28, CHUNK}, {0x2C, LOGIN},
            {0x2F, 0x33}, {0x30, 0x34}, {0x32, 0x36}, {0x37, 0x3B}, {0x41, 0x45}, {0x42, POSITION}, {0x43, ROTATION},
            {0x47, 0x4B}, {0x48, 0x4C}, {0x4C, 0x50}, {0x4E, 0x52}, {0x5D, SET_ENTITY_DATA}, {0x5F, SET_ENTITY_MOTION},
            {0x62, 0x66}, {0x65, 0x69}, {0x70, 0x74}, {0x78, 0x7D}, {0x7C, UPDATE_ATTRIBUTES}, {0x7D, 0x82},
            {0x13, OldItems.CONTENT}, {0x15, OldItems.SLOT}};
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x0A, 0x09}, {TICK_END, 0x0B}, {0x19, 0x18},
            {0x1B, 0x1A}, {MOVE, 0x1C}, {MOVE_LOOK, 0x1D}, {LOOK, 0x1E}, {ON_GROUND, 0x1F}, {0x28, 0x26},
            {PLAYER_COMMAND, 0x27}, {PLAYER_INPUT, 0x28}, {0x2C, 0x29}, {0x34, 0x31}, {0x3C, 0x38}, {USE_ITEM_ON, 0x3A},
            {USE_ITEM, 0x3B}};
    private static final int PLAYER = 148;
    private static final int ROCKET = 52;

    /** A confirmation whose move comes first. */
    private Buf confirmation;

    EarlyMover() {
        super(READS, WRITES, PLAYER, ROCKET);
    }

    @Override
    Buf read(int id, Buf in) {
        return id == EXPLODE ? explosion(in) : id == UPDATE_ATTRIBUTES ? attributes(in)
                : id == ROTATION ? rotation(in) : super.read(id, in);
    }

    /** 1.21.9 put whether each is relative after it. */
    private static Buf rotation(Buf in) {
        return new Buf().writeFloat(in.readFloat()).writeBoolean(false).writeFloat(in.readFloat()).writeBoolean(false);
    }

    /** Where, and the push if there is one; 1.21.9 put a radius and the blocks in between. */
    private static Buf explosion(Buf in) {
        Buf out = doubles(in, new Buf(), 3).writeFloat(0.0F).writeInt(0);
        boolean push = in.readBoolean();
        out.writeBoolean(push);
        return push ? doubles(in, out, 3) : out;
    }

    /** camera_distance (1.21.6) came in between. */
    private static Buf attributes(Buf in) {
        Buf out = new Buf().writeVarInt(in.readVarInt());
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            int id = in.readVarInt();
            out.writeVarInt(id + (id >= 8 ? 1 : 0)).writeDouble(in.readDouble());
            modifiers(in, out);
        }
        return out;
    }

    @Override
    void write(int id, Buf payload, Wire to) throws IOException {
        Buf in = Buf.wrap(payload.array(), payload.readerIndex(), payload.readable());
        if (id == PLAYER_LOADED) {
            return;
        }
        if (id == TELEPORT_CONFIRM) {
            confirmation = in;
            return;
        }
        if (id == PLAYER_INPUT) {
            // LocalPlayer.tick: sendShiftKeyState, then the keys.
            keys(Buf.wrap(in.array(), in.readerIndex(), in.readable()).readByte());
            sneak(to);
        }
        to.write(there(id), id == PLAYER_COMMAND ? command(in) : in);
        if (id == MOVE_LOOK && confirmation != null) {
            to.write(there(TELEPORT_CONFIRM), confirmation);
            confirmation = null;
        }
    }
}
