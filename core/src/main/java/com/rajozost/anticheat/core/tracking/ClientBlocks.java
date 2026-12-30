package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BlockTable;
import com.rajozost.anticheat.core.util.LongObjectMap;

import java.util.Arrays;

/**
 * Which block one client of a modern server sees in a cell, when that is not simply the block in the server's world:
 * what was sent and not yet handled, what the client changed itself, and blocks a plugin showed only to it. The rest is
 * read from the world, so no chunk is copied per player.
 *
 * <p>A packet's sequence is {@code LatencyTracker.sentSequence()} when it was written: a client that has answered
 * transaction {@code n} has handled every packet with a lower sequence and none with a higher one; with the same one it
 * may have. So a cell has one state or, for that short time, the one before it or the one after it.
 *
 * <p>From 1.19 the client's own digs and clicks carry a number ({@code BlockStatePredictionHandler}): it shows what it
 * predicts, keeps what the server sends meanwhile to itself, and shows that once the server's
 * {@code BLOCK_CHANGED_ACK} for the number arrives. So what a client sees after its own click ends exactly there.
 *
 * <p>Written on the connection's network thread, read on the main thread (or a drain lane): every method holds the
 * monitor, which a reader of many cells takes once around them. Bounded: beyond {@link #MAX_CELLS} cells they are
 * dropped, and their chunks not known until their data is sent again.
 */
public final class ClientBlocks {

    /** The server's world, as it is now. */
    public interface World {
        /** The state in the cell, {@link BlockStates#UNKNOWN} if its chunk is not loaded. */
        int state(int x, int y, int z);

        /** True if the cell changed and the server has not yet sent that to anyone. */
        boolean unsent(int x, int y, int z);

        /** True if this client's player may break the cell's block with the first hit. */
        boolean breaks(int x, int y, int z);

        /** Which block stands in the cell, whatever its state: the number that {@link #stateOf} takes. */
        int block(int x, int y, int z);

        /**
         * The highest number among the client's digs and clicks that the server has handled and not answered yet, or -1:
         * what it will send as {@code BLOCK_CHANGED_ACK}.
         */
        int handled();
    }

    /** For {@link #act}: the client sets one of the block's states, and it is not known which. */
    public static int stateOf(int block) {
        return A_BLOCK - block;
    }

    private static final int A_BLOCK = -16;

    /** The client removed the block (a finished dig): the cell surely shows {@code predicted}. */
    public static final int GONE = 0;
    /** The client may have set {@code predicted} (a dig that may break at once, a block or a bucket's water placed). */
    public static final int MAYBE = 1;
    /** The client may have done to the cell what the server did (a door clicked). */
    public static final int AS_SERVER = 2;
    /**
     * A dig begun: as {@link #MAYBE} if the block may break at once ({@link #broken}, {@link World#breaks}), else
     * nothing.
     */
    public static final int START = 3;
    /** The client may have seen another block there than the server when it clicked it: nobody knows what it did to it. */
    public static final int OTHER = 4;
    /**
     * As far as was known the client did nothing to the cell, but that was {@link #guessed}. If a change of it was on
     * its way, the client may have set {@code predicted}, or anything if that is not known; else nothing.
     */
    public static final int LATE = 5;

    static final int MAX_CELLS = 1 << 14;
    /** Unloads kept after the client has handled them, before they are swept. */
    private static final int UNLOADS = 1024;
    /**
     * What a change reaches beyond its {@link OwnActions#NEIGHBOURS}, through blocks that had not joined what the
     * client sees beside them, each by one more.
     */
    private static final int STALE = 4;
    /** Where a click may have placed scaffolding, or a bucket's water: the server's change there is the client's too. */
    private static final int CLICK_REACH = 8;
    /** A block shown to this client alone is looked at again after so many transactions. */
    private static final int SHOWN_AGAIN = 20;

    // A cell's record: the states sent for it, oldest first, each with its sequence, and the state before the oldest.
    private static final int COUNT = 0;
    private static final int BEFORE = 1;
    /** What the client has answered when {@link #BEFORE} holds, or more: chunk data written later replaced it. */
    private static final int SINCE = 2;
    private static final int FIRST = 3;
    private static final int KEPT = 4;
    /** When it was last sent, in {@link #order}. */
    private static final int ORDER = FIRST + 2 * KEPT;
    private static final int RECORD = ORDER + 1;

    private final LongObjectMap<long[]> cells = new LongObjectMap<>();
    private final long[][] spare = new long[256][];
    private int spares;
    // Every cell with a record, in the order they may be dropped: {key, sequence to answer first}.
    private long[] queue = new long[64];
    private int head;
    private int queued;

    /** Counts what was sent, chunks and blocks: between two transactions only this tells which came first. */
    private long order;
    /** The transaction before the last block that was sent. */
    private long lastSent;
    /**
     * What the client had answered at the last call of {@link #settle}, at the one before and at the one before that. The
     * ticks to be read had answered as much as at the one before, and the tick before each what is {@link #kept}: cells
     * are dropped as of then. Less where a reader is farther behind.
     */
    private long oldest = Long.MIN_VALUE;
    private long older = Long.MIN_VALUE;
    private long kept = Long.MIN_VALUE;
    /**
     * What the client's last tick had answered ({@link #ticked}), as of now, of the last call of {@link #settle} and of
     * the one before: the client may have gone back ({@link #returns}) by the first tick after an answer.
     */
    private long ticked = Long.MIN_VALUE;
    private long tickedThen = Long.MIN_VALUE;
    private long tickedBefore = Long.MIN_VALUE;

