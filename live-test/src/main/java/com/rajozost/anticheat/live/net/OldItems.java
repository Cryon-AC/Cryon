package com.rajozost.anticheat.live.net;

import java.io.IOException;
import java.util.UUID;
import java.util.function.Function;

/**
 * What a client of 1.20.6 has in its items that later ones have elsewhere: the enchantments of its armor, which it reads
 * itself, and where it stands when it uses one.
 */
public final class OldItems {

    /** The bots' ids of the packets that carry its armor. */
    public static final int CONTENT = 0x12;
    public static final int SLOT = 0x14;

    /** Slots of its own window. */
    public static final int CHEST = 6;
    public static final int LEGGINGS = 7;
    public static final int BOOTS = 8;

    /** {@code DataComponents} by number. */
    private static final int CUSTOM_DATA = 0;
    private static final int DAMAGE = 3;
    private static final int UNBREAKABLE = 4;
    private static final int CUSTOM_NAME = 5;
    private static final int LORE = 7;
    private static final int ENCHANTMENTS = 9;
    /** {@code Enchantments} by number. */
    private static final int DEPTH_STRIDER = 8;
    private static final int SOUL_SPEED = 11;
    private static final int SWIFT_SNEAK = 12;

    private static final int[] NONE = new int[3];
    private static final UUID SPRINTING = UUID.fromString("662a6b8d-da3e-4c1c-8813-96ea6097278d");
    /** 1.21.1's number of each attribute of 1.20.6. */
    private static final int[] ATTRIBUTES = {0, 1, 2, 3, 4, 5, 6, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 21, 23, 24, 26, 27};

    private OldItems() {
    }

    /**
     * The chest, leggings and boots of its own window: how many of the three follow, then for each the slot, whether it
     * wears something there, and the levels of Soul Speed, Depth Strider and Swift Sneak.
     */
    static Buf armor(boolean content, Buf in, Function<Buf, int[]> item) {
        int window = in.readUnsignedByte();
        in.readVarInt();
        int from = content ? 0 : in.readUnsignedShort();
        int slots = content ? in.readVarInt() : 1;
        Buf found = new Buf();
        int count = 0;
        for (int slot = from; slot < from + slots && slot <= BOOTS && window == 0; slot++) {
            int[] levels = item.apply(in);
            if (slot >= CHEST) {
                count++;
                found.writeVarInt(slot).writeBoolean(levels != null);
                for (int level : levels == null ? NONE : levels) {
                    found.writeVarInt(level);
                }
            }
        }
        return new Buf().writeVarInt(count).writeBytes(found.array(), 0, found.readable());
    }

    /** The three levels of an item, null for none. */
    static int[] enchantments(Buf in) {
        int[] levels = new int[3];
        if (in.readVarInt() == 0) {
            return null;
        }
        in.readVarInt();
        int added = in.readVarInt();
        int removed = in.readVarInt();
        for (int i = 0; i < added; i++) {
            int type = in.readVarInt();
            if (type == DAMAGE) {
                in.readVarInt();
            } else if (type == UNBREAKABLE) {
                in.readBoolean();
            } else if (type == CUSTOM_DATA || type == CUSTOM_NAME) {
                Nbt.skip(in, false);
            } else if (type == LORE) {
                for (int n = in.readVarInt(); n > 0; n--) {
                    Nbt.skip(in, false);
                }
            } else if (type == ENCHANTMENTS) {
                for (int n = in.readVarInt(); n > 0; n--) {
                    int enchantment = in.readVarInt();
                    int level = in.readVarInt();
                    int at = enchantment == SOUL_SPEED ? 0 : enchantment == DEPTH_STRIDER ? 1
                            : enchantment == SWIFT_SNEAK ? 2 : -1;
                    if (at >= 0) {
                        levels[at] = level;
                    }
                }
                in.readBoolean();
            } else {
                throw new IllegalStateException("an item with component " + type);
            }
        }
        for (int i = 0; i < removed; i++) {
            in.readVarInt();
        }
        return levels;
    }

    /** The packet of a client's attributes as 1.21.1 has it. */
    static Buf attributes(Buf in) {
        Buf out = new Buf().writeVarInt(in.readVarInt());
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            out.writeVarInt(ATTRIBUTES[in.readVarInt()]).writeDouble(in.readDouble());
            modifiers(in, out);
        }
        return out;
    }

    /** Those of one attribute. */
    static void modifiers(Buf in, Buf out) {
        int count = in.readVarInt();
        out.writeVarInt(count);
        for (int i = 0; i < count; i++) {
            UUID id = in.readUuid();
            out.writeString(SPRINTING.equals(id) ? "minecraft:sprinting" : id.toString()).writeDouble(in.readDouble())
                    .writeVarInt(in.readVarInt());
        }
    }

    /**
     * {@code MultiPlayerGameMode.useItem}: where it stands and looks goes first, not with the item. The bots write their
     * place after the packet. 1.16.5 sends the item alone.
     */
    static Buf use(Buf in, int moveLook, Dialect.Wire to) throws IOException {
        Buf out = new Buf().writeVarInt(in.readVarInt()).writeVarInt(in.readVarInt());
        if (Connection.BOTS < UncountedClient.PROTOCOL_1_17_1) {
            return out;
        }
        float yaw = in.readFloat();
        float pitch = in.readFloat();
        to.write(moveLook, new Buf().writeDouble(in.readDouble()).writeDouble(in.readDouble()).writeDouble(in.readDouble())
                .writeFloat(yaw).writeFloat(pitch).writeBoolean(in.readBoolean()));
        return out;
    }
}
