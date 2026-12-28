package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;

import java.util.UUID;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Packets of 1.7.10 (protocol 5) read into the 1.8 layout {@link Bot} handles, and its chunk and block packets. */
final class LegacyPackets {

    /** {@code S08} keeps its own layout: the eye's height, a ground flag instead of relative axes. */
    static final int TELEPORT = 0x108;
    static final int CHUNK = 0x121;
    static final int MULTI_BLOCK = 0x122;
    static final int BLOCK = 0x123;
    static final int CHUNK_BULK = 0x126;

    private static final int SECTION = 4096;

    private LegacyPackets() {
    }

    /** The id {@link Bot#handle} (or {@link LegacyBot#handle}) knows it by, or -1 if no bot needs it. */
    static int id18(int id) {
        switch (id) {
            case 0x08:
                return TELEPORT;
            case 0x21:
                return CHUNK;
            case 0x22:
                return MULTI_BLOCK;
            case 0x23:
                return BLOCK;
            case 0x26:
                return CHUNK_BULK;
            case 0x01: case 0x02: case 0x04: case 0x06: case 0x07: case 0x09: case 0x0C: case 0x0F: case 0x12:
            case 0x13: case 0x15: case 0x16: case 0x17: case 0x18: case 0x1A: case 0x1C: case 0x1D: case 0x1E:
            case 0x20: case 0x27: case 0x2B: case 0x2D: case 0x2E: case 0x2F: case 0x30: case 0x32: case 0x39:
                return id;
            default:
                return -1;
        }
    }

    /** Everything but the ones above {@code 0x100}. */
    static Buf to18(int id, Buf in) {
        Buf out = new Buf();
        switch (id) {
            case 0x04: // Entity Equipment: only whether there is an item
                return out.writeVarInt(in.readInt()).writeShort(in.readShort()).writeShort(in.readShort());
            case 0x06:
                return out.writeFloat(in.readFloat()).writeVarInt(in.readShort());
            case 0x0C:
                return spawnPlayer(in, out);
            case 0x0F:
                out.writeVarInt(in.readVarInt());
                out.writeBytes(in.array(), in.readerIndex(), 1 + 12 + 3 + 6);
                in.skip(1 + 12 + 3 + 6);
                return metadata(in, out);
            case 0x12:
                return out.writeVarInt(in.readInt()).writeShort(in.readShort()).writeShort(in.readShort())
                        .writeShort(in.readShort());
            case 0x13: {
                int n = in.readUnsignedByte();
                out.writeVarInt(n);
                for (int i = 0; i < n; i++) {
                    out.writeVarInt(in.readInt());
                }
                return out;
            }
            case 0x15: case 0x16: case 0x17: case 0x18:
                out.writeVarInt(in.readInt());
                return rest(in, out).writeBoolean(true); // 1.7 is told no ground flag
            case 0x1C:
                return metadata(in, out.writeVarInt(in.readInt()));
            case 0x1D: case 0x1E:
                return rest(in, out.writeVarInt(in.readInt()));
            case 0x20:
                return properties(in, out);
            case 0x2D: { // Open Window: a number for the type
                out.writeByte(in.readUnsignedByte()).writeString("legacy:" + in.readUnsignedByte());
                return out.writeString(in.readString()).writeByte(in.readUnsignedByte());
            }
            case 0x2F:
                return item(in, out.writeByte(in.readByte()).writeShort(in.readShort()));
            case 0x30: {
                int window = in.readUnsignedByte();
                int n = in.readShort();
                out.writeByte(window).writeShort(n);
                for (int i = 0; i < n; i++) {
                    item(in, out);
                }
                return out;
            }
            default: // 0x01, 0x02, 0x07, 0x09, 0x1A, 0x27, 0x2B, 0x2E, 0x32, 0x39: as far as Bot reads them, the same
                return in;
        }
    }

    private static Buf rest(Buf in, Buf out) {
        out.writeBytes(in.array(), in.readerIndex(), in.readable());
        return out;
    }

    private static Buf spawnPlayer(Buf in, Buf out) {
        out.writeVarInt(in.readVarInt()).writeUuid(UUID.fromString(in.readString()));
        in.readString(); // its name: the bots know each other's by UUID
        for (int n = in.readVarInt(); n > 0; n--) {
            in.readString();
            in.readString();
            in.readString();
        }
        out.writeBytes(in.array(), in.readerIndex(), 12 + 2 + 2);
        in.skip(12 + 2 + 2);
        return metadata(in, out);
    }

    /** The entries the bots read; an item is left out. */
    private static Buf metadata(Buf in, Buf out) {
        while (true) {
            int header = in.readUnsignedByte();
            if (header == 0x7F) {
                return out.writeByte(header);
            }
            int size;
            switch (header >> 5) {
                case 0:
                    size = 1;
                    break;
                case 1:
                    size = 2;
                    break;
                case 2:
                case 3:
                    size = 4;
                    break;
                case 4:
                    out.writeByte(header).writeString(in.readString());
                    continue;
                case 5:
                    item(in, new Buf());
                    continue;
                default:
                    in.skip(12);
                    continue;
            }
            out.writeByte(header).writeBytes(in.array(), in.readerIndex(), size);
            in.skip(size);
        }
    }

