package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/**
 * The blocks near the players of one 1.8 world as the server has sent them, one copy for all its players. What a
 * player's client holds instead is kept per player ({@link PlayerBlocks}).
 *
 * <p>{@link #harvest} runs once per tick after the tick's packets are written: it takes over the blocks and
 * sections a player was sent ({@link #sent}, {@link #sectionsSent}) from the world's. A block the server has yet to send keeps its old state. The changes of the last
 * {@link #HISTORY} ticks are kept, for a player whose packets are written later than others'.
 *
 * <p>Main thread; between two harvests any thread the main thread waits for may read it.
 */
public final class WorldBlocks {

    /** The world's own blocks. */
    public interface Source {
        /** Once a tick before the sections are read. */
        default void begin() {
        }

        /**
         * The section's {@code id << 4 | data}, 4096 of them, y before z before x; {@link WorldBlocks#EMPTY} if it is
         * all air, null if the chunk is not loaded.
         */
        char[] section(int sectionX, int sectionY, int sectionZ);

        /**
         * The blocks of the section that were set after they were last sent, also those set back to what was sent before:
         * their {@code y << 8 | z << 4 | x} go to {@code out} (64 long) and the result is how many, or
         * {@link WorldBlocks#ANY} if the server no longer knows which.
         */
        int unsent(int sectionX, int sectionY, int sectionZ, short[] out);
    }

    /** {@link Source#unsent}: any block of the section. */
    public static final int ANY = -1;
    static final int HISTORY = 40;
    /** Ticks a section is kept after a player last was near it. */
    private static final int KEEP = 40;
    /** Every so many ticks a section nothing was sent of is compared too: its chunk may be gone, or changed in silence. */
    private static final int LOOK = 16;
    private static final int MAX_TOLD = 1 << 12;

    private static final class Section {
        /** {@link #EMPTY} until it has a block. */
        char[] ids;
        final int x;
        final int y;
        final int z;
        /** The first tick it is a copy of. */
        final int since;
        int near;
        /** It was sent since it was last compared, or the server did not know then what it had yet to send. */
        boolean sent;
        /** Its chunk was unloaded, or nobody is near: no copy of anything any more. */
        boolean gone;

