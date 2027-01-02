package com.rajozost.anticheat.live.net;

import java.util.Map;

/** 1.20.4's: items are NBT, attributes have names, and none of the player's reach, size, steps, falls or jumps. */
class NbtClient extends OlderClient {

    /** The protocol of 1.20.3 and 1.20.4. */
    static final int PROTOCOL = 765;

    /** What the server sends: the id there and here. */
    private static final int[][] READS = {{0x00, 0x00}, {0x01, ADD_ENTITY}, {0x05, 0x04}, {0x09, 0x08}, {0x0C, 0x0B},
            {0x13, OldItems.CONTENT}, {0x15, OldItems.SLOT}, {0x1B, 0x20}, {0x1D, 0x22}, {0x1E, EXPLODE}, {0x1F, 0x25}, {0x24, 0x2B},
            {0x25, CHUNK}, {0x29, LOGIN}, {0x2C, 0x33}, {0x2D, 0x34}, {0x2E, 0x36}, {0x33, 0x3B}, {0x3D, 0x45},
            {0x3E, POSITION}, {0x40, 0x4B}, {0x41, 0x4C}, {0x45, 0x50}, {0x47, 0x52}, {0x56, SET_ENTITY_DATA},
            {0x58, SET_ENTITY_MOTION}, {0x5B, 0x66}, {0x5D, 0x69}, {0x67, 0x74}, {0x6D, 0x23}, {0x6E, 0x7D},
            {0x71, UPDATE_ATTRIBUTES}, {0x72, 0x82}};
    /** What the bots send: the id here and there. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x0A, 0x07}, {0x19, 0x13}, {0x1B, 0x15},
            {MOVE, 0x17}, {MOVE_LOOK, 0x18}, {LOOK, 0x19}, {ON_GROUND, 0x1A}, {0x28, 0x21}, {PLAYER_COMMAND, 0x22},
            {0x2C, 0x24}, {0x34, 0x2C}, {0x3C, 0x33}, {USE_ITEM_ON, 0x35}, {USE_ITEM, 0x36}};

    private static final int PLAYER = 124;
    private static final int ROCKET = 38;
    private static final String SPEED = "generic.movement_speed";
    /** Up to 1.15.2. */
    private static final String SPEED_BEFORE = "generic.movementSpeed";
    /** 1.21.1's numbers of that and of armor, which the bots do not read. */
    private static final int SPEED_THERE = 21;
    private static final int ARMOR_THERE = 0;

    NbtClient() {
        this(READS, WRITES, PLAYER, ROCKET);
    }

    NbtClient(int[][] reads, int[][] writes, int playerType, int rocketType) {
        super(reads, writes, playerType, rocketType);
    }

    @Override
    int pose() {
        return super.pose() - 1;
    }

    @Override
    Buf before(Buf in) {
        Buf out = new Buf().writeVarInt(in.readVarInt());
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            String name = in.readString();
            boolean speed = name.endsWith(SPEED) || name.equals(SPEED_BEFORE);
            out.writeVarInt(speed ? SPEED_THERE : ARMOR_THERE).writeDouble(in.readDouble());
            OldItems.modifiers(in, out);
        }
        return out;
    }

    @Override
    int[] enchantments(Buf in) {
        if (!in.readBoolean()) {
            return null;
        }
        in.readVarInt();
        in.readByte();
        Map<String, Integer> has = Nbt.enchantments(in, namedRoots());
        return new int[] {has.getOrDefault("soul_speed", 0), has.getOrDefault("depth_strider", 0),
                has.getOrDefault("swift_sneak", 0)};
    }
}