    // Chunk column -> {sequence of its data or its unload; UNLOADED, LOADED or LOST; sequence of its last unload;
    // its data or unload in {@link #order}}.
    private static final long UNLOADED = 0;
    private static final long LOADED = 1;
    /** The client has it, but cells of it were dropped here ({@link #MAX_CELLS}). */
    private static final long LOST = 2;
    private final LongObjectMap<long[]> columns = new LongObjectMap<>();
    /** Every column the client has is in {@link #columns}: false if it joined before the plugin was loaded. */
    private boolean followed;
    private int unloads;
    private long[] scratch = new long[64];

    /** For the state before a change ({@link #BEFORE}). */
    private final LastReads reads = new LastReads();

    private final OwnActions own = new OwnActions();
    /** See {@link #keeps(boolean)}. */
    private boolean keeps = true;
    /** The last word of the server's on the cell that is looked at which the client surely had, and that it may have had. */
    private long surely;
    private long maybe;
    private final ActionResults results = new ActionResults();

    /** The most cells {@link #takeAgain} gives at once; more stay unknown until the server changes them. */
    public static final int AGAIN = 64;
    private final int[] sentAgain = new int[3 * AGAIN];
    private int again;

    private final PistonEvents pistons = new PistonEvents();

    private final CellStates found = new CellStates();
    /** {@link CellStates#guess} of the last {@link #peek}. */
    private boolean guessed;
    private long decidedBy;
    private final int[] nearby = new int[OwnActions.MAX];
    // See changedBefore and mayJoinAnew.
    private int cellX;
    private int cellY;
    private int cellZ;
    private boolean gathered;
    private boolean gatheredAround;
    private boolean lost;
    private long chunkSent;
    private long firstSent;
    private boolean hereLost;
    private long hereChunk;
    private long hereFirst;
    private boolean aroundLost;
    private long aroundChunk;
    private long aroundFirst;
    /** Actions and cells gone through so far: what a client can make a read cost is bounded, see the test. */
    long steps;

    private final BlockTable table;

    public ClientBlocks(BlockTable table) {
        this.table = table;
    }

    /**
     * Whether the client keeps to itself what the server says of a cell it changed until the server has answered that, and
     * then shows it: from 1.19 on. An older one shows what it did or was told last, so what the server says nothing of
     * stays as the client made it, and is sent again ({@link #takeAgain}).
     */
    public synchronized void keeps(boolean keeps) {
        this.keeps = keeps;
    }

    // Network thread: what the server writes.

    /** The join, a respawn, another dimension: every chunk is sent anew. */
    public synchronized void newWorld() {
        forget();
        columns.clear();
        unloads = 0;
        oldest = Long.MIN_VALUE;
        older = Long.MIN_VALUE;
        kept = Long.MIN_VALUE;
        ticked = Long.MIN_VALUE;
        tickedThen = Long.MIN_VALUE;
        tickedBefore = Long.MIN_VALUE;
        followed = true;
    }

    /**
     * The chunks stay, the blocks sent one by one are forgotten: they were kept as another release's client has them.
     * Until the client has handled those, what it sees there is not known.
     */
    public synchronized void forget() {
        for (int i = 0, n = cells.capacity(); i < n; i++) {
            release(cells.valueAt(i));
        }
        cells.clear();
        reads.clear();
        head = 0;
        queued = 0;
        own.clear();
        again = 0;
        pistons.clear();
    }

    /** Chunk data: the client gets the blocks as they were when it was built. */
    public synchronized void chunk(int chunkX, int chunkZ, long sequence) {
        column(chunkX, chunkZ, sequence, LOADED);
        for (int i = 0; i < own.size() && keeps; i++) {
            int a = own.at(i);
            if (own.answer[a] == Long.MAX_VALUE) {
                keepsBehind(a, sequence);
            }
        }
    }

    /**
     * Chunk data leaves alone what the client keeps for its own unanswered changes ({@code BlockStatePredictionHandler}):
     * with the answer it goes back to the state it was sent before that data, a block that only it was shown, or what
     * changed while it did not have the chunk.
     */
    private void keepsBehind(int a, long sequence) {
        for (int dx = -STALE; dx <= STALE; dx++) {
            for (int dz = -STALE; dz <= STALE; dz++) {
                int beside = Math.abs(dx) + Math.abs(dz);
                for (int dy = beside <= 1 ? -OwnActions.CHAIN : beside - STALE; dy <= STALE - beside; dy++) {
                    int x = own.x[a] + dx;
                    int y = own.y[a] + dy;
                    int z = own.z[a] + dz;
                    long[] r = cells.get(key(x, y, z));
                    if (r == null
                            ? beside + Math.abs(dy) <= OwnActions.NEIGHBOURS && unloadedSince(x, z, own.answered[a])
                            : replaced(r, x, z)) {
                        sent(x, y, z, BlockStates.UNKNOWN, sequence);
                    }
                }
            }
        }
    }

    public synchronized void unload(int chunkX, int chunkZ, long sequence) {
        if (++unloads >= UNLOADS) {
            dropUnloaded();
        }
        column(chunkX, chunkZ, sequence, UNLOADED);
    }