    /** An item without its NBT (a length and compressed bytes, or -1). */
    private static Buf item(Buf in, Buf out) {
        int id = in.readShort();
        if (id < 0) {
            return out.writeShort(-1);
        }
        int count = in.readByte();
        int damage = in.readShort();
        int nbt = in.readShort();
        if (nbt > 0) {
            in.skip(nbt);
        }
        return out.writeItem(id, count, damage);
    }

    private static Buf properties(Buf in, Buf out) {
        out.writeVarInt(in.readInt());
        int n = in.readInt();
        out.writeInt(n);
        for (int i = 0; i < n; i++) {
            out.writeString(in.readString()).writeDouble(in.readDouble());
            int modifiers = in.readShort();
            out.writeVarInt(modifiers).writeBytes(in.array(), in.readerIndex(), modifiers * 25);
            in.skip(modifiers * 25);
        }
        return out;
    }

    // ---- chunks ------------------------------------------------------------------------------------------------

    static void chunk(Buf in, ClientWorld world) {
        int cx = in.readInt();
        int cz = in.readInt();
        boolean full = in.readBoolean();
        int mask = in.readUnsignedShort();
        int add = in.readUnsignedShort();
        int size = in.readInt();
        if (full && mask == 0) {
            world.removeColumn(cx, cz);
            return;
        }
        // Whether there is sky light does not matter: it comes after everything read here.
        column(inflate(in, size), 0, world, cx, cz, full, mask, add);
    }

    static void bulk(Buf in, ClientWorld world) {
        int count = in.readShort();
        int size = in.readInt();
        boolean sky = in.readBoolean();
        byte[] data = inflate(in, size);
        int at = 0;
        for (int i = 0; i < count; i++) {
            int cx = in.readInt();
            int cz = in.readInt();
            int mask = in.readUnsignedShort();
            int add = in.readUnsignedShort();
            column(data, at, world, cx, cz, true, mask, add);
            at += Integer.bitCount(mask) * (SECTION + SECTION / 2 * (sky ? 3 : 2)) + Integer.bitCount(add) * SECTION / 2
                    + 256;
        }
    }

    /** Every section's block ids, then every section's data nibbles; no 1.8 block needs the additional ids. */
    private static void column(byte[] data, int at, ClientWorld world, int cx, int cz, boolean full, int mask, int add) {
        if (add != 0) {
            throw new IllegalStateException("block ids over 255 in chunk " + cx + "," + cz);
        }
        char[][] sections = full ? new char[16][] : world.column(cx, cz);
        int meta = at + Integer.bitCount(mask) * SECTION;
        for (int s = 0; s < 16; s++) {
            if ((mask & 1 << s) == 0) {
                continue;
            }
            char[] blocks = new char[SECTION];
            for (int i = 0; i < SECTION; i++) {
                int nibble = data[meta + (i >> 1)] >> ((i & 1) << 2) & 15;
                blocks[i] = (char) ((data[at + i] & 0xFF) << 4 | nibble);
            }
            sections[s] = blocks;
            at += SECTION;
            meta += SECTION / 2;
        }
        world.putColumn(cx, cz, sections);
    }

    private static byte[] inflate(Buf in, int size) {
        Inflater inflater = new Inflater();
        inflater.setInput(in.array(), in.readerIndex(), size);
        in.skip(size);
        byte[] out = new byte[1 << 16];
        int n = 0;
        try {
            while (!inflater.finished()) {
                if (n == out.length) {
                    out = java.util.Arrays.copyOf(out, 2 * n);
                }
                int read = inflater.inflate(out, n, out.length - n);
                if (read == 0 && inflater.needsInput()) {
                    break;
                }
                n += read;
            }
        } catch (DataFormatException e) {
            throw new IllegalStateException("chunk data", e);
        } finally {
            inflater.end();
        }
        return java.util.Arrays.copyOf(out, n);
    }

    static void multiBlock(Buf in, ClientWorld world) {
        int cx = in.readInt();
        int cz = in.readInt();
        int n = in.readShort();
        in.readInt(); // size
        for (int i = 0; i < n; i++) {
            int at = in.readUnsignedShort();
            world.set((cx << 4) + (at >> 12 & 15), at & 255, (cz << 4) + (at >> 8 & 15), in.readUnsignedShort());
        }
    }

    static void block(Buf in, ClientWorld world) {
        int x = in.readInt();
        int y = in.readUnsignedByte();
        int z = in.readInt();
        int id = in.readVarInt();
        world.set(x, y, z, id << 4 | in.readUnsignedByte() & 15);
    }
}
