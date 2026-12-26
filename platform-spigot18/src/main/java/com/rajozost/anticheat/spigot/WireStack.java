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

    int id;
    int count;
    int damage;
    /** A hash of the NBT's bytes. */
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
            int from = ByteBufHelper.readerIndex(buf);
            int type = ByteBufHelper.readByte(buf);
            if (type != 0) {
                skip(buf, ByteBufHelper.readUnsignedShort(buf));
                if (type == COMPOUND) {
                    readTag(buf);
                } else {
                    skipTag(buf, type, 0);
                }
            }
            tag = hash(buf, from, ByteBufHelper.readerIndex(buf));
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
            int name = ByteBufHelper.readUnsignedShort(buf);
            boolean enchantments = type == LIST && is(buf, name, "ench");
            skip(buf, name);
            if (enchantments) {
                readEnchantments(buf);
            } else {
                skipTag(buf, type, 1);
            }
        }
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

    private static long hash(Object buf, int from, int to) {
        long hash = 0xCBF29CE484222325L; // FNV-1a
        for (int i = from; i < to; i++) {
            hash = (hash ^ ByteBufHelper.getUnsignedByte(buf, i)) * 0x100000001B3L;
        }
        return hash;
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
