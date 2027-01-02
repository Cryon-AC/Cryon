package com.rajozost.anticheat.live.net;

import java.io.IOException;

/**
 * 1.16.1's, 1.15.2's and 1.14.4's: blocks that change together come for a whole chunk, and before 1.16 the numbers of a
 * section's blocks go on from one long into the next.
 */
public final class WholeChunkClient extends ConfirmingClient {

    static final int PROTOCOL_1_16_1 = 736;
    static final int PROTOCOL_1_15_2 = 578;
    static final int PROTOCOL_1_14_4 = 498;

    /**
     * What the bots know those changes by, which 1.21.11 has no packet for: the chunk's x and z, how many, and of each
     * where it is (x and z in the chunk, four bits each, and the height) and its state.
     */
    public static final int CHUNK_BLOCKS = 0x200;
    private static final int INTERACT = 0x19;

    /** What the server sends: the id there and here. */
    private static final int[][] READS_1_16_1 = {{0x00, ADD_ENTITY}, {0x02, ADD_ENTITY}, {0x04, ADD_ENTITY}, {0x0B, 0x08},
            {0x0F, CHUNK_BLOCKS}, {0x12, PING}, {0x14, OldItems.CONTENT}, {0x16, OldItems.SLOT}, {0x1A, 0x20}, {0x1B, 0x22},
            {0x1C, EXPLODE}, {0x1D, FORGET_CHUNK}, {0x20, 0x2B}, {0x21, CHUNK}, {0x25, LOGIN}, {0x28, 0x33}, {0x29, 0x34},
            {0x2A, 0x36}, {0x34, 0x45}, {0x35, POSITION}, {0x37, 0x4B}, {0x38, REMOVE_EFFECT}, {0x3A, 0x50},
            {0x44, SET_ENTITY_DATA}, {0x46, SET_ENTITY_MOTION}, {0x49, 0x66}, {0x4B, 0x69}, {0x56, 0x23},
            {0x58, UPDATE_ATTRIBUTES}, {0x59, EFFECT}};
    private static final int[][] READS_1_15_2 = {{0x00, ADD_ENTITY}, {0x03, ADD_ENTITY}, {0x05, ADD_ENTITY}, {0x0C, 0x08},
            {0x10, CHUNK_BLOCKS}, {0x13, PING}, {0x15, OldItems.CONTENT}, {0x17, OldItems.SLOT}, {0x1B, 0x20}, {0x1C, 0x22},
            {0x1D, EXPLODE}, {0x1E, FORGET_CHUNK}, {0x21, 0x2B}, {0x22, CHUNK}, {0x26, LOGIN}, {0x29, 0x33}, {0x2A, 0x34},
            {0x2B, 0x36}, {0x35, 0x45}, {0x36, POSITION}, {0x38, 0x4B}, {0x39, REMOVE_EFFECT}, {0x3B, 0x50},
            {0x44, SET_ENTITY_DATA}, {0x46, SET_ENTITY_MOTION}, {0x49, 0x66}, {0x4B, 0x69}, {0x57, 0x23},
            {0x59, UPDATE_ATTRIBUTES}, {0x5A, EFFECT}};
    private static final int[][] READS_1_14_4 = {{0x00, ADD_ENTITY}, {0x03, ADD_ENTITY}, {0x05, ADD_ENTITY}, {0x0B, 0x08},
            {0x0F, CHUNK_BLOCKS}, {0x12, PING}, {0x14, OldItems.CONTENT}, {0x16, OldItems.SLOT}, {0x1A, 0x20}, {0x1B, 0x22},
            {0x1C, EXPLODE}, {0x1D, FORGET_CHUNK}, {0x20, 0x2B}, {0x21, CHUNK}, {0x25, LOGIN}, {0x28, 0x33}, {0x29, 0x34},
            {0x2A, 0x36}, {0x34, 0x45}, {0x35, POSITION}, {0x37, 0x4B}, {0x38, REMOVE_EFFECT}, {0x3A, 0x50},
            {0x43, SET_ENTITY_DATA}, {0x45, SET_ENTITY_MOTION}, {0x48, 0x66}, {0x4A, 0x69}, {0x56, 0x23},
            {0x58, UPDATE_ATTRIBUTES}, {0x59, EFFECT}};
    /** What the bots send: the id here and there; the same in 1.15.2 and 1.14.4. */
    private static final int[][] WRITES_1_16_1 = {{TELEPORT_CONFIRM, 0x00}, {INTERACT, 0x0E}, {0x1B, 0x10}, {MOVE, 0x12},
            {MOVE_LOOK, 0x13}, {LOOK, 0x14}, {ON_GROUND, 0x15}, {0x28, 0x1B}, {PLAYER_COMMAND, 0x1C}, {PONG, 0x07},
            {0x34, 0x24}, {0x3C, 0x2B}, {USE_ITEM_ON, 0x2D}, {USE_ITEM, 0x2E}, {CLIENT_INFORMATION, 0x05},
            {CUSTOM_PAYLOAD, 0x0B}};
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {INTERACT, 0x0E}, {0x1B, 0x0F}, {MOVE, 0x11},
            {MOVE_LOOK, 0x12}, {LOOK, 0x13}, {ON_GROUND, 0x14}, {0x28, 0x1A}, {PLAYER_COMMAND, 0x1B}, {PONG, 0x07},
            {0x34, 0x23}, {0x3C, 0x2A}, {USE_ITEM_ON, 0x2C}, {USE_ITEM, 0x2D}, {CLIENT_INFORMATION, 0x05},
            {CUSTOM_PAYLOAD, 0x0B}};

    /** Of the biomes in a chunk, each a whole number; 1.14.4 has them behind the blocks. */
    private static final int BIOMES = 1024;
    private static final int BLOCKS = 4096;

    private WholeChunkClient(int[][] reads, int[][] writes, int playerType, int rocketType, int addMob) {
        super(reads, writes, playerType, rocketType, addMob);
    }

    static WholeChunkClient ofTheBots() {
        return Connection.BOTS == PROTOCOL_1_16_1 ? new WholeChunkClient(READS_1_16_1, WRITES_1_16_1, 105, 27, 0x02)
                : Connection.BOTS == PROTOCOL_1_15_2 ? new WholeChunkClient(READS_1_15_2, WRITES, 101, 27, 0x03)
                : new WholeChunkClient(READS_1_14_4, WRITES, 100, 26, 0x03);
    }

    @Override
    int has(Buf in) {
        if (Connection.BOTS == PROTOCOL_1_16_1) {
            in.readBoolean(); // whether it forgets the chunk's old light
        }
        return in.readVarInt();
    }

    @Override
    void biomes(Buf in) {
        if (Connection.BOTS != PROTOCOL_1_14_4) {
            in.skip(4 * BIOMES);
        }
    }

    @Override
    void container(Buf in, Buf out, int paletteBits) {
        if (Connection.BOTS == PROTOCOL_1_16_1) {
            super.container(in, out, paletteBits);
            return;
        }
        int bits = in.readUnsignedByte();
        out.writeByte(bits);
        if (bits <= paletteBits) {
            int palette = in.readVarInt();
            out.writeVarInt(palette);
            for (int i = 0; i < palette; i++) {
                out.writeVarInt(in.readVarInt());
            }
        }
        long[] data = new long[in.readVarInt()];
        for (int i = 0; i < data.length; i++) {
            data[i] = in.readLong();
        }
        int each = Long.SIZE / bits;
        for (int from = 0; from < BLOCKS; from += each) {
            long together = 0L;
            for (int i = 0; i < each && from + i < BLOCKS; i++) {
                together |= number(data, (from + i) * bits, bits) << i * bits;
            }
            out.writeLong(together);
        }
    }

    /** {@code BitStorage.get} up to 1.15.2. */
    private static long number(long[] data, int at, int bits) {
        int first = at / Long.SIZE;
        int behind = at % Long.SIZE;
        long number = data[first] >>> behind;
        if (behind + bits > Long.SIZE) {
            number |= data[first + 1] << Long.SIZE - behind;
        }
        return number & (1L << bits) - 1L;
    }

    /** Before 1.16 a click on an entity does not say whether the player sneaks. */
    @Override
    void write(int id, Buf payload, Wire to) throws IOException {
        super.write(id, id != INTERACT || Connection.BOTS == PROTOCOL_1_16_1 ? payload
                : Buf.wrap(payload.array(), payload.readerIndex(), payload.readable() - 1), to);
    }
}
