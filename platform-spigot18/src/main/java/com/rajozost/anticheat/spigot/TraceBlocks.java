package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.netty.channel.ChannelHelper;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.replay.ReplayRecorder;
import com.rajozost.anticheat.spigot.engine.TraceCells;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.io.UncheckedIOException;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The blocks around one traced player. Each server tick it reads the cells around the player and returns the ones that
 * are new or changed since they were last written, so a trace holds the collision world the movement checks need
 * without whole chunks. Costs nothing unless a trace runs.
 *
 * <p>{@link #prepare} on the main thread (it looks up the chunks, at most 2 x 2), then {@link #scan()} on the main
 * thread or a drain lane while the main thread waits (it only reads those chunks' blocks). A cell that holds what the
 * last scan read there (a window of 16 x 16 x 16 cells by position) skips the map of written cells.
 */
final class TraceBlocks {

    /** First scan: a wider area, so the replay knows the ground the trace starts on. */
    private static final int FIRST_RADIUS = 8;
    private static final int FIRST_DOWN = 4;
    private static final int FIRST_UP = 5;
    /** Every tick after: a player rarely moves more than a block or two per tick. */
    private static final int RADIUS = 4;
    private static final int DOWN = 3;
    private static final int UP = 4;
    /** Beyond this many remembered cells the memory starts over (and cells are written again). */
    private static final int MAX_CELLS = 1_000_000;
    private static final int NONE = -1;
    private static final int WINDOW = 16 * 16 * 16;

    /** The server's blocks; what their states are, or null for 1.8's own. */
    private final TraceCells cells;
    private final BlockTable table;
    /** The {@link #table}'s states the trace has been told of, and those of the last scan it has not. */
    private final BitSet named = new BitSet();
    private final BitSet unnamed = new BitSet();
    /** Last written state per cell ({@code ConnectionEvents.traceBlock}, never negative). */
    private final LongIntMap written = new LongIntMap();
    /** What the scans read last, by {@code (x & 15, z & 15, y & 15)}: valid while the generation matches. */
    private final long[] windowKey = new long[WINDOW];
    private final int[] windowState = new int[WINDOW];
    private final int[] windowGeneration = new int[WINDOW];
    /** Bumped whenever {@link #written} is emptied: every window cell is then unknown again. */
    private int generation = 1;
    /**
     * Which of the prepared box's chunks are loaded: a box of at most 17 cells per side touches at most 2 x 2, indexed
     * {@code (chunkX - baseX) * 2 + (chunkZ - baseZ)}.
     */
    private final boolean[] loaded = new boolean[4];
    private int baseX;
    private int baseZ;
    private int x0;
    private int x1;
    private int y0;
    private int y1;
    private int z0;
    private int z1;
    private UUID world;
    /** All of the prepared box's chunks are loaded, so every cell of it was read. */
    private boolean boxRead;
    /** {@link #written} was emptied and the trace has not been told yet ({@link #takeNewBox()}). */
    private boolean resetPending = true;
    private boolean reportedReset;
    /** The box last reported by {@link #takeNewBox()}. */
    private int reportedX0;
    private int reportedY0;
    private int reportedZ0;
    private int reportedX1;
    private int reportedY1;
    private int reportedZ1;
    private int[] out = new int[256];
    private int count;

    TraceBlocks(TraceCells cells) {
        this.cells = cells;
        table = cells.table();
    }

    /**
     * Cells around {@code x, y, z} whose state differs from what was last written, as {x, y, z, state} quadruples in
     * {@link #result()}; returns how many. Main thread.
     */
    int scan(World w, double x, double y, double z) {
        prepare(w, x, y, z);
        return scan();
    }

    /** Main thread: the box around {@code x, y, z}, where the session's player is, for {@link #scan()}. */
    void prepare(Session session, Player player, double x, double y, double z) {
        cells.enter(player, session.blocks() == null ? null : session.blocks().shown());
        prepare(player.getWorld(), x, y, z);
    }

    /** The box and its loaded chunks (never loads one). */
    void prepare(World w, double x, double y, double z) {
        boolean first = !w.getUID().equals(world) || written.size() > MAX_CELLS;
        if (first) {
            forget();
            world = w.getUID();
        }
        int r = first ? FIRST_RADIUS : RADIUS;
        int bx = floor(x);
        int by = floor(y);
        int bz = floor(z);
        x0 = bx - r;
        x1 = bx + r;
        z0 = bz - r;
        z1 = bz + r;
        y0 = Math.max(cells.lowest(), by - (first ? FIRST_DOWN : DOWN));
        y1 = Math.min(cells.highest(), by + (first ? FIRST_UP : UP));
        baseX = x0 >> 4;
        baseZ = z0 >> 4;
        for (int i = 0; i < 4; i++) {
            int cx = baseX + (i >> 1);
            int cz = baseZ + (i & 1);
            boolean inBox = cx <= x1 >> 4 && cz <= z1 >> 4;
            loaded[i] = inBox && cells.column(i, w, cx, cz);
        }
        boxRead = loaded[0] && (x1 >> 4 == baseX || loaded[2]) && (z1 >> 4 == baseZ || loaded[1])
                && (x1 >> 4 == baseX || z1 >> 4 == baseZ || loaded[3]);
    }

    /**
     * After a scan: true once for each new box whose cells were all read (every chunk loaded), and after every
     * {@link #forget()}, which the trace then names ({@code traceScan}, {@link #boxReset()}, the box in
     * {@link #boxX0()} .. {@link #boxZ1()}): air inside it is known, and on a reset all blocks known before are void
     * (the blocks written from this scan on are the whole world; the box is empty if it was not all read).
     */
    boolean takeNewBox() {
        reportedReset = resetPending;
        resetPending = false;
        if (!boxRead) {
            if (!reportedReset) {
                return false;
            }
            reportedX0 = 0;
            reportedY0 = -1;
            reportedZ0 = 0;
            reportedX1 = 0;
            reportedY1 = -2;
            reportedZ1 = 0;
            return true;
        }
        if (!reportedReset && x0 == reportedX0 && y0 == reportedY0 && z0 == reportedZ0 && x1 == reportedX1
                && y1 == reportedY1 && z1 == reportedZ1) {
            return false;
        }
        reportedX0 = x0;
        reportedY0 = y0;
        reportedZ0 = z0;
        reportedX1 = x1;
        reportedY1 = y1;
        reportedZ1 = z1;
        return true;
    }

    boolean boxReset() {
        return reportedReset;
    }

    int boxX0() {
        return reportedX0;
    }

    int boxY0() {
        return reportedY0;
    }

    int boxZ0() {
        return reportedZ0;
    }

    int boxX1() {
        return reportedX1;
    }

    int boxY1() {
        return reportedY1;
    }

    int boxZ1() {
        return reportedZ1;
    }

    /**
     * The prepared box's new or changed cells (see {@link #scan(World, double, double, double)}). Reads only the
     * prepared chunks' blocks: on a drain lane while the main thread waits, or on the main thread.
     */
    int scan() {
        count = 0;
        int gen = generation;
        for (int cx = x0; cx <= x1; cx++) {
            for (int cz = z0; cz <= z1; cz++) {
                int chunk = ((cx >> 4) - baseX) * 2 + (cz >> 4) - baseZ;
                if (!loaded[chunk]) {
                    continue;
                }
                int column = (cx & 15) << 8 | (cz & 15) << 4;
                for (int cy = y0; cy <= y1; cy++) {
                    int state = cells.state(chunk, cx, cy, cz);
                    long key = key(cx, cy, cz);
                    int slot = column | cy & 15;
                    if (windowGeneration[slot] == gen && windowKey[slot] == key && windowState[slot] == state) {
                        // Read, and written, as this state before: unchanged.
                        continue;
                    }
                    windowGeneration[slot] = gen;
                    windowKey[slot] = key;
                    windowState[slot] = state;
                    int old = written.put(key, state, NONE);
                    if (old == NONE ? state != 0 : old != state) {
                        // Air is the replay's default: only written when a block there became air.
                        add(cx, cy, cz, state);
                    }
                }
            }
        }
        cells.leave();
        return count;
    }

    /**
     * A recorder's blocks, or null while they cannot be read: a new segment's keyframe holds none, so the surroundings
     * are written again.
     */
    static TraceBlocks of(Map<UUID, TraceBlocks> blocks, Session session, ReplayRecorder recorder) {
        TraceBlocks b = of(blocks, session);
        if (b != null && recorder.takeBlocksReset()) {
            b.reset();
        }
        return b;
    }

    /** The player's in {@code blocks}, or null while they cannot be read. */
    static TraceBlocks of(Map<UUID, TraceBlocks> blocks, Session session) {
        UUID player = session.context().uuid();
        TraceBlocks b = blocks.get(player);
        if (b == null) {
            boolean known = session.engine().fullPlatform() || session.blocks() != null;
            TraceCells cells = known ? session.engine().traceCells() : null;
            if (cells == null) {
                return null;
            }
            b = new TraceBlocks(cells);
            blocks.put(player, b);
        }
        return b;
    }

    /**
     * Scans the prepared box and writes what is new to a trace, on the player's network thread if the trace is still
     * {@code open} there. Main thread or a drain lane, as {@link #scan()}.
     */
    void write(Session session, BooleanSupplier open, ConnectionEvents trace) {
        News news = news();
        if (news != null) {
            ChannelHelper.runInEventLoop(session.user().getChannel(), () -> {
                if (open.getAsBoolean()) {
                    try {
                        news.write(System.nanoTime(), trace);
                    } catch (UncheckedIOException e) {
                        // The trace file could not be written (a full or broken disk): close it instead of scanning
                        // and throwing every tick.
                        session.recorders.traceWriteFailed(e);
                    }
                }
            });
        }
    }

    /** What a scan of the prepared box finds, or null if that is nothing new. */
    News news() {
        int n = scan();
        boolean box = takeNewBox();
        if (n == 0 && !box) {
            return null;
        }
        News news = new News(box, reportedReset, table, unnamed.stream().toArray(), Arrays.copyOf(out, n * 4),
                new int[] {reportedX0, reportedY0, reportedZ0, reportedX1, reportedY1, reportedZ1});
        named.or(unnamed);
        unnamed.clear();
        return news;
    }

    /** One scan's, for the network thread. */
    static final class News {

        private final boolean box;
        private final boolean reset;
        private final BlockTable table;
        private final int[] states;
        private final int[] cells;
        private final int[] at;

        private News(boolean box, boolean reset, BlockTable table, int[] states, int[] cells, int[] at) {
            this.box = box;
            this.reset = reset;
            this.table = table;
            this.states = states;
            this.cells = cells;
            this.at = at;
        }

        void write(long now, ConnectionEvents trace) {
            if (box) {
                trace.traceScan(now, reset, at[0], at[1], at[2], at[3], at[4], at[5]);
            }
            for (int s : states) {
                trace.traceBlockState(now, s, table.boxes(s), table.outline(s), table.friction(s), table.speed(s),
                        table.jump(s), table.fluid(s), table.traits(s));
            }
            for (int i = 0; i < cells.length; i += 4) {
                trace.traceBlock(now, cells[i], cells[i + 1], cells[i + 2], cells[i + 3]);
            }
        }
    }

    private void forget() {
        written.clear();
        named.clear();
        unnamed.clear();
        generation++;
        resetPending = true;
    }

    /** Forget what was written: the next scan writes the whole (wider) surroundings again. */
    void reset() {
        forget();
        world = null;
    }

    int[] result() {
        return out;
    }

    private void add(int x, int y, int z, int state) {
        if (count * 4 + 4 > out.length) {
            int[] bigger = new int[out.length * 2];
            System.arraycopy(out, 0, bigger, 0, count * 4);
            out = bigger;
        }
        int i = count * 4;
        out[i] = x;
        out[i + 1] = y;
        out[i + 2] = z;
        out[i + 3] = state;
        count++;
        if (table != null && BlockTable.holds(state) && !named.get(state)) {
            unnamed.set(state);
        }
    }

    private static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
