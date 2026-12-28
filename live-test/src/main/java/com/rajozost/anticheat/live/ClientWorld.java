package com.rajozost.anticheat.live;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.live.net.Buf;

import java.util.HashMap;
import java.util.Map;

/**
 * The blocks a bot's client knows, built from the 1.8 chunk packets ({@code S21}, {@code S26}) and block changes
 * ({@code S22}, {@code S23}). States are {@code id << 4 | data}. A chunk the client was never sent is air, as on the
 * 1.8.9 client ({@code EmptyChunk}). Only the bot's own thread reads and writes it.
 */
public final class ClientWorld implements BlockStates {

    /** The client's protocol ({@link BlockStates#protocol}). */
    int protocol = 47;

    @Override
    public int protocol() {
        return protocol;
    }

    /** A 1.7 client's own boxes; the blocks are already the ones ViaRewind sent it. */
    @Override
    public boolean legacy() {
        return Protocols.legacy(protocol);
    }

    final ClientBoats boats = new ClientBoats();

    @Override
    public BoxList solids() {
        return boats.boxes();
    }

    private static final int SECTION = 4096;

    private final Map<Long, char[][]> chunks = new HashMap<>();
    /**
     * A flat world where no chunk was read ({@code ModernBot}, which does not decode newer chunk formats): bedrock at
     * 0, dirt up to the grass at {@code flatTop - 1}, air above; every column counts as loaded. -1: off.
     */
    public int flatTop = -1;
    private long lastKey = Long.MIN_VALUE;
    private char[][] last;

    private static long key(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    private char[][] chunk(int cx, int cz) {
        long k = key(cx, cz);
        if (k != lastKey) {
            lastKey = k;
            last = chunks.get(k);
        }
        return last;
    }

    @Override
    public int state(int x, int y, int z) {
        if (y < 0 || y > 255) {
            return 0;
        }
        char[][] c = chunk(x >> 4, z >> 4);
        if (c == null) {
            if (flatTop < 0 || y >= flatTop) {
                return 0;
            }
            return y == 0 ? 7 << 4 : y == flatTop - 1 ? 2 << 4 : 3 << 4;
        }
        char[] s = c[y >> 4];
        if (s == null) {
            return 0;
        }
        return s[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)];
    }

    public boolean loaded(int x, int z) {
        return flatTop >= 0 || chunk(x >> 4, z >> 4) != null;
    }

    public void set(int x, int y, int z, int state) {
        if (y < 0 || y > 255) {
            return;
        }
        char[][] c = chunk(x >> 4, z >> 4);
        if (c == null) {
            return;
        }
        char[] s = c[y >> 4];
        if (s == null) {
            if (state == 0) {
                return;
            }
            s = c[y >> 4] = new char[SECTION];
        }
        s[((y & 15) << 8) | ((z & 15) << 4) | (x & 15)] = (char) state;
    }

    /** The column's sections (a new empty column if it has none yet), for a partial chunk update. */
    public char[][] column(int cx, int cz) {
        char[][] c = chunks.get(key(cx, cz));
        return c != null ? c : new char[16][];
    }

    /** Stores a decoded column (sections of {@code id << 4 | meta}, index {@code y << 8 | z << 4 | x}). */
    public void putColumn(int cx, int cz, char[][] sections) {
        chunks.put(key(cx, cz), sections);
        lastKey = Long.MIN_VALUE;
    }

    /** The server unloaded a column. */
    void removeColumn(int cx, int cz) {
        chunks.remove(key(cx, cz));
        lastKey = Long.MIN_VALUE;
    }

    public void clear() {
        chunks.clear();
        boats.clear();
        lastKey = Long.MIN_VALUE;
        last = null;
    }

    /** S21 Chunk Data. */
    public void chunkData(Buf in) {
        int cx = in.readInt();
        int cz = in.readInt();
        boolean groundUp = in.readBoolean();
        int mask = in.readUnsignedShort();
        int size = in.readVarInt();
        if (groundUp && mask == 0) {
            removeColumn(cx, cz);
            return;
        }
        int sections = Integer.bitCount(mask);
        int rest = size - (groundUp ? 256 : 0);
        boolean sky = sections > 0 && rest == sections * (8192 + 2048 + 2048);
        readChunk(in, cx, cz, mask, groundUp, sky);
    }

    /** S26 Map Chunk Bulk. */
    public void chunkBulk(Buf in) {
        boolean sky = in.readBoolean();
        int count = in.readVarInt();
        int[] xs = new int[count];
        int[] zs = new int[count];
        int[] masks = new int[count];
        for (int i = 0; i < count; i++) {
            xs[i] = in.readInt();
            zs[i] = in.readInt();
            masks[i] = in.readUnsignedShort();
        }
        for (int i = 0; i < count; i++) {
            readChunk(in, xs[i], zs[i], masks[i], true, sky);
        }
    }

    private void readChunk(Buf in, int cx, int cz, int mask, boolean groundUp, boolean sky) {
        long k = key(cx, cz);
        char[][] c = groundUp ? null : chunks.get(k);
        if (c == null) {
            c = new char[16][];
        }
        byte[] a = in.array();
        for (int s = 0; s < 16; s++) {
            if ((mask & (1 << s)) == 0) {
                if (groundUp) {
                    c[s] = null;
                }
                continue;
            }
            char[] sec = new char[SECTION];
            int p = in.readerIndex();
            for (int i = 0; i < SECTION; i++) {
                sec[i] = (char) ((a[p] & 0xFF) | ((a[p + 1] & 0xFF) << 8));
                p += 2;
            }
            in.skip(SECTION * 2);
            c[s] = sec;
        }
        int sections = Integer.bitCount(mask);
        in.skip(sections * 2048); // block light
        if (sky) {
            in.skip(sections * 2048);
        }
        if (groundUp) {
            in.skip(256);
        }
        chunks.put(k, c);
        lastKey = Long.MIN_VALUE;
    }

    /** S22 Multi Block Change. */
    public void multiBlockChange(Buf in) {
        int cx = in.readInt();
        int cz = in.readInt();
        int n = in.readVarInt();
        for (int i = 0; i < n; i++) {
            int xz = in.readUnsignedByte();
            int y = in.readUnsignedByte();
            int state = in.readVarInt();
            set((cx << 4) + (xz >> 4), y, (cz << 4) + (xz & 15), state);
        }
    }

    /** S23 Block Change. */
    public void blockChange(Buf in) {
        int[] pos = new int[3];
        in.readPosition(pos);
        set(pos[0], pos[1], pos[2], in.readVarInt());
    }
}
