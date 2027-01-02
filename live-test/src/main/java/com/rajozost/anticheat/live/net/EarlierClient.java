package com.rajozost.anticheat.live.net;

import java.io.IOException;
import java.util.UUID;

/**
 * Before 1.20: no configuration phase, players come with a packet of their own, effects count from 1, and the
 * roots of its NBT have names.
 */
class EarlierClient extends NbtClient {

    static final int PROTOCOL = 762;
    /** The protocol of 1.19.1 and 1.19.2. */
    static final int PROTOCOL_1_19_2 = 760;
    private static final int PROTOCOL_1_19_3 = 761;
    private static final int PROTOCOL_1_19 = 759;

    static final int FORGET_CHUNK = 0x25;
    /** What it says as it joins, by the id in 1.21.11's play phase. */
    static final int CLIENT_INFORMATION = 0x0D;
    static final int CUSTOM_PAYLOAD = 0x15;

    /** What the server sends: the id there and here. */
    private static final int[][] READS = {{0x00, 0x00}, {0x01, ADD_ENTITY}, {0x03, ADD_ENTITY}, {0x06, 0x04}, {0x0A, 0x08},
            {0x12, OldItems.CONTENT}, {0x14, OldItems.SLOT}, {0x1A, 0x20}, {0x1C, 0x22}, {0x1D, EXPLODE},
            {0x1E, FORGET_CHUNK}, {0x23, 0x2B}, {0x24, CHUNK}, {0x28, LOGIN}, {0x2B, 0x33}, {0x2C, 0x34}, {0x2D, 0x36}, {0x32, 0x3B}, {0x3B, 0x45},
            {0x3C, POSITION}, {0x3E, 0x4B}, {0x3F, REMOVE_EFFECT}, {0x41, 0x50}, {0x43, SECTION_BLOCKS},
            {0x52, SET_ENTITY_DATA}, {0x54, SET_ENTITY_MOTION}, {0x57, 0x66}, {0x59, 0x69}, {0x68, 0x23},
            {0x6A, UPDATE_ATTRIBUTES}, {0x6C, EFFECT}};
    private static final int[][] READS_1_19_2 = {{0x00, ADD_ENTITY}, {0x02, ADD_ENTITY}, {0x05, 0x04}, {0x09, 0x08},
            {0x11, OldItems.CONTENT}, {0x13, OldItems.SLOT}, {0x19, 0x20}, {0x1A, 0x22}, {0x1B, EXPLODE},
            {0x1C, FORGET_CHUNK}, {0x20, 0x2B}, {0x21, CHUNK}, {0x25, LOGIN}, {0x28, 0x33}, {0x29, 0x34}, {0x2A, 0x36}, {0x2F, 0x3B}, {0x38, 0x45},
            {0x39, POSITION}, {0x3B, 0x4B}, {0x3C, REMOVE_EFFECT}, {0x3E, 0x50}, {0x40, SECTION_BLOCKS},
            {0x50, SET_ENTITY_DATA}, {0x52, SET_ENTITY_MOTION}, {0x55, 0x66}, {0x57, 0x69}, {0x66, 0x23},
            {0x68, UPDATE_ATTRIBUTES}, {0x69, EFFECT}};
    /** What the bots send: the id here and there, the same in both. */
    private static final int[][] WRITES = {{TELEPORT_CONFIRM, 0x00}, {0x19, 0x10}, {0x1B, 0x12}, {MOVE, 0x14},
            {MOVE_LOOK, 0x15}, {LOOK, 0x16}, {ON_GROUND, 0x17}, {0x28, 0x1D}, {PLAYER_COMMAND, 0x1E}, {0x2C, 0x20},
            {0x34, 0x28}, {0x3C, 0x2F}, {USE_ITEM_ON, 0x31}, {USE_ITEM, 0x32}, {CLIENT_INFORMATION, 0x08}, {CUSTOM_PAYLOAD, 0x0D}};

    /** Entity types. */
    private static final int PLAYER = 122;
    private static final int ROCKET = 37;
    private static final int PLAYER_1_19_2 = 116;
    private static final int ROCKET_1_19_2 = 30;

    private final int addPlayer;
    /** Before 1.19.3 the entity data had no kind for a long number (the third since), and one less for blocks. */
    private final boolean longs;

