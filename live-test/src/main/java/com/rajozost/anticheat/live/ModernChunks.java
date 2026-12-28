package com.rajozost.anticheat.live;

import com.rajozost.anticheat.live.net.Buf;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Reads the chunk and block-change packets of 1.12.2, 1.16.5, 1.20.1 and 1.21.4 into a {@link ClientWorld} (1.8
 * states, {@code id << 4 | meta}). 1.12 states are already 1.8 states; 1.13+ global state ids go through the release's
 * table ({@code modern-blocks/<release>.tsv}, generated from the vanilla data report by
 * {@code live-test/tools/modern_blocks.py}): air, water and lava levels, chests, ladders, slabs, stairs, carpet and the common full blocks are named,
 * every other state is read as stone (a full cube). Formats: 1.12 sections with values spanning longs; 1.16 values
 * packed per long, heightmaps NBT and biomes before the sections; 1.18+ every section with a block count, a block
 * paletted container (0 bits: one value) and a biome container.
 */
final class ModernChunks {

    private final int protocol;
    /** 1.13+ global state id to 1.8 state; null for 1.12 (the same ids). */
    private final char[] table;
    /** States read as stone because the table does not name them (for the report). */
    int unknownStates;

    ModernChunks(int protocol) {
        this.protocol = protocol;
        String release = protocol == ModernBot.V1_16_5 ? "1.16.5" : protocol == ModernBot.V1_20_1 ? "1.20.1"
                : protocol == ModernBot.V1_21_4 ? "1.21.4" : null;
        table = release == null ? null : load(release);
    }

    private static char[] load(String release) {
        char[] t = new char[1 << 15];
        Arrays.fill(t, (char) (1 << 4));
        try (InputStream in = ModernChunks.class.getResourceAsStream("/modern-blocks/" + release + ".tsv")) {
            if (in == null) {
                throw new IllegalStateException("no block table for " + release);
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = r.readLine()) != null) {
                if (line.isEmpty() || line.charAt(0) == '#') {
                    continue;
                }
                int sp = line.indexOf(' ');
                t[Integer.parseInt(line.substring(0, sp))] = (char) Integer.parseInt(line.substring(sp + 1));
            }
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return t;
    }

    char legacy(int state) {
        if (table == null) {
            return (char) state;
        }
        if (state < 0 || state >= table.length) {
            unknownStates++;
            return (char) (1 << 4);
        }
        return table[state];
    }

    // ---- chunk data ------------------------------------------------------------------------------------------------

    void chunk(Buf in, ClientWorld world) {
        int cx = in.readInt();
        int cz = in.readInt();
        if (DEBUG) {
            System.out.println("      chunk " + protocol + " " + cx + "," + cz);
        }
        if (protocol == ModernBot.V1_12_2) {
            chunk12(in, world, cx, cz);
        } else if (protocol == ModernBot.V1_16_5) {
            chunk16(in, world, cx, cz);
        } else {
            chunk18(in, world, cx, cz);
        }
    }

    private void chunk12(Buf in, ClientWorld world, int cx, int cz) {
        boolean full = in.readBoolean();
        int mask = in.readVarInt();
        in.readVarInt(); // size
        char[][] c = full ? new char[16][] : world.column(cx, cz);
        for (int s = 0; s < 16; s++) {
            if ((mask & (1 << s)) == 0) {
                continue;
            }
            int bits = in.readUnsignedByte();
            int[] palette = palette(in, bits <= 8);
            char[] sec = new char[4096];
            long[] data = longs(in);
            for (int i = 0; i < 4096; i++) {
                int v = spanning(data, bits, i);
                sec[i] = legacy(palette != null ? palette[v] : v);
            }
            in.skip(2048 + 2048); // block light, sky light (overworld)
            c[s] = sec;
        }
        world.putColumn(cx, cz, c);
    }

    private void chunk16(Buf in, ClientWorld world, int cx, int cz) {
        boolean full = in.readBoolean();
        int mask = in.readVarInt();
        Nbt.skip(in, true); // heightmaps
        if (full) {
            int n = in.readVarInt();
            for (int i = 0; i < n; i++) {
                in.readVarInt();
            }
        }
        in.readVarInt(); // size
        char[][] c = full ? new char[16][] : world.column(cx, cz);
        for (int s = 0; s < 16; s++) {
            if ((mask & (1 << s)) == 0) {
                continue;
            }
            in.readShort(); // non-air count
            int bits = in.readUnsignedByte();
            int[] palette = bits <= 8 ? palette(in, true) : null;
            long[] data = longs(in);
            c[s] = packed(data, bits, palette);
        }
        world.putColumn(cx, cz, c);
    }

    private void chunk18(Buf in, ClientWorld world, int cx, int cz) {
        Nbt.skip(in, protocol < ModernBot.V1_21_4); // heightmaps (1.20.2+: no root name)
        int size = in.readVarInt();
        int end = in.readerIndex() + size;
        char[][] c = new char[16][];
        int s = 0;
        while (in.readerIndex() < end && s < 16) {
            in.readShort(); // non-air count
            int bits = in.readUnsignedByte();
            if (bits == 0) {
                char v = legacy(in.readVarInt());
                in.readVarInt(); // no data
                if (v != 0) {
                    char[] sec = new char[4096];
                    Arrays.fill(sec, v);
                    c[s] = sec;
                }
            } else {
                int[] palette = bits <= 8 ? palette(in, true) : null;
                c[s] = packed(longs(in), bits, palette);
            }
            skipBiomes(in);
            s++;
        }
        in.skip(end - in.readerIndex());
        world.putColumn(cx, cz, c);
    }

