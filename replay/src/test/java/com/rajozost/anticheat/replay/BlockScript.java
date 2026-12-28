package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.blocks.WorldBlocks;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What a trace says of the server's blocks, read ahead of its replay: which cells it only tells late (the player came
 * near them) and which changed, and in what tick. A block written after transaction {@code n} is what tick
 * {@code n - 1} left, so its packet left the server a tick before the trace has it; traces from before 2026-12 have a
 * tick's blocks before its transaction. Immutable once read.
 */
final class BlockScript {

    /** The first scan in a world reaches 8 aside, every other 4. */
    private static final int FIRST_SCAN = 16;
    /** Ticks by which the server, and so its scan, may be behind what the client sent. */
    private static final int LAG = 4;
    private static final long NEAR = 5_000_000L;
    private static final long FAR = 20_000_000L;
    static final int STRIDE = 4;
    private static final int[] NONE = new int[0];

    /** One world the player was in: its blocks as they were at first, by section. */
    static final class Epoch {
        /** The first tick whose drain reads it. */
        final int from;
        final Map<Long, char[]> sections = new HashMap<>();

        Epoch(int from) {
            this.from = from;
        }

        private void put(int x, int y, int z, int state) {
            sections.computeIfAbsent(section(x >> 4, y >> 4, z >> 4), k -> new char[4096])[index(x, y, z)] = (char) state;
        }
    }

    final List<Epoch> epochs = new ArrayList<>();
    private final List<int[]> changes = new ArrayList<>();
    private int count;
    /** The trace has blocks and the server's ticks, so {@link ReplayBlocks} can play it. */
    private boolean blocks;

    static long section(int sx, int sy, int sz) {
        return ((long) sx & 0x3FFFFFFL) << 38 | ((long) sy & 0xFFFL) << 26 | ((long) sz & 0x3FFFFFFL);
    }

    static int index(int x, int y, int z) {
        return (y & 15) << 8 | (z & 15) << 4 | x & 15;
    }

    /** {@code x, y, z, state} of every block that tick {@code tick - 1} changed, from tick 1 on. */
    int[] changedBefore(int tick) {
        return tick < changes.size() ? changes.get(tick) : NONE;
    }

    /** What the block became in the ticks after {@code tick}, up to {@code ticks} of them, or 0 if it did not change. */
    int becomes(int x, int y, int z, int tick, int ticks) {
        for (int t = tick + 1; t <= tick + ticks; t++) {
            int[] changed = changedBefore(t);
            for (int i = 0; i < changed.length; i += STRIDE) {
                if (changed[i] == x && changed[i + 1] == y && changed[i + 2] == z) {
                    return changed[i + 3];
                }
            }
        }
        return 0;
    }

    int changes() {
        return count;
    }

    boolean playable() {
        return blocks && changes.size() > 1;
    }

    static BlockScript read(byte[] trace) throws IOException {
        return read(new ByteArrayInputStream(trace));
    }

    static BlockScript read(InputStream trace) throws IOException {
        BlockScript script = new BlockScript();
        Reader ahead = script.new Reader();
        TraceReader reader = new TraceReader(trace);
        while (reader.peekNanos() != Long.MAX_VALUE) {
            reader.step(ahead);
        }
        ahead.tickEnds(Long.MAX_VALUE);
        if (ahead.scansFirst > ahead.scansAfter) {
            // A tick's scan came before its transaction: what it found belongs to the tick that begins after it.
            script.changes.add(0, NONE);
        }
        return script;
    }

    private final class Reader extends NoOpConnectionEvents {
        private final TraceWorld known = new TraceWorld();
        private int[] batch = new int[256];
        private int size;
        private final List<int[]> boxes = new ArrayList<>();
        private boolean reset;
        /** Scans closer to the transaction after them than the one before, and the other way round. */
        private int scansFirst;
        private int scansAfter;
        private long ticked = Long.MIN_VALUE;
        private long scannedNanos;
        /** The tick after the one that sent the client to another world whose blocks have not come yet, or -1. */
        private int newWorld = -1;
        private Epoch epoch = new Epoch(0);
        /** Where the client stood last, and at the end of the last ticks: the scans around there are done by now. */
        private double x;
        private double y;
        private double z;
        private boolean positioned;
        private final double[] stood = new double[3 * LAG];
        private int ends;

        Reader() {
            epochs.add(epoch);
        }

        @Override
        public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook, float yaw,
                                 float pitch, boolean onGround) {
            if (hasPos) {
                this.x = x;
                this.y = y;
                this.z = z;
                positioned = true;
            }
        }

