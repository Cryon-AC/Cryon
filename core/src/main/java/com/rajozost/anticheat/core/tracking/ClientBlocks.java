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
    }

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
    static final int MAX_ACTIONS = 128;
    /** Unloads kept after the client has handled them, before they are swept. */
    private static final int UNLOADS = 1024;
    /** The cells a change reaches at once through its neighbours' shapes: fences, stairs, the other half of a door. */
    private static final int NEIGHBOURS = 2;
    /** And through blocks that had not joined what the client sees beside them, each by one more. */
    private static final int STALE = 4;
    /** Vines and walls hand it on down their column. */
    private static final int CHAIN = 64;
    /** Where a click may have placed scaffolding, or a bucket's water: the server's change there is the client's too. */
    private static final int CLICK_REACH = 8;
    /** The {@code y} of a {@link #START} that broke nothing, or a {@link #LATE} that was not: near no cell. */
    private static final int NOWHERE = 1 << 20;
    /** A block shown to this client alone is looked at again after so many transactions. */
    private static final int SHOWN_AGAIN = 20;
    private static final int PISTONS = 16;
    /** Twelve pushed blocks and the head. */
    private static final int PISTON_REACH = 13;
    /** How long a client may be moving a piston's blocks after the server wrote its event: the ping and three ticks. */
    private static final long PISTON_NANOS = 2_000_000_000L;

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

    // What a reader last found in the cells near the player, for the state before a change ({@link #BEFORE}).
    private static final int MEMORY = 512;
    private final long[] memoryKey = new long[MEMORY];
    private final int[] memoryState = new int[MEMORY];
    private final long[] memorySequence = new long[MEMORY];

    // The client's own digs and clicks the server's answer to which it may not have handled, oldest first (a ring).
    private final int[] actionX = new int[MAX_ACTIONS];
    private final int[] actionY = new int[MAX_ACTIONS];
    private final int[] actionZ = new int[MAX_ACTIONS];
    private final int[] actionKind = new int[MAX_ACTIONS];
    private final int[] actionNumber = new int[MAX_ACTIONS];
    private final int[] actionPrior = new int[MAX_ACTIONS];
    private final int[] actionPredicted = new int[MAX_ACTIONS];
    private final long[] actionNanos = new long[MAX_ACTIONS];
    /** The last transaction the client had answered and the last one the server had sent when the action arrived. */
    private final long[] actionAnswered = new long[MAX_ACTIONS];
    private final long[] actionSequence = new long[MAX_ACTIONS];
    /** What was sent up to then may have been so before the server handled the action; {@link #NOT_YET} known. */
    private final long[] actionBehind = new long[MAX_ACTIONS];
    /** The server did as the client, and the world shows it: not one of several it handled in the same tick. */
    private final boolean[] actionDone = new boolean[MAX_ACTIONS];
    private final boolean[] actionSeen = new boolean[MAX_ACTIONS];
    /** {@link #fell}: what the blocks around it joined on the server need not be what they joined on the client. */
    private final boolean[] actionFell = new boolean[MAX_ACTIONS];
    /** {@link #order} as the action arrived. */
    private final long[] actionOrder = new long[MAX_ACTIONS];
    /** The sequence of the server's answer, {@link Long#MAX_VALUE} until it is written. */
    private final long[] actionAnswer = new long[MAX_ACTIONS];
    /** Where the player stood at the action. */
    private final double[] actionStood = new double[3 * MAX_ACTIONS];
    private final double[] stands = new double[3];
    private static final long NOT_YET = Long.MAX_VALUE;
    private int firstAction;
    private int actions;
    // What the last actions had made of the cells around theirs when the server had handled them.
    private static final int SNAPSHOTS = 16;
    private final int[] madeBy = new int[SNAPSHOTS];
    private final int[] made = new int[SNAPSHOTS * 125];

    /** The most cells {@link #takeAgain} gives at once; more stay unknown until the server changes them. */
    public static final int AGAIN = 64;
    private final int[] sentAgain = new int[3 * AGAIN];
    private int again;

    private final int[] pistonAt = new int[PISTONS * 3];
    private final long[] pistonNanos = new long[PISTONS];
    private int pistons;

    // The states found for one cell.
    private static final int NONE = -2;
    private static final int NOT_KEPT = -3;
    private int one;
    private int other;
    private boolean unclear;
    /** {@link #unclear} because the state before a change was never read. */
    private boolean unseen;
    /** The server's world was asked, or what it held at an earlier action. */
    private boolean guess;
    /** {@link #guess} of the last {@link #peek}. */
    private boolean guessed;
    private final int[] nearby = new int[MAX_ACTIONS];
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
    private final boolean predicts;

    /** @param predicts the client keeps its own prediction until the server's answer (1.19+) */
    public ClientBlocks(BlockTable table, boolean predicts) {
        this.table = table;
        this.predicts = predicts;
        Arrays.fill(memoryKey, Long.MIN_VALUE);
    }

    // Network thread: what the server writes.

    /** The join, a respawn, another dimension: every chunk is sent anew. */
    public synchronized void newWorld() {
        for (int i = 0, n = cells.capacity(); i < n; i++) {
            release(cells.valueAt(i));
        }
        cells.clear();
        columns.clear();
        unloads = 0;
        Arrays.fill(memoryKey, Long.MIN_VALUE);
        head = 0;
        queued = 0;
        actions = 0;
        again = 0;
        pistons = 0;
        oldest = Long.MIN_VALUE;
        older = Long.MIN_VALUE;
        kept = Long.MIN_VALUE;
        ticked = Long.MIN_VALUE;
        tickedThen = Long.MIN_VALUE;
        tickedBefore = Long.MIN_VALUE;
        followed = true;
    }

    /** Chunk data: the client gets the blocks as they were when it was built. */
    public synchronized void chunk(int chunkX, int chunkZ, long sequence) {
        column(chunkX, chunkZ, sequence, LOADED);
        for (int i = 0; predicts && i < actions; i++) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            if (actionAnswer[a] == Long.MAX_VALUE) {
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
                for (int dy = beside <= 1 ? -CHAIN : beside - STALE; dy <= STALE - beside; dy++) {
                    int x = actionX[a] + dx;
                    int y = actionY[a] + dy;
                    int z = actionZ[a] + dz;
                    long[] r = cells.get(key(x, y, z));
                    if (r == null ? beside + Math.abs(dy) <= NEIGHBOURS && unloadedSince(x, z, actionAnswered[a])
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

    /** A block change, or one of a section's. */
    public synchronized void sent(int x, int y, int z, int state, long sequence) {
        lastSent = Math.max(lastSent, sequence);
        long key = key(x, y, z);
        long[] r = cells.get(key);
        if (r == null) {
            if (cells.size() >= MAX_CELLS) {
                dropCells();
            }
            r = spares > 0 ? spare[--spares] : new long[RECORD];
            r[COUNT] = 0;
            int m = memoryIndex(x, y, z);
            boolean known = memoryKey[m] == key;
            r[BEFORE] = known ? memoryState[m] : BlockStates.UNKNOWN;
            r[SINCE] = known ? memorySequence[m] : sequence;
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
        if (n > 0 && r[FIRST + 2 * n - 2] == state) {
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
        r[ORDER] = ++order;
    }

    /** {@code BLOCK_CHANGED_ACK}: the client drops its predictions up to {@code number}, and shows what it was sent. */
    public synchronized void answered(int number, long sequence) {
        for (int i = 0; i < actions; i++) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            if (actionNumber[a] <= number && actionAnswer[a] == Long.MAX_VALUE) {
                actionAnswer[a] = sequence;
            }
        }
    }

    /** A piston's block event: the client moves its blocks itself, in ticks of its own. */
    public synchronized void piston(int x, int y, int z, long nanos) {
        int i = 0;
        if (pistons < PISTONS) {
            i = pistons++;
        } else {
            for (int k = 1; k < PISTONS; k++) {
                if (pistonNanos[k] < pistonNanos[i]) {
                    i = k;
                }
            }
        }
        pistonAt[i * 3] = x;
        pistonAt[i * 3 + 1] = y;
        pistonAt[i * 3 + 2] = z;
        pistonNanos[i] = nanos;
    }

    // Network thread: what the client does.

    /** A tick of the client's, before anything asks about it; {@code answered} as for {@link #state}. */
    public synchronized void ticked(long answered) {
        ticked = answered;
    }

    /** Where the player stands as it does what follows ({@link #act}). */
    public synchronized void stands(double x, double y, double z) {
        stands[0] = x;
        stands[1] = y;
        stands[2] = z;
    }

    /**
     * The client's own change of a cell ({@link #GONE}, {@link #MAYBE}, {@link #AS_SERVER}, {@link #START} or
     * {@link #OTHER}) with the number its packet carries; one packet may change several. {@code prior} is the server's
     * state as the packet arrived; {@code predicted} what the client sets, {@link BlockStates#UNKNOWN} if not known;
     * {@code answered} and {@code sequence} the last transactions that the client had answered and the server had sent
     * by then.
     */
    public synchronized void act(int kind, int x, int y, int z, int prior, int predicted, int number, long nanos,
                                 long answered, long sequence) {
        dropActions();
        if (actions == MAX_ACTIONS) {
            firstAction = firstAction + 1 & MAX_ACTIONS - 1;
            actions--;
        }
        int a = firstAction + actions++ & MAX_ACTIONS - 1;
        actionKind[a] = kind;
        actionX[a] = x;
        actionY[a] = y;
        actionZ[a] = z;
        actionPrior[a] = prior;
        actionPredicted[a] = predicted;
        actionNumber[a] = number;
        actionNanos[a] = nanos;
        actionAnswered[a] = answered;
        actionSequence[a] = sequence;
        actionBehind[a] = NOT_YET;
        actionOrder[a] = order;
        System.arraycopy(stands, 0, actionStood, 3 * a, 3);
        actionAnswer[a] = Long.MAX_VALUE;
        actionSeen[a] = false;
        actionFell[a] = false;
        for (int chunkX = x - STALE >> 4; predicts && chunkX <= x + STALE >> 4; chunkX++) {
            for (int chunkZ = z - STALE >> 4; chunkZ <= z + STALE >> 4; chunkZ++) {
                long[] c = columns.get(columnKey(chunkX, chunkZ));
                if (c != null && c[1] == LOADED && c[0] >= answered) {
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
        return look(x, y, z, now, unsent, answered, tick, true);
    }

    /**
     * As {@link #state} on the network thread, for what the client saw when it clicked. {@code now} may already be a
     * block that was sent but not told here yet: nothing is remembered of it, and it counts only where a reader has not
     * found another one before ({@link #guessed}).
     */
    public synchronized int peek(int x, int y, int z, int now, boolean unsent, long answered, long tick) {
        int saw = look(x, y, z, now, unsent, answered, tick, false);
        guessed = guess;
        return saw;
    }

    /** True if the last {@link #peek} had only the server's block to go by: what depends on it is {@link #LATE}. */
    public synchronized boolean guessed() {
        return guessed;
    }

    private int look(int x, int y, int z, int now, boolean unsent, long answered, long tick, boolean remember) {
        guess = false;
        long columnSince = Long.MIN_VALUE;
        long[] c = columns.get(columnKey(x >> 4, z >> 4));
        if (now == BlockStates.UNKNOWN || answered < kept || (c == null ? followed : c[1] != LOADED || c[0] >= answered)) {
            return BlockStates.UNKNOWN;
        }
        if (c != null) {
            columnSince = c[0];
        }
        one = NONE;
        other = NONE;
        unclear = false;
        unseen = false;
        long key = key(x, y, z);
        long[] r = cells.isEmpty() ? null : cells.get(key);
        if (r == null) {
            int m = memoryIndex(x, y, z);
            boolean read = memoryKey[m] == key && memorySequence[m] > columnSince;
            if (unsent || !remember && read) {
                addBefore(memoryState[m], read);
            } else {
                if (remember) {
                    // Nothing was sent since, so a reader farther behind finds the same.
                    memorySequence[m] = read && memoryState[m] == now ? Math.min(memorySequence[m], answered) : answered;
                    memoryKey[m] = key;
                    memoryState[m] = now;
                }
                guess = true;
                add(now);
            }
        } else {
            sentStates(r, c != null && c[3] > r[ORDER], columnSince, answered, now, unsent);
        }
        if (pistons > 0 && (r != null || unsent) && nearPiston(x, y, z, tick)) {
            lose();
        }
        if (actions > 0) {
            ownStates(r, x, y, z, now, unsent, columnSince, answered, tick);
        }
        return unclear ? BlockStates.UNKNOWN : other == NONE ? one : BlockStates.either(one, other);
    }

    /**
     * Where the client may have gone back to by the tick without a word of the server's: once it has the answer to an own
     * change and the block that it restores collides with its player, it puts the player where that stood as it made the
     * change ({@code ClientLevel.syncBlockState}). Three numbers each into {@code out}, the latest first; returns how
     * many. Not what it surely did before a packet that had answered {@code since}: that one tells of it.
     */
    public synchronized int returns(long since, long answered, long tick, double[] out) {
        int n = 0;
        for (int i = actions - 1; i >= 0 && predicts && 3 * n < out.length; i--) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            if (actionY[a] != NOWHERE && actionNanos[a] < tick && goesBack(i, since, answered) && (n == 0
                    || out[3 * n - 3] != actionStood[3 * a] || out[3 * n - 2] != actionStood[3 * a + 1]
                    || out[3 * n - 1] != actionStood[3 * a + 2])) {
                System.arraycopy(actionStood, 3 * a, out, 3 * n++, 3);
            }
        }
        return n;
    }

    /**
     * True if the client may have dropped what the {@code i}th action set after {@code since} and by {@code answered}: with
     * the answer to it, or to a later one of the same cells that it made before that came. The later one holds the cell
     * on, but the client still knows where it stood at the first ({@code BlockStatePredictionHandler}).
     */
    private boolean goesBack(int i, long since, long answered) {
        int a = firstAction + i & MAX_ACTIONS - 1;
        long until = actionAnswer[a];
        for (int k = i + 1; k < actions && until < since; k++) {
            int b = firstAction + k & MAX_ACTIONS - 1;
            if (until >= actionAnswered[b] && away(b, actionX[a], actionY[a], actionZ[a]) <= 2 * NEIGHBOURS) {
                until = Math.max(until, actionAnswer[b]);
            }
        }
        return until >= since && until <= answered;
    }

    /** What the server's packets leave in the cell: the newest state the client has handled, or that and the next. */
    private void sentStates(long[] r, boolean replaced, long columnSince, long answered, int now, boolean unsent) {
        if (replaced) {
            guess = true;
            add(unsent ? BlockStates.UNKNOWN : now);
            return;
        }
        int n = (int) r[COUNT];
        int newest = n - 1;
        while (newest >= 0 && r[FIRST + 2 * newest + 1] >= answered) {
            newest--;
        }
        if (newest >= 0) {
            add((int) r[FIRST + 2 * newest]);
        } else {
            addBefore((int) r[BEFORE], r[SINCE] > columnSince && r[SINCE] <= answered);
        }
        for (int i = newest + 1; i < n && r[FIRST + 2 * i + 1] == answered; i++) {
            add((int) r[FIRST + 2 * i]);
        }
    }

    /** What the client's own digs and clicks before the tick leave in the cell, until it has the server's answer. */
    private void ownStates(long[] r, int x, int y, int z, int now, boolean unsent, long columnSince, long answered,
                           long tick) {
        int near = near(x, y, z, columnSince, answered, tick);
        at(x, y, z);
        for (int n = near - 1; n >= 0 && (unseen || !unclear); n--) {
            steps++;
            int a = nearby[n];
            int away = away(a, x, y, z);
            if (away > NEIGHBOURS) {
                if (unsent || r != null && r[FIRST + 2 * (int) r[COUNT] - 1] >= actionSequence[a]) {
                    add(now);
                }
                // A fence hands the change on only if it had not joined what the client sees beside it: a block in
                // flight or shown to this client alone, or one that a plugin set without a word to its neighbours.
                if ((is(one, BlockTable.JOINS) || is(other, BlockTable.JOINS) || r != null && hadJoined())
                        && (chained(a, x, y, z) || away <= STALE || mayJoinAnew(a))) {
                    lose();
                }
                continue;
            }
            boolean here = away == 0;
            if (columnSince >= actionAnswered[a] || here && actionKind[a] == OTHER) {
                // Chunk data may have come after it and replaced what the client had set. Or nobody knows what it set.
                lose();
                continue;
            }
            if (here && unseen && actionPrior[a] != BlockStates.UNKNOWN && !changedBefore(a)) {
                // The first change of a cell nobody had looked at: the server still held the old state as it arrived.
                unseen = false;
                unclear = false;
                guess = true;
                add(actionPrior[a]);
            }
            if (here && actionKind[a] != AS_SERVER && actionPredicted[a] != BlockStates.UNKNOWN) {
                add(actionPredicted[a]);
                continue;
            }
            if (!actionSeen[a]) {
                // The server's world does not show yet what it makes of it.
                lose();
                continue;
            }
            int made = made(a, x, y, z);
            add(made == NOT_KEPT ? now : made);
            if (here) {
                // The server did nothing there, but the client may have set something. Or not what the server did.
                if (!actionDone[a] || mayJoinAnew(a)) {
                    lose();
                }
            } else if (is(one, BlockTable.JOINS) || is(other, BlockTable.JOINS)) {
                // Refused, or not the last of its tick: the server never joined the blocks beside it as the client did.
                // Or the client joined them to something else than the server.
                if (!actionDone[a] || made == NOT_KEPT || mayJoinAnew(a)) {
                    lose();
                }
            } else if (changedBefore(a) && hadJoined()) {
                // The client may have joined a block that the server no longer had.
                lose();
            }
        }
    }

    /**
     * The actions that may show in the cell in the tick, the latest first, into {@link #nearby}; returns how many. One
     * whose answer the client has still does if a later one, made before that answer came, joined the cell anew and is
     * not answered, or is held on by a later one still. With a dig that is not answered the cell is what that left
     * ({@link #one}), whatever was before.
     */
    private int near(int x, int y, int z, long columnSince, long answered, long tick) {
        int near = 0;
        // An action beside the cell that was answered then or later is held on by those after it.
        long held = answered;
        for (int i = actions - 1; i >= 0; i--) {
            steps++;
            int a = firstAction + i & MAX_ACTIONS - 1;
            int away = away(a, x, y, z);
            if (away > CLICK_REACH && !chained(a, x, y, z) || actionNanos[a] > tick || actionKind[a] == LATE) {
                continue;
            }
            if (away == 0 && actionKind[a] == GONE && predicts && actionAnswer[a] > answered
                    && columnSince < actionAnswered[a]) {
                one = actionPredicted[a];
                other = NONE;
                unclear = one == BlockStates.UNKNOWN;
                unseen = false;
                return near;
            }
            if (actionAnswer[a] < held) {
                continue;
            }
            if (actionAnswer[a] >= answered || away > 0 || actionPredicted[a] == BlockStates.UNKNOWN
                    || is(actionPredicted[a], BlockTable.JOINS)) {
                nearby[near++] = a;
            }
            if (away <= NEIGHBOURS) {
                held = Math.min(held, actionAnswered[a]);
            }
        }
        return near;
    }

    private int away(int a, int x, int y, int z) {
        return Math.abs(x - actionX[a]) + Math.abs(y - actionY[a]) + Math.abs(z - actionZ[a]);
    }

    /** True if vines or walls may hand the action on down to the cell. */
    private boolean chained(int a, int x, int y, int z) {
        return y <= actionY[a] && actionY[a] - y <= CHAIN && Math.abs(x - actionX[a]) + Math.abs(z - actionZ[a]) <= 1;
    }

    /** The server's state in a cell by the action's as it had handled it, before what else happened in that tick. */
    private int made(int a, int x, int y, int z) {
        int slot = a & SNAPSHOTS - 1;
        return madeBy[slot] != a ? NOT_KEPT
                : made[slot * 125 + ((y - actionY[a] + 2) * 5 + z - actionZ[a] + 2) * 5 + x - actionX[a] + 2];
    }

    private void addBefore(int state, boolean holds) {
        add(holds ? state : BlockStates.UNKNOWN);
        unseen = unclear;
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
            for (int i = 0; i < actions && !lost; i++) {
                steps++;
                gaveBack(firstAction + i & MAX_ACTIONS - 1, 0);
            }
            hereLost = lost;
            hereChunk = chunkSent;
            hereFirst = firstSent;
        }
        return hereLost || hereChunk >= actionAnswered[a] || hereFirst <= actionBehind[a];
    }

    /** True if the client may have had other blocks around the cell, or around the vine or wall above it. */
    private boolean mayJoinAnew(int a) {
        if (actionFell[a]) {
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
            for (int i = 0; i < actions && !lost; i++) {
                steps++;
                gaveBack(firstAction + i & MAX_ACTIONS - 1, 1);
            }
            aroundLost = lost;
            aroundChunk = chunkSent;
            aroundFirst = firstSent;
        }
        return aroundLost || aroundChunk >= actionAnswered[a] || aroundFirst <= actionBehind[a];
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
        int beside = Math.abs(cellX - actionX[a]) + Math.abs(cellZ - actionZ[a]);
        int dy = actionY[a] - cellY;
        if (beside == 0 ? dy >= -around && dy <= 2 * around : beside <= around && (dy == 0 || dy == 1)) {
            long[] c = columns.get(columnKey(actionX[a] >> 4, actionZ[a] >> 4));
            lost |= c != null && c[0] >= actionAnswered[a];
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

    private boolean is(int state, int trait) {
        return BlockTable.holds(state) && table.is(state, trait);
    }

    private void lose() {
        unclear = true;
        unseen = false;
    }

    private void add(int state) {
        if (state == BlockStates.UNKNOWN) {
            lose();
        } else if (one == NONE) {
            one = state;
        } else if (state != one && state != other) {
            if (other == NONE) {
                other = state;
            } else {
                lose();
            }
        }
    }

    /** True if a piston may be moving blocks, and the player with them, in reach of the cell at {@code tick}. */
    synchronized boolean nearPiston(int x, int y, int z, long tick) {
        for (int i = 0; i < pistons; i++) {
            if (tick - pistonNanos[i] < PISTON_NANOS && Math.abs(x - pistonAt[i * 3]) <= PISTON_REACH
                    && Math.abs(y - pistonAt[i * 3 + 1]) <= PISTON_REACH
                    && Math.abs(z - pistonAt[i * 3 + 2]) <= PISTON_REACH) {
                return true;
            }
        }
        return false;
    }

    /**
     * The server handles a dig that may break the block at once. Whether it may is known only now: later in the same
     * server tick the player may have jumped or taken another tool, and the server may still refuse the dig.
     */
    public synchronized void broken(int x, int y, int z) {
        for (int i = 0; i < actions; i++) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            if (actionKind[a] == START && !actionSeen[a] && actionX[a] == x && actionY[a] == y && actionZ[a] == z) {
                actionKind[a] = MAYBE;
            }
        }
    }

    /**
     * Drops the cells whose changes the client has handled and that show what the world holds: once per tick, before
     * the reads. One that shows something else keeps its state: a block that a plugin showed to this client alone.
     *
     * @param last    the client's last answered transaction. The ticks to be read may have answered less, but not less
     *                than at the last call
     * @param handled the server has handled every packet that arrived before this
     * @param whole   all that the server has sent was told here. If not, no tick may be read, and one that waits may
     *                have answered as little as at the last call for which it was
     * @param behind  what the client had answered in the tick before the first that a slower reader has still to read,
     *                {@code Long.MAX_VALUE} if there is none
     */
    public synchronized void settle(World world, long last, long handled, boolean whole, long behind) {
        dropActions();
        boolean later = false;
        for (int i = actions - 1; i >= 0; i--) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            boolean first = !actionSeen[a] && actionNanos[a] < handled;
            if (actionKind[a] == LATE) {
                if (!whole || !first) {
                    continue;
                }
                if (!late(world, a)) {
                    actionSeen[a] = true;
                    actionY[a] = NOWHERE;
                    continue;
                }
                actionKind[a] = actionPredicted[a] == BlockStates.UNKNOWN ? OTHER : MAYBE;
            }
            boolean told = whole && actionBehind[a] == NOT_YET && (first || actionSeen[a]);
            if (told) {
                actionBehind[a] = Math.max(lastSent, actionSequence[a]);
            }
            if (first) {
                actionSeen[a] = true;
                if (actionKind[a] == START && !brokeNothing(world, a)) {
                    actionKind[a] = MAYBE;
                }
            }
            if (told && actionKind[a] == START) {
                at(actionX[a], actionY[a], actionZ[a]);
                if (!changedBefore(a)) {
                    actionY[a] = NOWHERE;
                    continue;
                }
                actionKind[a] = MAYBE;
            }
            if (first) {
                snapshot(world, a);
                actionFell[a] = fell(world, a);
                int now = made(a, actionX[a], actionY[a], actionZ[a]);
                actionDone[a] = !later && actionKind[a] != OTHER && (actionPredicted[a] == BlockStates.UNKNOWN
                        ? now != actionPrior[a] && !follows(i, handled) : now == actionPredicted[a]);
                later = true;
                if (!predicts) {
                    keepOwn(world, a, last);
                }
            }
            if (told && predicts) {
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
                        || acted(x, y, z)) {
                    enqueue(key, Math.max(r[newest + 1], answered));
                    continue;
                }
                if (now != r[newest]) {
                    enqueue(key, answered + SHOWN_AGAIN);
                    continue;
                }
                int m = memoryIndex(x, y, z);
                if (memoryKey[m] == key) {
                    memoryState[m] = now;
                    memorySequence[m] = answered;
                }
            }
            cells.remove(key);
            release(r);
        }
    }

    /** True if the server's block that a {@link #LATE} action was judged by was still on its way to the client. */
    private boolean late(World world, int a) {
        int x = actionX[a];
        int y = actionY[a];
        int z = actionZ[a];
        long[] r = cells.get(key(x, y, z));
        if (r != null && r[ORDER] > actionOrder[a]) {
            for (int i = (int) r[COUNT] - 1; i >= 0 && r[FIRST + 2 * i + 1] >= actionSequence[a]; i--) {
                if (r[FIRST + 2 * i] == actionPrior[a]) {
                    return true;
                }
            }
        }
        return world.unsent(x, y, z) && world.state(x, y, z) == actionPrior[a];
    }

    private boolean brokeNothing(World world, int a) {
        int x = actionX[a];
        int y = actionY[a];
        int z = actionZ[a];
        return world.state(x, y, z) == actionPrior[a] && !world.breaks(x, y, z);
    }

    private void snapshot(World world, int a) {
        int slot = a & SNAPSHOTS - 1;
        madeBy[slot] = a;
        for (int dy = -NEIGHBOURS; dy <= NEIGHBOURS; dy++) {
            for (int dz = -NEIGHBOURS; dz <= NEIGHBOURS; dz++) {
                for (int dx = -NEIGHBOURS; dx <= NEIGHBOURS; dx++) {
                    if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= NEIGHBOURS) {
                        made[slot * 125 + ((dy + 2) * 5 + dz + 2) * 5 + dx + 2] =
                                world.state(actionX[a] + dx, actionY[a] + dy, actionZ[a] + dz);
                    }
                }
            }
        }
    }

    /**
     * True if the action, or something else in the same tick, left a block near it without what held it: only the
     * server takes such a one away, and only there do its neighbours hear of that.
     */
    private boolean fell(World world, int a) {
        int reach = STALE + 1;
        for (int dy = -reach; dy <= reach; dy++) {
            for (int dz = Math.abs(dy) - reach; dz <= reach - Math.abs(dy); dz++) {
                int left = reach - Math.abs(dy) - Math.abs(dz);
                for (int dx = -left; dx <= left; dx++) {
                    int x = actionX[a] + dx;
                    int y = actionY[a] + dy;
                    int z = actionZ[a] + dz;
                    if (world.state(x, y, z) == 0 && (dx | dy | dz) != 0 && world.unsent(x, y, z)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** True if the server handled another action beside the {@code i}th's in the same tick before it. */
    private boolean follows(int i, long handled) {
        int a = firstAction + i & MAX_ACTIONS - 1;
        for (int k = 0; k < i; k++) {
            int b = firstAction + k & MAX_ACTIONS - 1;
            if (!actionSeen[b] && actionKind[b] != LATE && actionNanos[b] < handled
                    && away(b, actionX[a], actionY[a], actionZ[a]) <= NEIGHBOURS) {
                return true;
            }
        }
        return false;
    }

    /** True if an own change of the client that the server has not answered may have changed the cell as well. */
    private boolean acted(int x, int y, int z) {
        for (int i = 0; i < actions; i++) {
            int a = firstAction + i & MAX_ACTIONS - 1;
            if (away(a, x, y, z) <= NEIGHBOURS + 1) {
                return true;
            }
        }
        return false;
    }

    /**
     * With the answer the client goes back to what a cell was when it set it, but one that it set twice for the same
     * click keeps the state in between ({@code ClientLevel.setBlock} keeps the old state after it has told the blocks
     * beside): a fence that a refused dig parted from its neighbour, and that joined another one anew in return, stays
     * parted. Only blocks beside that had not joined what they stand next to do so. The server knows nothing of it, so
     * where it may have come to that the state is not known, and is to be sent again ({@link #takeAgain}).
     */
    private void rejoined(World world, int a) {
        for (int dx = -STALE; dx <= STALE; dx++) {
            for (int dz = -STALE; dz <= STALE; dz++) {
                int beside = Math.abs(dx) + Math.abs(dz);
                for (int dy = beside - STALE; dy <= STALE - beside; dy++) {
                    int x = actionX[a] + dx;
                    int y = actionY[a] + dy;
                    int z = actionZ[a] + dz;
                    int now = world.state(x, y, z);
                    at(x, y, z);
                    long[] r = cells.get(key(x, y, z));
                    int shown = r == null || replaced(r, x, z) ? now : (int) r[FIRST + 2 * (int) r[COUNT] - 2];
                    if (beside == 0 && dy == 0 || !is(now, BlockTable.JOINS) && !is(shown, BlockTable.JOINS)
                            || r != null && r[FIRST + 2 * (int) r[COUNT] - 1] > actionSequence[a]
                            || actionDone[a] && !mayJoinAnew(a)) {
                        continue;
                    }
                    long since = actionAnswer[a] == Long.MAX_VALUE ? lastSent : actionAnswer[a];
                    sent(x, y, z, BlockStates.UNKNOWN,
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

    /**
     * A client before 1.19 keeps what it set until something is sent for the cell. The server sends it where it refused
     * a dig or a block, but not for the blocks beside it, which the client joined as if it had not; nor for a block that
     * only this client was shown.
     */
    private void keepOwn(World world, int a, long sequence) {
        for (int dx = -STALE; dx <= STALE; dx++) {
            for (int dz = -STALE; dz <= STALE; dz++) {
                int beside = Math.abs(dx) + Math.abs(dz);
                for (int dy = 0; dy <= STALE && keepOwn(world, a, sequence, dx, dy, dz, beside); dy++) {
                }
                for (int dy = -1; dy >= -CHAIN && keepOwn(world, a, sequence, dx, dy, dz, beside); dy--) {
                }
            }
        }
    }

    /** False once the action reaches no further along the column. */
    private boolean keepOwn(World world, int a, long sequence, int dx, int dy, int dz, int beside) {
        int away = beside + Math.abs(dy);
        if (away > STALE && (beside > 1 || dy > 0)) {
            return false;
        }
        int x = actionX[a] + dx;
        int y = actionY[a] + dy;
        int z = actionZ[a] + dz;
        int now = world.state(x, y, z);
        at(x, y, z);
        long[] r = cells.get(key(x, y, z));
        int shown = r == null || replaced(r, x, z) ? now : (int) r[FIRST + 2 * (int) r[COUNT] - 2];
        if (away > NEIGHBOURS && !is(now, BlockTable.JOINS) && !is(shown, BlockTable.JOINS)) {
            return away <= STALE;
        }
        if (away == 0 && shown != now && !world.unsent(x, y, z)) {
            boolean had = r[FIRST + 2 * (int) r[COUNT] - 1] < actionAnswered[a];
            sent(x, y, z, had && actionKind[a] == GONE ? actionPredicted[a] : BlockStates.UNKNOWN,
                    Math.max(sequence, r[FIRST + 2 * (int) r[COUNT] - 1]));
        } else if (is(shown, BlockTable.JOINS)
                && (away > 0 && (shown != now || !actionDone[a]) || mayJoinAnew(a))) {
            sent(x, y, z, BlockStates.UNKNOWN,
                    r == null ? sequence : Math.max(sequence, r[FIRST + 2 * (int) r[COUNT] - 1]));
        }
        return true;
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

    private void dropActions() {
        while (actions > 0 && actionAnswer[firstAction] < tickedBefore) {
            // The later ones that a cell it changed may be held on by, see near.
            long until = actionAnswer[firstAction];
            for (int i = 1; i < actions; i++) {
                int b = firstAction + i & MAX_ACTIONS - 1;
                if (until >= actionAnswered[b] && away(b, actionX[firstAction], actionY[firstAction],
                        actionZ[firstAction]) <= 2 * NEIGHBOURS) {
                    until = Math.max(until, actionAnswer[b]);
                }
            }
            if (until >= tickedBefore) {
                return;
            }
            firstAction = firstAction + 1 & MAX_ACTIONS - 1;
            actions--;
        }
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

    private static int memoryIndex(int x, int y, int z) {
        return (y & 7) << 6 | (z & 7) << 3 | x & 7;
    }

    private static long columnKey(int chunkX, int chunkZ) {
        return (long) chunkX << 32 | chunkZ & 0xFFFFFFFFL;
    }

    private static long key(int x, int y, int z) {
        return (x & 0x3FFFFFFL) << 38 | (y & 0xFFFL) << 26 | z & 0x3FFFFFFL;
    }
}
