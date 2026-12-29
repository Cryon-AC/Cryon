package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * Whether a client had the block it digs for as long as it dug it, or may have had another one that the server has
 * replaced: with lag it goes on digging, as fast as that one breaks, what is something else on the server by now. From
 * the last blocks the client was sent. Network thread.
 *
 * <p>Sequences are those of {@link ClientBlocks}: a client that has answered transaction {@code n} has handled every
 * packet with a lower one, and may have those from {@code n} on.
 */
public final class DugCell {

    /** More than change around a player while one answer is on its way; beyond that what a dig met is not known. */
    static final int KEPT = 256;
    /** A whole chunk: every block in it as the server had it. */
    private static final int CHUNK = Integer.MIN_VALUE;
    /** The {@code y} of a chunk: that of no block. */
    private static final int COLUMN = 2047;

    private final long[] cells = new long[KEPT];
    private final int[] blocks = new int[KEPT];
    private final long[] sequences = new long[KEPT];
    private final int air;
    private int next;
    /** The latest that had to make room. */
    private long dropped;
    private long dug;
    /** What the client had answered when the dig began, and what the server had sent by then. */
    private long since;
    private long sent;
    /** The dig began when the client broke the block that was there: it goes on with the next one without a START. */
    private boolean again;
    /** The server's block was still on its way out when the START was read. */
    private boolean late;

    /** {@code air}: the number for no block. Any others will do, but always the same for a block. */
    public DugCell(int air) {
        this.air = air;
        newWorld();
    }

    public void newWorld() {
        Arrays.fill(sequences, Long.MIN_VALUE);
        dropped = Long.MIN_VALUE;
        sent = Long.MIN_VALUE;
    }

    /** The server sent the client a block. */
    public void sent(int x, int y, int z, int block, long sequence) {
        long key = key(x, y, z);
        late |= key == dug && sequence <= sent;
        keep(key, block, sequence);
    }

    /** The server sent the client a chunk's data. */
    public void chunk(int chunkX, int chunkZ, long sequence) {
        keep(key(chunkX, COLUMN, chunkZ), CHUNK, sequence);
    }

    private void keep(long key, int block, long sequence) {
        dropped = Math.max(dropped, sequences[next]);
        cells[next] = key;
        blocks[next] = block;
        sequences[next] = sequence;
        next = next + 1 & KEPT - 1;
    }

    /**
     * A START, on what the server holds as {@code block}; {@code unsent}: it changed and nobody was sent that yet. True
     * if the client surely has that block there too.
     */
    public boolean start(int x, int y, int z, int block, boolean unsent, long answered, long sequence) {
        dug = key(x, y, z);
        since = answered;
        sent = sequence;
        again = false;
        late = unsent;
        boolean sure = had(x, y, z, block);
        if (sure) {
            // Sent again, as after a dig that the server refuses, it is no change.
            keep(dug, block, answered - 1L);
        }
        return sure;
    }

    /** A FINISH: true if the client surely dug nothing else there since the START, or since it broke the last one. */
    public boolean finish(int x, int y, int z, int block, long answered) {
        boolean sure = key(x, y, z) == dug && had(x, y, z, block);
        since = answered;
        sent = Long.MIN_VALUE;
        again = true;
        late = false;
        return sure;
    }

    private boolean had(int x, int y, int z, int block) {
        if (late) {
            return false;
        }
        long key = key(x, y, z);
        long column = key(x >> 4, COLUMN, z >> 4);
        boolean newest = true;
        boolean changed = false;
        for (int i = 1; i <= KEPT; i++) {
            int n = next - i & KEPT - 1;
            if (sequences[n] == Long.MIN_VALUE || cells[n] != key && cells[n] != column) {
                continue;
            }
            boolean chunk = blocks[n] == CHUNK;
            if (newest && !chunk && blocks[n] != block) {
                return false; // the server's is on its way, or a plugin showed this client another
            }
            newest = false;
            if (sequences[n] < since) {
                // What it had before: gone if the client broke it itself.
                return !changed || again || blocks[n] == block || blocks[n] == air;
            }
            if (chunk ? changed : blocks[n] != block && blocks[n] != air) {
                return false; // and what a chunk had there before the newest change is not known
            }
            changed = true;
        }
        return (!changed || again) && dropped < since;
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (z & 0x3FFFFFFL) << 12 | y & 0xFFFL;
    }
}