    private void column(int chunkX, int chunkZ, long sequence, long status) {
        lastSent = Math.max(lastSent, sequence);
        long key = columnKey(chunkX, chunkZ);
        long[] c = columns.get(key);
        if (c == null) {
            c = new long[] {0L, 0L, Long.MIN_VALUE, 0L};
            columns.put(key, c);
        }
        c[0] = sequence;
        c[3] = ++order;
        c[1] = status;
        if (status == UNLOADED) {
            c[2] = sequence;
        }
    }

    /** A block change. */
    public synchronized void sent(int x, int y, int z, int state, long sequence) {
        sent(x, y, z, state, sequence, false);
    }

    /** One of a packet's block changes; {@code more}: not the first of them. The client makes them all at once. */
    public synchronized void sent(int x, int y, int z, int state, long sequence, boolean more) {
        lastSent = Math.max(lastSent, sequence);
        long key = key(x, y, z);
        long[] r = cells.get(key);
        if (r == null) {
            if (cells.size() >= MAX_CELLS) {
                dropCells();
            }
            r = spares > 0 ? spare[--spares] : new long[RECORD];
            r[COUNT] = 0;
            int read = reads.find(x, y, z, key);
            r[BEFORE] = read < 0 ? BlockStates.UNKNOWN : reads.state(read);
            r[SINCE] = read < 0 ? sequence : reads.answered(read);
            cells.put(key, r);
            enqueue(key, sequence);
        } else {
            if (replaced(r, x, z)) {
                r[COUNT] = 0;
                r[BEFORE] = BlockStates.UNKNOWN;
                r[SINCE] = sequence;
            }
        }
        int n = (int) r[COUNT];
        if (n > 0 && r[FIRST + 2 * n - 2] == state && keeps) {
            return;
        }
        if (n == KEPT) {
            r[BEFORE] = r[FIRST];
            r[SINCE] = r[FIRST + 1] + 1;
            System.arraycopy(r, FIRST + 2, r, FIRST, 2 * KEPT - 2);
            n--;
        }
        r[FIRST + 2 * n] = state;
        r[FIRST + 2 * n + 1] = sequence;
        r[COUNT] = n + 1;
        r[ORDER] = more ? order : ++order;
    }

    /** {@code BLOCK_CHANGED_ACK}: the client drops its predictions up to {@code number}, and shows what it was sent. */
    public synchronized void answered(int number, long sequence) {
        own.answered(number, sequence);
    }

    /** A piston's block event: the client moves its blocks itself, in ticks of its own. */
    public synchronized void piston(int x, int y, int z, long nanos) {
        pistons.add(x, y, z, nanos);
    }

    // Network thread: what the client does.

    /** A tick of the client's, before anything asks about it; {@code answered} as for {@link #state}. */
    public synchronized void ticked(long answered) {
        ticked = answered;
    }

    /** Where the player stands as it does what follows ({@link #act}). */
    public synchronized void stands(double x, double y, double z) {
        own.stands(x, y, z);
    }

    /**
     * The client's own change of a cell ({@link #GONE}, {@link #MAYBE}, {@link #AS_SERVER}, {@link #START} or
     * {@link #OTHER}) with the number its packet carries; one packet may change several. {@code prior} is the server's
     * state as the packet arrived; {@code predicted} what the client sets: a state, {@link #stateOf} a block, or
     * {@link BlockStates#UNKNOWN};
     * {@code answered} and {@code sequence} the last transactions that the client had answered and the server had sent
     * by then.
     */
    public synchronized void act(int kind, int x, int y, int z, int prior, int predicted, int number, long nanos,
                                 long answered, long sequence) {
        own.drop(tickedBefore);
        int a = own.add(x, y, z, number, nanos, answered, sequence, order);
        own.kind[a] = kind;
        own.prior[a] = prior;
        own.predicted[a] = predicted <= A_BLOCK ? BlockStates.UNKNOWN : predicted;
        own.block[a] = predicted <= A_BLOCK ? A_BLOCK - predicted : -1;
        for (int chunkX = x - STALE >> 4; chunkX <= x + STALE >> 4; chunkX++) {
            for (int chunkZ = z - STALE >> 4; chunkZ <= z + STALE >> 4; chunkZ++) {
                long[] c = columns.get(columnKey(chunkX, chunkZ));
                if (keeps && c != null && c[1] == LOADED && c[0] >= answered) {
                    keepsBehind(a, c[0]);
                }
            }
        }
    }

    // Main thread.

    /**
     * What the client sees in the cell in a tick that had answered transaction {@code answered} and whose flying packet
     * arrived at {@code tick}: a state, two ({@link BlockStates#either}) or {@link BlockStates#UNKNOWN}, also where it
     * may have no chunk.
     *
     * @param now    the state in the server's world
     * @param unsent {@link World#unsent}
     */
    public synchronized int state(int x, int y, int z, int now, boolean unsent, long answered, long tick) {
        int state = look(x, y, z, now, unsent, answered, tick, true);
        decidedBy = found.decidedBy();
        return state;
    }

    /** {@link CellStates#decidedBy} of the last {@link #state}. */
    public synchronized long decidedBy() {
        return decidedBy;
    }