    EarlierClient(int[][] reads, int[][] writes, int playerType, int rocketType, int addPlayer, boolean longs) {
        super(reads, writes, playerType, rocketType);
        this.addPlayer = addPlayer;
        this.longs = longs;
    }

    static EarlierClient ofTheBots() {
        return Connection.BOTS == PROTOCOL ? new EarlierClient(READS, WRITES, PLAYER, ROCKET, 0x03, true)
                : Connection.BOTS == PROTOCOL_1_19_2
                ? new EarlierClient(READS_1_19_2, WRITES, PLAYER_1_19_2, ROCKET_1_19_2, 0x02, false)
                : Connection.BOTS == ConfirmingClient.PROTOCOL ? new ConfirmingClient()
                : Connection.BOTS < ConfirmingClient.PROTOCOL ? WholeChunkClient.ofTheBots() : UncountedClient.ofTheBots();
    }

    /** Its login: the name, up to 1.19.2 no key for its chat, that it has an id, and that; before 1.19 the name alone. */
    static Buf start(String name, UUID id) {
        Buf login = new Buf().writeString(name);
        if (Connection.BOTS < PROTOCOL_1_19) {
            return login;
        }
        if (Connection.BOTS < PROTOCOL_1_19_3) {
            login.writeBoolean(false);
        }
        return login.writeBoolean(true).writeUuid(id);
    }

    /** {@code ClientPacketListener.handleLogin}. */
    @Override
    void joined(Wire to) throws IOException {
        to.write(there(CUSTOM_PAYLOAD), new Buf().writeString("minecraft:brand").writeString("vanilla"));
        Buf settings = new Buf().writeString("en_us").writeByte(4).writeVarInt(0).writeBoolean(true).writeByte(0x7F)
                .writeVarInt(1);
        if (Connection.BOTS >= UncountedClient.PROTOCOL_1_17_1) {
            settings.writeBoolean(false); // whether its texts are filtered
        }
        if (Connection.BOTS >= UncountedClient.PROTOCOL_1_18) {
            settings.writeBoolean(true); // whether the server may list it
        }
        to.write(there(CLIENT_INFORMATION), settings);
    }

    @Override
    boolean namedRoots() {
        return true;
    }

    /** As a 1.20.1 client numbers it, with which {@link #pose} is compared. */
    @Override
    int kind(int serializer) {
        return longs || serializer < 2 ? serializer : serializer < 14 ? serializer + 1 : serializer + 2;
    }

    @Override
    Buf read(int id, Buf in) {
        switch (id) {
            case ADD_ENTITY:
                return wire() == addPlayer ? player(in) : super.read(id, in);
            case SECTION_BLOCKS: {
                Buf out = new Buf().writeLong(in.readLong());
                in.readBoolean(); // whether their light follows
                return out.writeBytes(in.array(), in.readerIndex(), in.readable());
            }
            case FORGET_CHUNK: {
                // The x first; since 1.20.2 the two are one long number.
                int x = in.readInt();
                return new Buf().writeInt(in.readInt()).writeInt(x);
            }
            case EXPLODE:
                return super.read(id, longs ? in : exact(in));
            case EFFECT:
            case REMOVE_EFFECT: {
                Buf out = new Buf().writeVarInt(in.readVarInt()).writeVarInt(in.readVarInt() - 1);
                return out.writeBytes(in.array(), in.readerIndex(), in.readable());
            }
            default:
                return super.read(id, in);
        }
    }

    /** Where an explosion is, in short numbers until 1.19.3. */
    private static Buf exact(Buf in) {
        Buf out = new Buf().writeDouble(in.readFloat()).writeDouble(in.readFloat()).writeDouble(in.readFloat());
        return out.writeBytes(in.array(), in.readerIndex(), in.readable());
    }

    /** {@code ClientboundAddPlayerPacket}. */
    private Buf player(Buf in) {
        int entity = in.readVarInt();
        spawned(entity, true);
        return doubles(in, new Buf().writeVarInt(entity).writeUuid(in.readUuid()).writeVarInt(PLAYER_HERE), 3)
                .writeByte(0).writeByte(0).writeByte(0).writeByte(0).writeVarInt(0);
    }
}