        @Override
        public void serverRespawn(long nanos) {
            newWorld = changes.size() + 1;
        }

        @Override
        public void serverJoinGame(long nanos, int selfEntityId) {
            newWorld = changes.size() + 1;
        }

        @Override
        public void traceScan(long nanos, boolean scanReset, int x0, int y0, int z0, int x1, int y1, int z1) {
            reset |= scanReset;
            // Read before the box counts as air: a block told with its box is not a change.
            boxes.add(new int[]{x0, y0, z0, x1, y1, z1});
        }

        @Override
        public void traceBlock(long nanos, int x, int y, int z, int state) {
            blocks = true;
            if (size + STRIDE > batch.length) {
                batch = Arrays.copyOf(batch, 2 * batch.length);
            }
            scannedNanos = nanos;
            batch[size++] = x;
            batch[size++] = y;
            batch[size++] = z;
            batch[size++] = state;
        }

        @Override
        public void serverTransaction(long nanos, int windowId, short actionId, boolean accepted) {
            tickEnds(nanos);
        }

        /** All the scan of the tick wrote has come. */
        void tickEnds(long now) {
            if (size > 0 && ticked != Long.MIN_VALUE && now != Long.MAX_VALUE) {
                scansFirst += now - scannedNanos < NEAR && scannedNanos - ticked > FAR ? 1 : 0;
                scansAfter += scannedNanos - ticked < NEAR && now - scannedNanos > FAR ? 1 : 0;
            }
            ticked = now;
            if (newWorld >= 0 && size > 0) {
                // A player that died is in the world it was in: then only what is new near it is told.
                if (reset || firstScan()) {
                    epoch = new Epoch(newWorld);
                    epochs.add(epoch);
                    known.forgetBlocks();
                }
                newWorld = -1;
            }
            int[] out = new int[size];
            int n = 0;
            for (int i = 0; i < size; i += STRIDE) {
                int x = batch[i];
                int y = batch[i + 1];
                int z = batch[i + 2];
                int state = batch[i + 3];
                int before = known.told(x, y, z);
                known.block(x, y, z, state);
                if (before < 0) {
                    epoch.put(x, y, z, state);
                } else if (before != state) {
                    System.arraycopy(batch, i, out, n, STRIDE);
                    n += STRIDE;
                }
            }
            for (int[] b : boxes) {
                known.scan(b[0], b[1], b[2], b[3], b[4], b[5]);
            }
            boxes.clear();
            int at = 3 * (ends % LAG);
            if (blocks && ends >= LAG && !Double.isNaN(stood[at])) {
                known.position(stood[at], stood[at + 1], stood[at + 2], false);
            }
            stood[at] = positioned ? x : Double.NaN;
            stood[at + 1] = y;
            stood[at + 2] = z;
            ends++;
            count += n / STRIDE;
            changes.add(n == 0 ? NONE : Arrays.copyOf(out, n));
            size = 0;
            reset = false;
        }

        private boolean firstScan() {
            int minX = Integer.MAX_VALUE;
            int maxX = Integer.MIN_VALUE;
            int minZ = Integer.MAX_VALUE;
            int maxZ = Integer.MIN_VALUE;
            for (int i = 0; i < size; i += STRIDE) {
                minX = Math.min(minX, batch[i]);
                maxX = Math.max(maxX, batch[i]);
                minZ = Math.min(minZ, batch[i + 2]);
                maxZ = Math.max(maxZ, batch[i + 2]);
            }
            return maxX - minX == FIRST_SCAN && maxZ - minZ == FIRST_SCAN;
        }
    }

    /** The blocks of one epoch as they stand in a replay: the script's until a change, which is the replay's own. */
    static final class Sections implements WorldBlocks.Source {
        private final Epoch epoch;
        private final Map<Long, char[]> own = new HashMap<>();

        Sections(Epoch epoch) {
            this.epoch = epoch;
        }

        @Override
        public char[] section(int x, int y, int z) {
            long key = BlockScript.section(x, y, z);
            char[] s = own.get(key);
            return s != null ? s : epoch.sections.getOrDefault(key, WorldBlocks.EMPTY);
        }

        @Override
        public int unsent(int x, int y, int z, short[] out) {
            return 0;
        }

        int state(int x, int y, int z) {
            return section(x >> 4, y >> 4, z >> 4)[index(x, y, z)];
        }

        void set(int x, int y, int z, int state) {
            own.computeIfAbsent(BlockScript.section(x >> 4, y >> 4, z >> 4),
                    k -> epoch.sections.getOrDefault(k, WorldBlocks.EMPTY).clone())[index(x, y, z)] = (char) state;
        }
    }
}