    /**
     * As {@link #state} on the network thread, for what the client saw when it clicked. {@code now} may already be a
     * block that was sent but not told here yet: nothing is remembered of it, and it counts only where a reader has not
     * found another one before ({@link #guessed}).
     */
    public synchronized int peek(int x, int y, int z, int now, boolean unsent, long answered, long tick) {
        int saw = look(x, y, z, now, unsent, answered, tick, false);
        guessed = found.guess;
        return saw;
    }

    /** True if the last {@link #peek} had only the server's block to go by: what depends on it is {@link #LATE}. */
    public synchronized boolean guessed() {
        return guessed;
    }

    private int look(int x, int y, int z, int now, boolean unsent, long answered, long tick, boolean remember) {
        found.clear();
        long columnSince = Long.MIN_VALUE;
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        if (now == BlockStates.UNKNOWN || answered < kept || (c == null ? followed : c[1] != LOADED || c[0] >= answered)) {
            return BlockStates.UNKNOWN;
        }
        if (c != null) {
            columnSince = c[0];
        }
        long key = key(x, y, z);
        long[] r = cells.isEmpty() ? null : cells.get(key);
        if (r == null) {
            int before = read(x, y, z, key, columnSince);
            if (unsent || !remember && before != BlockStates.UNKNOWN) {
                found.addBefore(before, true);
            } else {
                if (remember) {
                    reads.found(x, y, z, key, now, answered, columnSince);
                }
                found.guess = true;
                found.add(now);
            }
        } else {
            sentStates(r, c != null && c[3] > r[ORDER], columnSince, answered, now, unsent);
        }
        if ((r != null || unsent) && pistons.near(x, y, z, tick)) {
            found.lose();
        }
        if (own.size() > 0) {
            words(r != null && (c == null || c[3] <= r[ORDER]) ? r : null, columnSince, answered);
            ownStates(r, x, y, z, now, unsent, columnSince, answered, tick);
        }
        return found.state();
    }

    /** True if a piston may be moving blocks, and the player with them, in reach of the cell at {@code tick}. */
    synchronized boolean nearPiston(int x, int y, int z, long tick) {
        return pistons.near(x, y, z, tick);
    }

    /**
     * Where the client may have gone back to by the tick without a word of the server's: once it has the answer to an own
     * change and the block that it restores collides with its player, it puts the player where that stood as it made the
     * change ({@code ClientLevel.syncBlockState}). Three numbers each into {@code out}, the latest first, as far as they
     * fit; returns how many there are: after the server hung, all that it changed meanwhile. Not what it surely did
     * before a packet that had answered {@code since}: that one tells of it. Nowhere for one that keeps nothing
     * ({@link #keeps(boolean)}).
     */
    public synchronized int returns(long since, long answered, long tick, double[] out) {
        return keeps ? own.returns(since, answered, tick, out) : 0;
    }

    /** What the server's packets leave in the cell: the newest state the client has handled, or that and the next. */
    private void sentStates(long[] r, boolean replaced, long columnSince, long answered, int now, boolean unsent) {
        if (replaced) {
            found.guess = true;
            found.add(unsent ? BlockStates.UNKNOWN : now);
            return;
        }
        int n = (int) r[COUNT];
        int newest = n - 1;
        while (newest >= 0 && r[FIRST + 2 * newest + 1] >= answered) {
            newest--;
        }
        if (newest >= 0) {
            found.add((int) r[FIRST + 2 * newest]);
        } else {
            found.addBefore((int) r[BEFORE], r[SINCE] > columnSince && r[SINCE] <= answered);
        }
        for (int i = newest + 1; i < n && r[FIRST + 2 * i + 1] == answered; i++) {
            found.event = i == n - 1 ? r[ORDER] : CellStates.ALONE;
            found.add((int) r[FIRST + 2 * i]);
        }
        found.event = CellStates.ALONE;
    }

    /** {@link #surely} and {@link #maybe}; {@code r} is null if chunk data replaced it. */
    private void words(long[] r, long columnSince, long answered) {
        surely = columnSince;
        maybe = columnSince;
        for (int i = r == null ? -1 : (int) r[COUNT] - 1; i >= 0 && surely == columnSince; i--) {
            long sent = r[FIRST + 2 * i + 1];
            maybe = sent <= answered ? Math.max(maybe, sent) : maybe;
            surely = sent < answered ? Math.max(surely, sent) : surely;
        }
        if (r != null && r[COUNT] == KEPT && r[FIRST + 1] > answered) {
            maybe = Math.max(maybe, answered); // an earlier word may have been dropped
        }
    }