    private static void skipBiomes(Buf in) {
        int bits = in.readUnsignedByte();
        if (bits == 0) {
            in.readVarInt();
        } else if (bits <= 3) {
            palette(in, true);
        }
        longs(in);
    }

    private char[] packed(long[] data, int bits, int[] palette) {
        char[] sec = new char[4096];
        int perLong = 64 / bits;
        long mask = (1L << bits) - 1L;
        for (int i = 0; i < 4096; i++) {
            int v = (int) ((data[i / perLong] >>> ((i % perLong) * bits)) & mask);
            sec[i] = legacy(palette != null ? palette[v] : v);
        }
        return sec;
    }

    private static int spanning(long[] data, int bits, int i) {
        long mask = (1L << bits) - 1L;
        int bit = i * bits;
        int start = bit >> 6;
        int end = ((i + 1) * bits - 1) >> 6;
        int off = bit & 63;
        long v = data[start] >>> off;
        if (start != end) {
            v |= data[end] << (64 - off);
        }
        return (int) (v & mask);
    }

    private static int[] palette(Buf in, boolean present) {
        int n = in.readVarInt();
        int[] p = new int[n];
        for (int i = 0; i < n; i++) {
            p[i] = in.readVarInt();
        }
        return present && n > 0 ? p : null;
    }

    private static long[] longs(Buf in) {
        int n = in.readVarInt();
        long[] l = new long[n];
        for (int i = 0; i < n; i++) {
            l[i] = in.readLong();
        }
        return l;
    }

    // ---- block changes -----------------------------------------------------------------------------------------

    /** Block Update: a position (1.14+ layout from 1.16) and a state. */
    private static final boolean DEBUG = Boolean.getBoolean("live.humans.blocks");

    void blockUpdate(Buf in, ClientWorld world) {
        int[] pos = position(in.readLong());
        int st = in.readVarInt();
        world.set(pos[0], pos[1], pos[2], legacy(st));
        if (DEBUG) {
            System.out.println("      block " + protocol + " " + pos[0] + "," + pos[1] + "," + pos[2] + " = " + st + " -> " + legacy(st));
        }
    }

    int[] position(long v) {
        if (protocol >= ModernBot.V1_16_5) {
            return new int[] {(int) (v >> 38), (int) (v << 52 >> 52), (int) (v << 26 >> 38)};
        }
        return new int[] {(int) (v >> 38), (int) ((v >> 26) & 0xFFF), (int) (v << 38 >> 38)};
    }

    /** Multi Block Change (1.12: the 1.8 layout) or Section Blocks Update (1.16.2+: section position, packed longs). */
    void multiBlock(Buf in, ClientWorld world) {
        if (protocol == ModernBot.V1_12_2) {
            world.multiBlockChange(in);
            return;
        }
        long sp = in.readLong();
        int sx = (int) (sp >> 42);
        int sy = (int) (sp << 44 >> 44);
        int sz = (int) (sp << 22 >> 42);
        if (protocol == ModernBot.V1_16_5) {
            in.readBoolean(); // trust edges
        }
        int n = in.readVarInt();
        for (int i = 0; i < n; i++) {
            long e = in.readVarLong();
            int state = (int) (e >>> 12);
            int x = (int) ((e >>> 8) & 15);
            int z = (int) ((e >>> 4) & 15);
            int y = (int) (e & 15);
            world.set((sx << 4) + x, (sy << 4) + y, (sz << 4) + z, legacy(state));
            if (DEBUG) {
                System.out.println("      multi " + protocol + " " + ((sx << 4) + x) + "," + ((sy << 4) + y) + "," + ((sz << 4) + z) + " = " + state + " -> " + legacy(state) + " loaded=" + (world.column(sx, sz) != null));
            }
        }
    }

    /** Skips network NBT. */
    static final class Nbt {
        private Nbt() {
        }

        static void skip(Buf in, boolean namedRoot) {
            int type = in.readUnsignedByte();
            if (type == 0) {
                return;
            }
            if (namedRoot) {
                in.skip(in.readUnsignedShort());
            }
            payload(in, type);
        }

        private static void payload(Buf in, int type) {
            switch (type) {
                case 1:
                    in.skip(1);
                    break;
                case 2:
                    in.skip(2);
                    break;
                case 3:
                case 5:
                    in.skip(4);
                    break;
                case 4:
                case 6:
                    in.skip(8);
                    break;
                case 7:
                    in.skip(in.readInt());
                    break;
                case 8:
                    in.skip(in.readUnsignedShort());
                    break;
                case 9: {
                    int et = in.readUnsignedByte();
                    int n = in.readInt();
                    for (int i = 0; i < n; i++) {
                        payload(in, et);
                    }
                    break;
                }
                case 10:
                    while (true) {
                        int t = in.readUnsignedByte();
                        if (t == 0) {
                            return;
                        }
                        in.skip(in.readUnsignedShort());
                        payload(in, t);
                    }
                case 11:
                    in.skip(4 * in.readInt());
                    break;
                case 12:
                    in.skip(8 * in.readInt());
                    break;
                default:
                    throw new IllegalStateException("bad NBT tag " + type);
            }
        }
    }
}