        Section(int x, int y, int z, int since) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.since = since;
        }
    }

    /** {@link Source#section} of a section without blocks. Never written. */
    public static final char[] EMPTY = new char[4096];
    /** In {@link Section#ids}: the server had yet to send the block when the copy was made, so its old state is not known. */
    private static final char UNSENT = 0xFFFF;

    /**
     * How far from a player's feet the blocks are copied: what is copied late is not known until the client has answered,
     * so this is some ticks of flying and falling more than one can touch.
     */
    private static final int ASIDE = 12;
    private static final int BELOW = 16;
    private static final int ABOVE = 8;

    private final Source source;
    private final LongObjectMap<Section> sections = new LongObjectMap<>();
    private final TickChanges[] history = new TickChanges[HISTORY];
    private final short[] unsent = new short[64];
    /** In a harvest: the sections to remove after it. */
    private long[] expired = new long[64];
    private int expiredCount;
    /** Blocks sent since the last harvest ({@link #sent}). */
    private long[] told = new long[64];
    private int toldCount;
    private int tick;
    /** The last tick a player was in the world, also one whose chunk is not loaded yet. */
    private int visited;
    /** The first tick {@link #history} holds. */
    private int from;

    public WorldBlocks(Source source, int tick) {
        this.source = source;
        this.tick = tick;
        this.visited = tick;
        this.from = tick + 1;
        source.begin();
        for (int i = 0; i < HISTORY; i++) {
            history[i] = new TickChanges();
        }
    }

    /** The tick the copy is of: its packets are written. */
    public int tick() {
        return tick;
    }

    int sections() {
        return sections.size();
    }

    /** Nobody has been in the world for a while, so no {@link PlayerBlocks} reads this copy any more. */
    public boolean left() {
        return sections.size() == 0 && tick - visited > KEEP;
    }

    /** Copies the sections around the block, or keeps them. Main thread, right after {@link #harvest}. */
    public void near(int x, int y, int z) {
        visited = tick;
        for (int sx = x - ASIDE >> 4; sx <= x + ASIDE >> 4; sx++) {
            for (int sz = z - ASIDE >> 4; sz <= z + ASIDE >> 4; sz++) {
                for (int sy = Math.max(0, y - BELOW >> 4); sy <= Math.min(15, y + ABOVE >> 4); sy++) {
                    keep(sx, sy, sz);
                }
            }
        }
    }

    private void keep(int sx, int sy, int sz) {
        long key = BlockKeys.key(sx, sy, sz);
        Section s = sections.get(key);
        if (s == null || s.gone) {
            char[] now = source.section(sx, sy, sz);
            if (now == null) {
                return;
            }
            s = new Section(sx, sy, sz, tick);
            int count = source.unsent(sx, sy, sz, unsent);
            if (count == ANY) {
                s.ids = new char[4096];
                Arrays.fill(s.ids, UNSENT);
            } else if (count == 0 && now == EMPTY) {
                s.ids = EMPTY;
            } else {
                s.ids = new char[4096];
                System.arraycopy(now, 0, s.ids, 0, 4096);
                for (int i = 0; i < count; i++) {
                    s.ids[unsent[i]] = UNSENT;
                }
            }
            sections.put(key, s);
        }
        s.near = tick;
    }

    /** A packet with the block was written, to anyone. */
    void sent(long cell) {
        if (toldCount == told.length) {
            told = Arrays.copyOf(told, 2 * toldCount);
        }
        told[toldCount++] = cell;
    }

    /** These sections ({@code mask}) of the chunk were sent to anyone. */
    void sectionsSent(int chunkX, int chunkZ, int mask) {
        for (int left = mask & 0xFFFF; left != 0; left &= left - 1) {
            Section s = sections.get(BlockKeys.key(chunkX, Integer.numberOfTrailingZeros(left), chunkZ));
            if (s != null) {
                s.sent = true;
            }
        }
    }

    /** {@link #harvest(int, boolean)} of every section. */
    public void harvest(int now) {
        harvest(now, true);
    }

    /**
     * After the packets of {@code now} are written (or before anything changes in the next tick). {@code all}: compare
     * every section, for a tick in which not every packet to the players near was told ({@link PlayerBlocks#take}).
     */
    public void harvest(int now, boolean all) {
        if (now != tick + 1) {
            from = now;
        }
        tick = now;
        TickChanges changes = history[Math.floorMod(now, HISTORY)];
        changes.clear();
        from = Math.max(from, now - HISTORY + 1);
        source.begin();
        takeTold(changes);
        for (int i = 0; i < sections.capacity(); i++) {
            Section s = sections.valueAt(i);
            if (s == null) {
                continue;
            }
            harvest(s, sections.keyAt(i), changes, all, (i + now) % LOOK == 0);
        }
        Section zero = sections.zeroValue();
        if (zero != null) {
            harvest(zero, 0L, changes, all, now % LOOK == 0);
        }
        // All of them: players who travel leave more than one a tick behind.
        for (int i = 0; i < expiredCount; i++) {
            sections.remove(expired[i]);
        }
        expiredCount = 0;
    }

    private void harvest(Section s, long key, TickChanges changes, boolean all, boolean turn) {
        if (!s.gone && tick - s.near <= KEEP) {
            look(s, changes, all, turn);
            return;
        }
        if (expiredCount == expired.length) {
            expired = Arrays.copyOf(expired, 2 * expiredCount);
        }
        expired[expiredCount++] = key;
    }

    private void takeTold(TickChanges changes) {
        for (int i = 0; i < toldCount; i++) {
            int x = BlockKeys.x(told[i]);
            int y = BlockKeys.y(told[i]);
            int z = BlockKeys.z(told[i]);
            Section s = sections.get(BlockKeys.key(x >> 4, y >> 4, z >> 4));
            char[] now = s == null || s.gone ? null : source.section(s.x, s.y, s.z);
            int at = BlockKeys.index(x, y, z);
            if (now == null || now[at] == s.ids[at]) {
                continue;
            }
            int count = source.unsent(s.x, s.y, s.z, unsent);
            if (count != ANY && !isUnsent(at, count)) {
                take(s, at, now[at], changes);
            }
        }
        toldCount = 0;
        if (told.length > MAX_TOLD) {
            told = new long[64];
        }
    }

    private void take(Section s, int at, char now, TickChanges changes) {
        if (s.ids == EMPTY) {
            s.ids = new char[4096];
        }
        changes.changed(cell(s, at), state(s.ids[at]));
        s.ids[at] = now;
    }

    private void look(Section s, TickChanges changes, boolean all, boolean turn) {
        if (all || s.sent) {
            s.sent = false;
            compare(s, changes, true);
        } else if (turn) {
            compare(s, changes, false);
        }
    }

    /** {@code told}: what changed was sent; otherwise the clients have yet to be told, if they ever are. */
    private void compare(Section s, TickChanges changes, boolean told) {
        char[] now = source.section(s.x, s.y, s.z);
        if (now == null) {
            s.gone = true;
            return;
        }
        int count = source.unsent(s.x, s.y, s.z, unsent);
        if (count == ANY) {
            changes.pendingSection(BlockKeys.key(s.x, s.y, s.z));
            s.sent = true;
            return;
        }
        for (int i = 0; i < count; i++) {
            changes.pending(cell(s, unsent[i]));
        }
        if (Arrays.equals(now, s.ids)) {
            return;
        }
        for (int i = 0; i < 4096; i++) {
            if (now[i] != s.ids[i] && (told || s.ids[i] != UNSENT) && !isUnsent(i, count)) {
                take(s, i, told ? now[i] : UNSENT, changes);
            }
        }
    }

    private boolean isUnsent(int index, int count) {
        for (int i = 0; i < count; i++) {
            if (unsent[i] == index) {
                return true;
            }
        }
        return false;
    }

    private static long cell(Section s, int index) {
        return BlockKeys.key(s.x << 4 | index & 15, s.y << 4 | index >> 8, s.z << 4 | index >> 4 & 15);
    }

    /**
     * The block as the server had sent it after tick {@code when}, {@code id << 4 | data}; {@link BlockStates#UNKNOWN}
     * if the copy does not go back that far or does not reach there.
     */
    public int at(int x, int y, int z, int when) {
        if (y < 0 || y > 255) {
            return 0;
        }
        Section s = sections.get(BlockKeys.key(x >> 4, y >> 4, z >> 4));
        if (s == null || s.gone || when < s.since || when < from - 1 || when > tick) {
            return BlockStates.UNKNOWN;
        }
        for (int t = when + 1; t <= tick; t++) {
            int before = history[Math.floorMod(t, HISTORY)].before(BlockKeys.key(x, y, z));
            if (before != TickChanges.SAME) {
                return before;
            }
        }
        return state(s.ids[BlockKeys.index(x, y, z)]);
    }

    /** The first tick the copy of the block's section is of, or {@link Integer#MAX_VALUE} without one. */
    int since(int x, int y, int z) {
        Section s = sections.get(BlockKeys.key(x >> 4, y >> 4, z >> 4));
        return s == null || s.gone ? Integer.MAX_VALUE : s.since;
    }

    private static int state(char id) {
        return id == UNSENT ? BlockStates.UNKNOWN : id;
    }

    /** What tick {@code when} changed, or null if that is no longer known. */
    TickChanges changes(int when) {
        return when < from || when > tick ? null : history[Math.floorMod(when, HISTORY)];
    }
}