    /** What the client's own digs and clicks before the tick leave in the cell, until it has the server's answer. */
    private void ownStates(long[] r, int x, int y, int z, int now, boolean unsent, long columnSince, long answered,
                           long tick) {
        int near = near(x, y, z, columnSince, answered, tick);
        at(x, y, z);
        for (int n = near - 1; n >= 0 && (found.unseen || !found.unclear); n--) {
            steps++;
            int a = nearby[n];
            int away = own.away(a, x, y, z);
            // Beside it the client may have had to wait for the server's word: sand falls only then.
            found.event = away == 0 ? -1L - own.number[a] : CellStates.ALONE;
            if (away > OwnActions.NEIGHBOURS) {
                if (unsent || r != null && r[FIRST + 2 * (int) r[COUNT] - 1] >= own.sequence[a]) {
                    found.add(now);
                }
                // A fence hands the change on only if it had not joined what the client sees beside it: a block in
                // flight or shown to this client alone, or one that a plugin set without a word to its neighbours.
                if ((found.either(this, BlockTable.JOINS) || r != null && hadJoined())
                        && (own.chained(a, x, y, z) || away <= STALE || mayJoinAnew(a))) {
                    found.lose();
                }
                continue;
            }
            boolean here = away == 0;
            if (columnSince >= own.answered[a] || here && own.kind[a] == OTHER) {
                // Chunk data may have come after it and replaced what the client had set. Or nobody knows what it set.
                found.lose();
                continue;
            }
            if (here && found.unseen && own.prior[a] != BlockStates.UNKNOWN && !changedBefore(a)) {
                // The first change of a cell nobody had looked at: the server still held the old state as it arrived.
                found.unseen = false;
                found.unclear = false;
                found.guess = true;
                found.add(own.prior[a]);
            }
            if (here && own.kind[a] != AS_SERVER && own.predicted[a] != BlockStates.UNKNOWN) {
                found.add(own.predicted[a]);
                continue;
            }
            if (!own.seen[a]) {
                // The server's world does not show yet what it makes of it.
                found.lose();
                continue;
            }
            int made = made(a, x, y, z);
            found.add(made == ActionResults.NOT_KEPT ? now : made);
            if (here) {
                // The server did nothing there, but the client may have set something. Or not what the server did.
                if (!own.done[a] || mayJoinAnew(a)) {
                    found.lose();
                }
            } else if (found.either(this, BlockTable.JOINS)) {
                // Refused, or not the last of its tick: the server never joined the blocks beside it as the client did.
                // Or the client joined them to something else than the server.
                if (!own.done[a] || made == ActionResults.NOT_KEPT || mayJoinAnew(a)) {
                    found.lose();
                }
            } else if (changedBefore(a) && hadJoined()) {
                // The client may have joined a block that the server no longer had.
                found.lose();
            }
        }
    }

    /**
     * The actions that may show in the cell in the tick, the latest first, into {@link #nearby}; returns how many. One
     * whose answer the client has still does if a later one, made before that answer came, joined the cell anew and is
     * not answered, or is held on by a later one still. With a dig that is not answered the cell is what that left
     * ({@link CellStates#only}), whatever was before. Where the client does not keep the server's word to itself, that
     * replaces what it did before.
     */
    private int near(int x, int y, int z, long columnSince, long answered, long tick) {
        int near = 0;
        // An action beside the cell that was answered then or later is held on by those after it.
        long held = answered;
        for (int i = own.size() - 1; i >= 0; i--) {
            steps++;
            int a = own.at(i);
            int away = own.away(a, x, y, z);
            if (away > CLICK_REACH && !own.chained(a, x, y, z) || own.nanos[a] > tick || own.kind[a] == LATE) {
                continue;
            }
            if (!keeps && surely > own.answered[a]) {
                continue;
            }
            if (away == 0 && own.kind[a] == GONE && own.answer[a] > answered
                    && (keeps ? columnSince : maybe) < own.answered[a]) {
                found.only(own.predicted[a]);
                return near;
            }
            if (own.answer[a] < held) {
                continue;
            }
            if (own.answer[a] >= answered || away > 0 || own.predicted[a] == BlockStates.UNKNOWN
                    || is(own.predicted[a], BlockTable.JOINS)) {
                nearby[near++] = a;
            }
            if (keeps && away <= OwnActions.NEIGHBOURS) {
                held = Math.min(held, own.answered[a]);
            }
        }
        return near;
    }

    /** The server's state in a cell by the action's as it had handled it, before what else happened in that tick. */
    private int made(int a, int x, int y, int z) {
        return results.at(a, x - own.x[a], y - own.y[a], z - own.z[a]);
    }

    // What was sent of the cell of {@link #at} and of those around it, for any action: gathered once, when first asked for.

    private void at(int x, int y, int z) {
        cellX = x;
        cellY = y;
        cellZ = z;
        gathered = false;
        gatheredAround = false;
    }

    /** True if the client may have had another block there than the server when it acted: one in flight, or its own. */
    private boolean changedBefore(int a) {
        if (!gathered) {
            gathered = true;
            lost = false;
            chunkSent = Long.MIN_VALUE;
            firstSent = Long.MAX_VALUE;
            gather(0, 0, 0);
            for (int i = 0; i < own.size() && !lost; i++) {
                steps++;
                gaveBack(own.at(i), 0);
            }
            hereLost = lost;
            hereChunk = chunkSent;
            hereFirst = firstSent;
        }
        return hereLost || hereChunk >= own.answered[a] || hereFirst <= own.behind[a];
    }

    /** True if the client may have had other blocks around the cell, or around the vine or wall above it. */
    private boolean mayJoinAnew(int a) {
        if (own.apart[a]) {
            return true;
        }
        if (!gatheredAround) {
            gatheredAround = true;
            lost = false;
            chunkSent = Long.MIN_VALUE;
            firstSent = Long.MAX_VALUE;
            for (int dy = -1; dy <= 2; dy++) {
                gather(0, dy, 0);
            }
            for (int dy = 0; dy <= 1; dy++) {
                gather(-1, dy, 0);
                gather(1, dy, 0);
                gather(0, dy, -1);
                gather(0, dy, 1);
            }
            for (int i = 0; i < own.size() && !lost; i++) {
                steps++;
                gaveBack(own.at(i), 1);
            }
            aroundLost = lost;
            aroundChunk = chunkSent;
            aroundFirst = firstSent;
        }
        return aroundLost || aroundChunk >= own.answered[a] || aroundFirst <= own.behind[a];
    }

