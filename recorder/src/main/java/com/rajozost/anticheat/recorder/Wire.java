package com.rajozost.anticheat.recorder;

import io.netty.buffer.ByteBuf;

import java.nio.charset.StandardCharsets;

/** The 1.8 protocol's types, read at the reader index. */
final class Wire {

    private static final int MAX_DEPTH = 512;
    private static final int LIST = 9;
    private static final int COMPOUND = 10;

    private Wire() {
    }

    static int varInt(ByteBuf buf) {
        return (int) varLong(buf);
    }

    static long varLong(ByteBuf buf) {
        long value = 0L;
        for (int shift = 0; shift < 70; shift += 7) {
            byte part = buf.readByte();
            value |= (part & 0x7FL) << shift;
            if (part >= 0) {
                return value;
            }
        }
        throw new IllegalArgumentException("var-int too long");
    }

    static String string(ByteBuf buf) {
        int length = varInt(buf);
        String text = buf.toString(buf.readerIndex(), length, StandardCharsets.UTF_8);
        buf.skipBytes(length);
        return text;
    }

    /** A block position: x 26 bits, y 12, z 26. */
    static int x(long block) {
        return (int) (block >> 38);
    }

    static int y(long block) {
        return (int) (block << 26 >> 52);
    }

    static int z(long block) {
        return (int) (block << 38 >> 38);
    }

    /**
     * An item stack as {@code id << 16 | damage}, or -1 for none. What else the item carries (its name, lore, a book's
     * pages) is passed over and never read.
     */
    static int stack(ByteBuf buf) {
        int id = buf.readShort();
        if (id < 0) {
            return -1;
        }
        buf.skipBytes(1);
        int damage = buf.readUnsignedShort();
        int tag = buf.readByte();
        if (tag != 0) {
            buf.skipBytes(buf.readUnsignedShort());
            skipTag(buf, tag, 0);
        }
        return id << 16 | damage;
    }

    private static void skipTag(ByteBuf buf, int type, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("NBT nested too deep");
        }
        switch (type) {
            case 1: // byte
                buf.skipBytes(1);
                break;
            case 2: // short
                buf.skipBytes(2);
                break;
            case 3: // int, float
            case 5:
                buf.skipBytes(4);
                break;
            case 4: // long, double
            case 6:
                buf.skipBytes(8);
                break;
            case 7: // byte array
                buf.skipBytes(buf.readInt());
                break;
            case 8: // string
                buf.skipBytes(buf.readUnsignedShort());
                break;
            case LIST:
                skipList(buf, depth);
                break;
            case COMPOUND:
                for (int next = buf.readByte(); next != 0; next = buf.readByte()) {
                    buf.skipBytes(buf.readUnsignedShort());
                    skipTag(buf, next, depth + 1);
                }
                break;
            case 11: // int array
                buf.skipBytes(Math.multiplyExact(buf.readInt(), 4));
                break;
            default:
                throw new IllegalArgumentException("NBT type " + type);
        }
    }

    private static void skipList(ByteBuf buf, int depth) {
        int each = buf.readByte();
        int count = buf.readInt();
        if (each == 0) {
            return; // an empty list; a count here would only loop
        }
        for (int i = 0; i < count; i++) {
            skipTag(buf, each, depth + 1);
        }
    }

    /**
     * Moves through an entity's metadata to the value at {@code index}: true if it is there, with the reader index on it;
     * false with the metadata read to its end. A header byte is {@code type << 5 | index}; 0x7F ends the list.
     */
    static boolean toMetadata(ByteBuf buf, int type, int index) {
        for (int header = buf.readUnsignedByte(); header != 0x7F; header = buf.readUnsignedByte()) {
            if (header == (type << 5 | index)) {
                return true;
            }
            skipValue(buf, header >> 5);
        }
        return false;
    }

    private static void skipValue(ByteBuf buf, int type) {
        switch (type) {
            case 0:
                buf.skipBytes(1);
                break;
            case 1:
                buf.skipBytes(2);
                break;
            case 2:
            case 3:
                buf.skipBytes(4);
                break;
            case 4:
                buf.skipBytes(varInt(buf));
                break;
            case 5:
                stack(buf);
                break;
            default:
                buf.skipBytes(12);
                break;
        }
    }
}
