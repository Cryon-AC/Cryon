package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.buffer.ByteBufHelper;

/**
 * One stack as a 1.8 server writes it into a slot packet: short item id (-1 for none), byte count, short damage, NBT. The
 * NBT is told apart from another one ({@link #tag}) and searched for Knockback. Reused, so reading allocates nothing.
 */
final class WireStack {

    /** The most nested tags {@code NBTTagCompound} reads. */
    private static final int MAX_DEPTH = 512;
    private static final int SHORT = 2;
    private static final int LIST = 9;
    private static final int COMPOUND = 10;
    private static final int KNOCKBACK = 19;
    /** FNV-1a. */
    private static final long BASIS = 0xCBF29CE484222325L;
    private static final long PRIME = 0x100000001B3L;

    int id;
    int count;
    int damage;
    /** A hash of the NBT's bytes, without {@link #kept} ones. */
    long tag;
    /** The level of its Knockback, 0 without. */
    int knockback;

    /** Reads the stack at the reader index and leaves the index behind it. */
    void read(Object buf) {
        id = ByteBufHelper.readShort(buf);
        count = id < 0 ? 0 : ByteBufHelper.readByte(buf);
        damage = id < 0 ? 0 : ByteBufHelper.readShort(buf);
        tag = 0L;
        knockback = 0;
        if (id >= 0) {
            tag = BASIS;
            int from = ByteBufHelper.readerIndex(buf);
            int type = ByteBufHelper.readByte(buf);
            if (type != 0) {
                skip(buf, ByteBufHelper.readUnsignedShort(buf));
                if (type == COMPOUND) {
                    hash(buf, from);
                    readTag(buf);
                    return;
                }
                skipTag(buf, type, 0);
            }
            hash(buf, from);
        }
    }

    /** {@link #read}, or false if there is no stack to read. */
    boolean readable(Object buf) {
        try {
            read(buf);
            return true;
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    /** The stack's own compound. */
    private void readTag(Object buf) {
        for (int type = ByteBufHelper.readByte(buf); type != 0; type = ByteBufHelper.readByte(buf)) {
            int from = ByteBufHelper.readerIndex(buf) - 1;
            int name = ByteBufHelper.readUnsignedShort(buf);
            boolean enchantments = type == LIST && is(buf, name, "ench");
            boolean kept = kept(buf, name);
            skip(buf, name);
            if (enchantments) {
                readEnchantments(buf);
            } else {
                skipTag(buf, type, 1);
            }
            if (!kept) {
                hash(buf, from);
            }
        }
    }

    /**
     * {@code VV|} or {@code VB|}: what ViaVersion and ViaBackwards keep there of a newer server's stack, for the way
     * back. It holds the wear too, and is nothing to the client.
     */
    private static boolean kept(Object buf, int name) {
        int from = ByteBufHelper.readerIndex(buf);
        if (name < 3 || ByteBufHelper.getUnsignedByte(buf, from) != 'V'
                || ByteBufHelper.getUnsignedByte(buf, from + 2) != '|') {
            return false;
        }
        short whose = ByteBufHelper.getUnsignedByte(buf, from + 1);
        return whose == 'V' || whose == 'B';
    }

    /** {@code EnchantmentHelper.getEnchantmentLevel}: the level of the first entry with the enchantment's id. */
    private void readEnchantments(Object buf) {
        int each = ByteBufHelper.readByte(buf);
        boolean found = false;
        for (int n = ByteBufHelper.readInt(buf); n > 0; n--) {
            if (each != COMPOUND) {
                skipTag(buf, each, 2);
                continue;
            }
            int enchantment = -1;
            int level = 0;
            for (int type = ByteBufHelper.readByte(buf); type != 0; type = ByteBufHelper.readByte(buf)) {
                int name = ByteBufHelper.readUnsignedShort(buf);
                boolean isId = type == SHORT && is(buf, name, "id");
                boolean isLevel = type == SHORT && is(buf, name, "lvl");
                skip(buf, name);
                if (isId) {
                    enchantment = ByteBufHelper.readShort(buf);
                } else if (isLevel) {
                    level = ByteBufHelper.readShort(buf);
                } else {
                    skipTag(buf, type, 3);
                }
            }
            if (enchantment == KNOCKBACK && !found) {
                found = true;
                knockback = Math.max(0, level);
            }
        }
    }

    /** The next {@code length} bytes are {@code name}. */
    private static boolean is(Object buf, int length, String name) {
        if (length != name.length()) {
            return false;
        }
        int from = ByteBufHelper.readerIndex(buf);
        for (int i = 0; i < length; i++) {
            if (ByteBufHelper.getUnsignedByte(buf, from + i) != name.charAt(i)) {
                return false;
            }
        }
        return true;
    }

    /** Adds the bytes from {@code from} to the reader index to {@link #tag}. */
    private void hash(Object buf, int from) {
        long hash = tag;
        int to = ByteBufHelper.readerIndex(buf);
        for (int i = from; i < to; i++) {
            hash = (hash ^ ByteBufHelper.getUnsignedByte(buf, i)) * PRIME;
        }
        tag = hash;
    }

    private static void skipTag(Object buf, int type, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("NBT nested too deep");
        }
        switch (type) {
            case 1: // byte
                skip(buf, 1);
                break;
            case SHORT:
                skip(buf, 2);
                break;
            case 3: // int, float
            case 5:
                skip(buf, 4);
                break;
            case 4: // long, double
            case 6:
                skip(buf, 8);
                break;
            case 7: // byte array
                skip(buf, ByteBufHelper.readInt(buf));
                break;
            case 8: // string
                skip(buf, ByteBufHelper.readUnsignedShort(buf));
                break;
            case LIST:
                int each = ByteBufHelper.readByte(buf);
                for (int n = ByteBufHelper.readInt(buf); n > 0; n--) {
                    skipTag(buf, each, depth + 1);
                }
                break;
            case COMPOUND:
                for (int next = ByteBufHelper.readByte(buf); next != 0; next = ByteBufHelper.readByte(buf)) {
                    skip(buf, ByteBufHelper.readUnsignedShort(buf));
                    skipTag(buf, next, depth + 1);
                }
                break;
            case 11: // int array
                skip(buf, Math.multiplyExact(ByteBufHelper.readInt(buf), 4));
                break;
            default:
                throw new IllegalArgumentException("NBT type " + type);
        }
    }

    private static void skip(Object buf, int bytes) {
        ByteBufHelper.skipBytes(buf, bytes);
    }
}