    private void gather(int dx, int dy, int dz) {
        steps++;
        int x = cellX + dx;
        int z = cellZ + dz;
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        if (c == null) {
            lost |= followed;
        } else {
            lost |= c[1] == UNLOADED;
            chunkSent = Math.max(chunkSent, c[0]);
        }
        long[] r = cells.get(key(x, cellY + dy, z));
        if (r != null) {
            firstSent = Math.min(firstSent, r[FIRST + 1]);
        }
    }

    /** Chunk data gave a cell that was gathered back what the action had changed. */
    private void gaveBack(int a, int around) {
        int beside = Math.abs(cellX - own.x[a]) + Math.abs(cellZ - own.z[a]);
        int dy = own.y[a] - cellY;
        if (beside == 0 ? dy >= -around && dy <= 2 * around : beside <= around && (dy == 0 || dy == 1)) {
            long[] c = columns.get(columnKey(own.x[a] >> 4, own.z[a] >> 4));
            lost |= c != null && c[0] >= own.answered[a];
        }
    }

    /** False if none of the states the client may have had in the cell joins its neighbours. */
    private boolean hadJoined() {
        long[] r = cells.get(key(cellX, cellY, cellZ));
        long[] c = columns.get(columnKey(cellX >> 4, cellZ >> 4));
        if (r == null || r[BEFORE] == BlockStates.UNKNOWN || c != null && r[SINCE] <= c[0]
                || is((int) r[BEFORE], BlockTable.JOINS)) {
            return true;
        }
        for (int i = (int) r[COUNT] - 1; i >= 0; i--) {
            if (is((int) r[FIRST + 2 * i], BlockTable.JOINS)) {
                return true;
            }
        }
        return false;
    }

    boolean is(int state, int trait) {
        return BlockTable.holds(state) && table.is(state, trait);
    }

    /**
     * The server handles a dig that may break the block at once. Whether it may is known only now: later in the same
     * server tick the player may have jumped or taken another tool, and the server may still refuse the dig.
     */
    public synchronized void broken(int x, int y, int z) {
        own.broken(x, y, z);
    }

    /**
     * Drops the cells whose changes the client has handled and that show what the world holds: once per tick, before
     * the reads. One that shows something else keeps its state: a block that a plugin showed to this client alone.
     *
     * @param last    the client's last answered transaction. The ticks to be read may have answered less, but not less
     *                than at the last call
     * @param whole   all that the server has sent was told here. If not, no tick may be read, and one that waits may
     *                have answered as little as at the last call for which it was
     * @param behind  what the client had answered in the tick before the first that a slower reader has still to read,
     *                {@code Long.MAX_VALUE} if there is none
     */
    public synchronized void settle(World world, long last, boolean whole, long behind) {
        own.drop(tickedBefore);
        int handled = world.handled();
        boolean later = false;
        for (int i = own.size() - 1; i >= 0; i--) {
            int a = own.at(i);
            boolean first = !own.seen[a] && own.isHandled(a, handled);
            if (own.kind[a] == LATE) {
                if (!whole || !first) {
                    continue;
                }
                if (!late(world, a)) {
                    own.seen[a] = true;
                    own.y[a] = OwnActions.NOWHERE;
                    continue;
                }
                own.kind[a] = own.predicted[a] == BlockStates.UNKNOWN ? OTHER : MAYBE;
            }
            boolean told = whole && own.behind[a] == OwnActions.NOT_YET && (first || own.seen[a]);
            if (told) {
                own.behind[a] = Math.max(lastSent, own.sequence[a]);
            }
            if (first) {
                own.seen[a] = true;
                if (own.kind[a] == START && !brokeNothing(world, a)) {
                    own.kind[a] = MAYBE;
                }
            }
            if (told && own.kind[a] == START) {
                at(own.x[a], own.y[a], own.z[a]);
                if (!changedBefore(a)) {
                    own.y[a] = OwnActions.NOWHERE;
                    continue;
                }
                own.kind[a] = MAYBE;
            }
            if (first) {
                results.keep(world, a, own.x[a], own.y[a], own.z[a]);
                own.apart[a] = apart(world, a);
                int now = made(a, own.x[a], own.y[a], own.z[a]);
                // Of the block that it set: somebody else's may stand there by the same tick, and it was refused.
                own.done[a] = !later && own.kind[a] != OTHER && (own.predicted[a] == BlockStates.UNKNOWN
                        ? now != own.prior[a] && !own.follows(i, handled) && own.block[a] >= 0
                                && world.block(own.x[a], own.y[a], own.z[a]) == own.block[a]
                        : now == own.predicted[a]);
                later = true;
            }
            if (told) {
                rejoined(world, a);
            }
        }
        if (!whole) {
            return;
        }
        kept = Math.max(kept, Math.min(older, behind));
        older = oldest;
        oldest = last;
        long answered = kept;
        tickedBefore = Math.max(tickedBefore, Math.min(tickedThen, behind));
        tickedThen = ticked;
        for (int left = queued; left > 0 && queue[head + 1] < answered; left--) {
            long key = queue[head];
            head = head + 2 & queue.length - 1;
            queued--;
            long[] r = cells.get(key);
            int newest = FIRST + 2 * (int) r[COUNT] - 2;
            int x = (int) (key >> 38);
            int y = (int) (key << 26 >> 52);
            int z = (int) (key << 38 >> 38);
            long[] c = columns.get(columnKey(x >> 4, z >> 4));
            boolean replaced = c == null ? followed : c[1] == UNLOADED || c[3] > r[ORDER] && c[0] < answered;
            if (!replaced) {
                int now = world.state(x, y, z);
                if (r[newest + 1] >= answered || now == BlockStates.UNKNOWN || world.unsent(x, y, z)
                        || own.near(x, y, z)) {
                    enqueue(key, Math.max(r[newest + 1], answered));
                    continue;
                }
                if (now != r[newest]) {
                    enqueue(key, answered + SHOWN_AGAIN);
                    continue;
                }
                if (reads.find(x, y, z, key) >= 0) {
                    reads.put(x, y, z, key, now, answered);
                }
            }
            cells.remove(key);
            release(r);
        }
    }

    /** True if the server's block that a {@link #LATE} action was judged by was still on its way to the client. */
    private boolean late(World world, int a) {
        int x = own.x[a];
        int y = own.y[a];
        int z = own.z[a];
        long[] r = cells.get(key(x, y, z));
        if (r != null && r[ORDER] > own.order[a]) {
            for (int i = (int) r[COUNT] - 1; i >= 0 && r[FIRST + 2 * i + 1] >= own.sequence[a]; i--) {
                if (r[FIRST + 2 * i] == own.prior[a]) {
                    return true;
                }
            }
        }
        return world.unsent(x, y, z) && world.state(x, y, z) == own.prior[a];
    }

    private boolean brokeNothing(World world, int a) {
        int x = own.x[a];
        int y = own.y[a];
        int z = own.z[a];
        return world.state(x, y, z) == own.prior[a] && !world.breaks(x, y, z);
    }

    /**
     * True if the server's blocks near the action may have changed in the same tick in a way that its client knows
     * nothing of yet: one lost what held it, which only the server takes away and tells its neighbours of, or somebody
     * else set one.
     */
    private boolean apart(World world, int a) {
        int reach = STALE + 1;
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dz = Math.abs(dy) - reach; dz <= reach - Math.abs(dy); dz++) {
                int left = reach - Math.abs(dy) - Math.abs(dz);
                for (int dx = -left; dx <= left; dx++) {
                    if ((dx | dy | dz) != 0 && world.unsent(own.x[a] + dx, own.y[a] + dy, own.z[a] + dz)
                            && !joinedAnew(world, own.x[a] + dx, own.y[a] + dy, own.z[a] + dz)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** True if a cell that changed is another one the client acted on, or as far as is known only joined those beside it. */
    private boolean joinedAnew(World world, int x, int y, int z) {
        int now = world.state(x, y, z);
        if (now == 0) {
            return false;
        }
        for (int i = own.size() - 1; i >= 0; i--) {
            if (own.away(own.at(i), x, y, z) == 0) {
                return true;
            }
        }
        return is(now, BlockTable.JOINS) && is(told(x, y, z), BlockTable.JOINS);
    }

    /** What the server last told of a cell, or what a reader found there; not known if that may be older. */
    private int told(int x, int y, int z) {
        long key = key(x, y, z);
        long[] r = cells.get(key);
        if (r != null) {
            return replaced(r, x, z) ? BlockStates.UNKNOWN : (int) r[FIRST + 2 * (int) r[COUNT] - 2];
        }
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        return read(x, y, z, key, c == null ? Long.MIN_VALUE : c[0]);
    }

    /** What a reader last found in the cell, if that was after its chunk's data. */
    private int read(int x, int y, int z, long key, long columnSince) {
        int read = reads.find(x, y, z, key);
        return read >= 0 && reads.answered(read) > columnSince ? reads.state(read) : BlockStates.UNKNOWN;
    }

    /**
     * With the answer the client goes back to what a cell was when it set it, but one that it set twice for the same
     * click keeps the state in between ({@code ClientLevel.setBlock} keeps the old state after it has told the blocks
     * beside): a fence that a refused dig parted from its neighbour, and that joined another one anew in return, stays
     * parted. Only blocks beside that had not joined what they stand next to do so. The server knows nothing of it, so
     * where it may have come to that the state is not known, and is to be sent again ({@link #takeAgain}). So is all that a
     * client that {@link #keeps(boolean) keeps} nothing may have changed and the server said nothing of.
     */
    private void rejoined(World world, int a) {
        boolean alike = own.done[a] && (keeps || wereAlike(a));
        for (int dx = -STALE; dx <= STALE; dx++) {
            for (int dz = -STALE; dz <= STALE; dz++) {
                int beside = Math.abs(dx) + Math.abs(dz);
                for (int dy = beside - STALE; dy <= STALE - beside; dy++) {
                    int x = own.x[a] + dx;
                    int y = own.y[a] + dy;
                    int z = own.z[a] + dz;
                    int now = world.state(x, y, z);
                    at(x, y, z);
                    long[] r = cells.get(key(x, y, z));
                    int shown = r == null || replaced(r, x, z) ? now : (int) r[FIRST + 2 * (int) r[COUNT] - 2];
                    boolean here = beside == 0 && dy == 0;
                    boolean agree = here && own.kind[a] == GONE && now == own.predicted[a];
                    if (here ? keeps || agree && shown == now
                            : !is(now, BlockTable.JOINS) && !is(shown, BlockTable.JOINS)
                                    || alike && !mayJoinAnew(a)) {
                        continue;
                    }
                    if (keeps ? r != null && r[FIRST + 2 * (int) r[COUNT] - 1] > own.sequence[a]
                            : world.unsent(x, y, z) || toldSince(a, x, z, r)) {
                        continue;
                    }
                    long since = own.answer[a] != Long.MAX_VALUE ? own.answer[a]
                            : keeps ? lastSent : Math.max(lastSent, own.sequence[a]);
                    sent(x, y, z, agree ? now : BlockStates.UNKNOWN,
                            r == null ? since : Math.max(since, r[FIRST + 2 * (int) r[COUNT] - 1]));
                    if (shown == now && !world.unsent(x, y, z) && again < sentAgain.length / 3) {
                        sentAgain[3 * again] = x;
                        sentAgain[3 * again + 1] = y;
                        sentAgain[3 * again++ + 2] = z;
                    }
                }
            }
        }
    }

    /** True if the client surely had the server's blocks around the action, so that it joined them as the server did. */
    private boolean wereAlike(int a) {
        for (int dx = -STALE; dx <= STALE; dx++) {
            for (int dz = Math.abs(dx) - STALE; dz <= STALE - Math.abs(dx); dz++) {
                int up = STALE - Math.abs(dx) - Math.abs(dz);
                for (int dy = -up; dy <= up; dy++) {
                    at(own.x[a] + dx, own.y[a] + dy, own.z[a] + dz);
                    if (changedBefore(a)) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** True if the client was told of the cell after the action, so that it shows nothing of that any more. */
    private boolean toldSince(int a, int x, int z, long[] r) {
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        return c != null && (c[0] > own.answered[a] || c[3] > own.order[a])
                || r != null && (r[FIRST + 2 * (int) r[COUNT] - 1] > own.answered[a] || r[ORDER] > own.order[a]);
    }

    /**
     * The cells whose block is to be sent to this client again, as the server has it: three numbers each in {@code out},
     * which holds {@link #AGAIN} of them. Main thread, after {@link #settle}.
     */
    public synchronized int takeAgain(int[] out) {
        int n = again;
        System.arraycopy(sentAgain, 0, out, 0, 3 * n);
        again = 0;
        return n;
    }

    private boolean unloadedSince(int x, int z, long sequence) {
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        return c != null && c[1] == LOADED && c[2] >= sequence;
    }

    /** True if chunk data written later replaced all that was sent for the cell. */
    private boolean replaced(long[] r, int x, int z) {
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        return c != null && c[3] > r[ORDER];
    }

    private void enqueue(long key, long sequence) {
        if (queued * 2 == queue.length) {
            long[] q = new long[queue.length * 2];
            System.arraycopy(queue, head, q, 0, queue.length - head);
            System.arraycopy(queue, 0, q, queue.length - head, head);
            queue = q;
            head = 0;
        }
        int at = head + queued * 2 & queue.length - 1;
        queue[at] = key;
        queue[at + 1] = sequence;
        queued++;
    }

    /** More cells than are followed (a huge edit of the world): their chunks are not known until sent again. */
    private void dropCells() {
        for (int i = 0, n = cells.capacity(); i < n; i++) {
            if (cells.valueAt(i) != null) {
                lose(cells.keyAt(i));
                release(cells.valueAt(i));
            }
        }
        if (cells.zeroValue() != null) {
            lose(0L);
            release(cells.zeroValue());
        }
        cells.clear();
        head = 0;
        queued = 0;
    }

    private void lose(long key) {
        int chunkX = (int) (key >> 42);
        int chunkZ = (int) (key << 38 >> 42);
        long[] c = columns.get(columnKey(chunkX, chunkZ));
        if (c == null) {
            column(chunkX, chunkZ, -1L, LOST);
        } else if (c[1] == LOADED) {
            c[1] = LOST;
        }
    }

    /** The columns whose unload the client has handled: like those it never had. */
    private void dropUnloaded() {
        int n = 0;
        unloads = 0;
        for (int i = 0, slots = columns.capacity(); i < slots; i++) {
            long[] c = columns.valueAt(i);
            if (c != null && c[1] == UNLOADED && c[0] >= kept) {
                unloads++;
            } else if (c != null && c[1] == UNLOADED) {
                if (n == scratch.length) {
                    scratch = Arrays.copyOf(scratch, n * 2);
                }
                scratch[n++] = columns.keyAt(i);
            }
        }
        for (int i = 0; i < n; i++) {
            columns.remove(scratch[i]);
        }
    }

    private void release(long[] r) {
        if (r != null && spares < spare.length) {
            spare[spares++] = r;
        }
    }

    private static long columnKey(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (y & 0xFFFL) << 26 | z & 0x3FFFFFFL;
    }
}
