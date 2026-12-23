package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.util.LongIntMap;
import com.rajozost.anticheat.core.util.LongObjectMap;

/**
 * What one client was sent about blocks, so the platform's {@link BlockView} can tell whether a block was certainly on
 * the client's screen when it attacked. A packet's sequence is {@code LatencyTracker.sentSequence()} when it was
 * written: the client has processed it once it answered a later transaction, i.e. once its acknowledged sequence is
 * greater. A block is {@link #stable} for an attack only if its chunk had been delivered before the client's last
 * answered transaction at the attack, and neither the chunk nor the block was sent again, changed or dug since then
 * or within the last {@link #WINDOW_NANOS}.
 *
 * <p>Written on the connection's network thread, read on the server's main thread: every method is synchronized.
 * Records the client has processed and that are older than the window are pruned as the block map grows; if it still
 * outgrows {@link #MAX_BLOCKS}, it is cleared and every block counts as changed until the client has caught up.
 *
 * <p>Ghosts: a plugin may send a client blocks the world does not hold (a combat-tag glass wall at spawn sent with
 * {@code Player.sendBlockChange}). Every block state sent is queued with its position; the main thread compares it
 * with the world in {@link #reconcile} and keeps the positions whose sent state differs, until a later packet sends
 * the world's state again or chunk data replaces the section. A ghost is never {@link #stable}, however long ago it
 * was sent: the client collides with (or walks through) a block the server cannot see.
 */
public final class BlockSync {

    /** Changes this recent never count as settled, whatever the client acknowledged. */
    public static final long WINDOW_NANOS = 3_000_000_000L;
    static final int PRUNE_AT = 4096;
    static final int MAX_BLOCKS = 16384;
    /**
     * Queued events (two longs each) between two reconciles; beyond it the 16-block sections of the events that did not
     * fit count as ghosts until chunk data replaces them.
     */
    static final int MAX_QUEUE = 1 << 14;
    /** Ghosts kept; beyond it the new ghost's section counts as a ghost until chunk data replaces it. */
    static final int MAX_GHOSTS = 16384;
    /** Sections lost that way; beyond it every block is a ghost until a new world. */
    static final int MAX_LOST_SECTIONS = 4096;

    /** The state the server's world holds at a block, {@code id << 4 | data} as 1.8 sends it; main thread. */
    public interface WorldStates {
        /** {@code id << 4 | data}, or -1 if the chunk is not loaded. */
        int state(int x, int y, int z);
    }

    private static final long EVENT_BLOCK = 0;
    private static final long EVENT_CHUNK = 1;
    private static final long EVENT_CLEAR = 2;
    private static final int ALL_SECTIONS = 0xFFFF;

    // Chunk key -> {sequence, time} of the last chunk data for it (the full chunk that loaded it, or sections since).
    private final LongObjectMap<long[]> chunks = new LongObjectMap<>();
    // Chunk key -> sequence of the unload written for it, while the client may not have handled it.
    private final LongObjectMap<long[]> unloads = new LongObjectMap<>();
    /** {@link #unloads} beyond this many: the ones the client has handled are dropped (view distance 15: 961). */
    static final int MAX_UNLOADS = 2048;
    private final long[][] spareChunks = new long[64][];
    private int spareChunkCount;
    private long[] chunkScratch = new long[64];
    /**
     * The sequence of the last new client world ({@link #clear(long)}): once the client has answered past it, a
     * column with no chunk data since and no unload in flight is empty on the client. {@link Long#MAX_VALUE} while
     * that is not known (the platform does not follow this client's chunks).
     */
    private long clearSequence = Long.MAX_VALUE;
    // Block key -> record (see SEQ..SENT_STATE) of the last change sent or dug.
    private final LongObjectMap<long[]> blocks = new LongObjectMap<>();
    /** Pruned records kept for reuse, so a busy area does not allocate one per change. */
    static final int SPARE_RECORDS = 1024;
    private final long[][] spare = new long[SPARE_RECORDS][];
    private int spareCount;
    /** Keys a scan found to remove (removal while scanning would move entries past the scan). */
    private long[] scratchKeys = new long[64];
    /** {@link #clickTarget}: clicks waiting for the main thread. */
    static final int CLICK_TARGETS = 16;
    private final long[] clickKeys = new long[CLICK_TARGETS];
    private final long[] clickNanos = new long[CLICK_TARGETS];
    /** {@link #TARGET_CLICK}, {@link #TARGET_DIG_START} or {@link #TARGET_DIG_FINISH}. */
    private final int[] clickKinds = new int[CLICK_TARGETS];
    /** Dig targets: the state the server's world held when the dig arrived. */
    private final int[] clickPrior = new int[CLICK_TARGETS];
    /** Block clicks: {@code face << 24 | cursor x << 16 | y << 8 | z} (ScaffoldH), -1 if not given. */
    private final int[] clickInfo = new int[CLICK_TARGETS];
    private final int[] drainedInfo = new int[CLICK_TARGETS];
    private int clickCount;
    private final int[] drainedKinds = new int[CLICK_TARGETS];
    // Main thread copies of the drained clicks.
    private final long[] drainedKeys = new long[CLICK_TARGETS];
    private final long[] drainedState = new long[CLICK_TARGETS];
    private final int[] drainedSent = new int[CLICK_TARGETS];
    private int changesSincePrune;
    private boolean overflowed;
    private long overflowSequence;
    private long overflowNanos;
    // Network thread -> main thread: {kind << 32 | state or section mask, block or chunk key} per event.
    private long[] queue = new long[64];
    private long[] draining = new long[64];
    private int queued;
    private boolean queueOverflowed;
    // Network thread: sections of block events the full queue could not hold, for the next reconcile.
    private long[] lostPending = new long[16];
    private long[] lostDraining = new long[16];
    private int lostQueued;
    private final LongIntMap lostPendingSet = new LongIntMap();
    // Pistons this client was told to move (S24), newest last in a ring: position key, sequence sent before it, the
    // client tick from which it certainly had it (Long.MIN_VALUE until a tick answered past the sequence).
    private static final int PISTONS = 32;
    private final long[] pistonPos = new long[PISTONS];
    private final long[] pistonSeq = new long[PISTONS];
    private final long[] pistonHad = new long[PISTONS];
    private int pistonCount;
    private int pistonNext;
    private long clientTicks;
    // Per S24: the move it carries (null if the platform did not find it), when it was written, and the sequences the
    // server's echo (moving blocks) and end (placed blocks) of it were written after, at the move's cells.
    private final PistonMove[] pistonMove = new PistonMove[PISTONS];
    private final long[] pistonNanos = new long[PISTONS];
    private final long[] pistonEchoMin = new long[PISTONS];
    private final long[] pistonEchoMax = new long[PISTONS];
    private final long[] pistonEndMin = new long[PISTONS];
    private final long[] pistonEndMax = new long[PISTONS];
    /** Entries with a move written in the last {@link #WINDOW_NANOS} (a block change then looks for its cell). */
    private int pistonMoves;
    /** {@link #pistonPhase}: no {@code S24} for that piston was sent to this client. */
    public static final int PISTON_NONE = -1;
    /** {@link #pistonPhase}: the client has certainly not handled the {@code S24} yet: it holds the old blocks. */
    public static final int PISTON_BEFORE = 0;
    /** {@link #pistonPhase}: the client may be moving the blocks (BlockPistonMoving, pushes). */
    public static final int PISTON_MOVING = 1;
    /** {@link #pistonPhase}: the client's TileEntityPiston has certainly placed the moved blocks. */
    public static final int PISTON_DONE = 2;
    /**
     * Client ticks from the one that had the {@code S24} to the first that sees the placed blocks: TileEntityPiston
     * updates after the player at the end of each tick (progress 0.5, 1, then places the block), so the third tick
     * after the one that handled it moves among the final blocks.
     */
    public static final int PISTON_TICKS = 3;

    // Main thread only: block key -> state sent that the world did not hold at the reconcile.
    private final LongObjectMap<Boolean> ghosts = new LongObjectMap<>();
    /** {@link #dropGhosts}' keys to remove (main thread). */
    private long[] ghostScratch = new long[64];
    private volatile boolean ghostsLost;

    // Block record: {sequence, nanos, flags, first dig nanos, sent non-air state, last click nanos}.
    private static final int SEQ = 0;
    private static final int NANOS = 1;
    private static final int FLAGS = 2;
    private static final int FIRST_DIG = 3;
    private static final int SENT_STATE = 4;
    private static final int LAST_CLICK = 5;
    private static final int LAST_STATE = 6;
    /** The state the server's placement replaced ({@link #placeConfirmed}), -1 if not known. */
    private static final int PRIOR_STATE = 7;
    /** When the record started (created, or anew after it had settled). */
    private static final int START = 8;
    /** The state every placing click since the record started places ({@link #blockPlaced}), -1 if not one known. */
    private static final int PLACE_STATE = 9;
    /** The sequence of the first block change written after the last placing click (its echo), -1 if none yet. */
    private static final int ECHO_SEQ = 10;
    /**
     * The state the server's world held when it handled the first activating click ({@link #activationSeen}, before
     * it toggled anything), -1 if not seen.
     */
    private static final int ACT_PRIOR = 11;
    /** Activating clicks on this block ({@link #ACTIVATE_HERE}) since the record started. */
    private static final int ACT_HERE = 12;
    /** Activating clicks on the block right above ({@link #ACTIVATE_BELOW}) since the record started. */
    private static final int ACT_ABOVE = 13;
    /** When the first and the last of those clicks arrived. */
    private static final int FIRST_ACT = 14;
    private static final int LAST_ACT = 15;
    /** The sequence of the first block change written after the first of those clicks, -1 if none yet. */
    private static final int ACT_ECHO = 16;
    /** When the first dig that finished ({@code C07} FINISH, {@link #BROKE}) arrived. */
    private static final int FIRST_BREAK = 17;
    /**
     * The state the server's world held at the block as each dig arrived (read before the main thread handled it),
     * -1 if not read, air, or two reads differ: the block the client dug at while it still held it.
     */
    private static final int DIG_STATE = 18;
    /** 1 if the last change of the record was a block change written with {@link #LAST_STATE}, 0 if not. */
    private static final int SENT_LAST = 19;
    /**
     * When the client last may have come to hold another block, for {@link #held}: its own change, or a block change that
     * was not the answer to a touch. Clicks and digs that leave the block as it is do not count.
     */
    private static final int CHANGE_SEQ = 20;
    private static final int CHANGE_NANOS = 21;
    private static final long NO_CHANGE = Long.MIN_VALUE;
    /** The sequence of the first of the block changes written since then (all with {@link #LAST_STATE}), -1 if none yet. */
    private static final int FIRST_SENT = 22;
    private static final int RECORD = 23;
    /** Every change since the block was last settled is the client's own digging or the server's answer to it. */
    private static final long DIG_ONLY = 1;
    /** Air was sent for the block (the server let the dig through, or an explosion removed it). */
    private static final long SENT_AIR = 2;
    /** A non-air state was sent ({@link #SENT_STATE}); with {@link #SENT_MIXED} more than one. */
    private static final long SENT_SOLID = 4;
    private static final long SENT_MIXED = 8;
    /** A dig finished ({@code C07} finish): the client broke the block, whatever it is. */
    private static final long BROKE = 16;
    /** Every change since the block was last settled is a click by the client that sets no block, or the echo. */
    private static final long CLICK_ONLY = 32;
    /** The client right-clicked the block ({@link ClickEffects#activatable} blocks may have changed). */
    private static final long CLICKED = 64;
    /**
     * The server echoes a block click while handling it, on its next tick; a block change later than this after the
     * last click is something else (a plugin setting blocks without an event) and makes the block unknown.
     */
    public static final long ECHO_NANOS = 250_000_000L;
    /**
     * Every change since the block was last settled is a placing click by the client ({@link #blockPlaced}), the
     * server's placement there ({@link #placeConfirmed}) and the echo. {@link #FIRST_DIG} holds the first click.
     */
    private static final long PLACE_ONLY = 128;
    /** The server placed this player's block here ({@code BlockPlaceEvent}, not cancelled). */
    private static final long PLACED = 256;
    /** ... over a block the client moves through as air ({@link ClickEffects#airLike}). */
    private static final long PRIOR_AIR = 512;
    /** A moving piston block (id 36) was sent: without the client's own TileEntityPiston it has no box. */
    private static final long SENT_MOVING = 1024;
    /**
     * Every change since the block was last settled is a click (of any kind, with any item) on it or near it, or the
     * echo: only {@code onBlockActivated} of the clicks counted in {@link #ACT_HERE}/{@link #ACT_ABOVE} may have
     * changed it on the client, and only if it is a block that changes there ({@link ClickEffects#activation}).
     */
    private static final long ACT_ONLY = 2048;
    /** A click on the block right above ({@link #ACTIVATE_BELOW}) no block change was written for since. */
    private static final long UNANSWERED = 4096;
    /**
     * {@link #UNANSWERED} on a wooden door's lower half ({@link #reconcile}): the client flipped it, and a server that
     * does not handle the click (spawn protection, a teleport not answered yet) sends only the clicked upper half
     * back. The client keeps it flipped until a block change for it, however long that takes. Also with
     * {@link #SNOW_LAYER}.
     */
    private static final long DOOR_HALF = 8192;
    /**
     * With {@link #DOOR_HALF}: the client may have put a snow layer here, two blocks from the one it clicked ({@link
     * #snowClicked}). A server that refuses it sends only the clicked block and the one next to it back.
     */
    private static final long SNOW_LAYER = 16384;
    private static final int SNOW = 78;
    /** {@link #ACTIVATE_BELOW} and {@link #snowClicked} clicks waiting for {@link #reconcile}. */
    private static final int DOOR_CLICKS = 16;
    private final long[] doorClicks = new long[DOOR_CLICKS];
    /** The face of a {@link #snowClicked} one, -1 for a door. */
    private final int[] doorFaces = new int[DOOR_CLICKS];
    private int doorClickCount;
    private final long[] drainedDoors = new long[DOOR_CLICKS];
    private final int[] drainedFaces = new int[DOOR_CLICKS];

    /**
     * {@link #blockClicked}'s {@code activation}: not known whether the click ran {@code onBlockActivated} here (a
     * block it may change is then not known, {@link ClickEffects#activatable}).
     */
    public static final int ACTIVATE_UNKNOWN = -1;
    /** The click does not run {@code onBlockActivated} on this block (nor on the door half above it). */
    public static final int ACTIVATE_NONE = 0;
    /** The click on this block runs {@code onBlockActivated} on it (not sneaking, or an empty hand). */
    public static final int ACTIVATE_HERE = 1;
    /** The click on the block right above this one runs {@code onBlockActivated} there (a door's upper half). */
    public static final int ACTIVATE_BELOW = 2;

    /** A full chunk (ground-up with sections) was written: the client replaces whatever it had there. */
    public synchronized void chunkLoaded(int chunkX, int chunkZ, long sequence, long nanos) {
        long key = chunkKey(chunkX, chunkZ);
        long[] c = chunks.get(key);
        long[] u = unloads.isEmpty() ? null : unloads.remove(key);
        if (u != null) {
            releaseChunk(u);
        }
        if (c == null) {
            c = spareChunkCount > 0 ? spareChunks[--spareChunkCount] : new long[2];
            c[0] = sequence;
            c[1] = nanos;
            chunks.put(key, c);
        } else {
            c[0] = sequence;
            c[1] = nanos;
        }
        enqueue(EVENT_CHUNK << 32 | ALL_SECTIONS, chunkKey(chunkX, chunkZ));
    }

    /** Chunk sections were written for a chunk the client may already have (many changes in one section). */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, long sequence, long nanos) {
        chunkUpdated(chunkX, chunkZ, ALL_SECTIONS, sequence, nanos);
    }

    /** As {@link #chunkUpdated(int, int, long, long)}; {@code sections} is the packet's mask of 16-high sections. */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, int sections, long sequence, long nanos) {
        enqueue(EVENT_CHUNK << 32 | (sections & ALL_SECTIONS), chunkKey(chunkX, chunkZ));
        long[] c = chunks.get(chunkKey(chunkX, chunkZ));
        if (c != null) {
            c[0] = sequence;
            c[1] = nanos;
        }
    }

    /** The client drops the chunk (1.8: a ground-up chunk packet without sections). */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        long key = chunkKey(chunkX, chunkZ);
        releaseChunk(chunks.remove(key));
        long[] u = unloads.isEmpty() ? null : unloads.remove(key);
        releaseChunk(u);
        enqueue(EVENT_CHUNK << 32 | ALL_SECTIONS, key);
    }

    /**
     * As {@link #chunkUnloaded(int, int)}, written after transaction {@code sequence}: once the client has answered
     * past it, the column is empty there ({@link #column}). {@code ackedNow} drops unloads it has handled.
     */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ, long sequence, long ackedNow) {
        chunkUnloaded(chunkX, chunkZ);
        if (clearSequence == Long.MAX_VALUE) {
            return;
        }
        if (unloads.size() >= MAX_UNLOADS) {
            pruneUnloads(ackedNow);
            if (unloads.size() >= MAX_UNLOADS) {
                // The client answers nothing: whatever it still has is not known.
                clearSequence = Long.MAX_VALUE;
                clearUnloads();
                return;
            }
        }
        long[] u = spareChunkCount > 0 ? spareChunks[--spareChunkCount] : new long[2];
        u[0] = sequence;
        u[1] = 0L;
        unloads.put(chunkKey(chunkX, chunkZ), u);
    }

    /** {@link #column}: the client has the column's chunk (its blocks as far as {@link #clientState} tells). */
    public static final int COLUMN_LOADED = 1;
    /** {@link #column}: the client certainly has no chunk there: an empty one, all air. */
    public static final int COLUMN_EMPTY = 0;
    /** {@link #column}: not known (chunk data or an unload in flight, or chunks not followed). */
    public static final int COLUMN_UNKNOWN = -1;

    /**
     * Whether a client tick that had answered {@code ackedSequence} had the chunk column at block {@code x, z}:
     * {@link #COLUMN_LOADED} once it has handled the chunk data (and no unload since), {@link #COLUMN_EMPTY} once it
     * has handled the unload or the new world with none sent since, else {@link #COLUMN_UNKNOWN}.
     */
    public synchronized int column(int x, int z, long ackedSequence) {
        long key = chunkKey(x >> 4, z >> 4);
        long[] c = chunks.get(key);
        if (c != null) {
            return c[0] < ackedSequence ? COLUMN_LOADED : COLUMN_UNKNOWN;
        }
        if (clearSequence == Long.MAX_VALUE || clearSequence >= ackedSequence) {
            return COLUMN_UNKNOWN;
        }
        long[] u = unloads.isEmpty() ? null : unloads.get(key);
        return u == null || u[0] < ackedSequence ? COLUMN_EMPTY : COLUMN_UNKNOWN;
    }

    /**
     * The columns as followed here, for a trace or replay segment that starts now ({@code traceChunk}): the new world
     * (followed or not), a load per column with chunk data and an unload per unload kept, each with
     * {@link ConnectionEvents#CHUNK_ANSWERED} where the client has answered past it. Netty thread, at a trace's start
     * or a keyframe; allocates nothing.
     */
    public synchronized void traceColumns(ConnectionEvents w, long nanos, long ackedSequence) {
        w.traceChunk(nanos, clearSequence == Long.MAX_VALUE ? ConnectionEvents.CHUNK_NEW_WORLD_UNFOLLOWED
                : answered(ConnectionEvents.CHUNK_NEW_WORLD, clearSequence, ackedSequence), 0, 0);
        traceColumns(w, nanos, ackedSequence, chunks, ConnectionEvents.CHUNK_LOAD);
        traceColumns(w, nanos, ackedSequence, unloads, ConnectionEvents.CHUNK_UNLOAD);
    }

    private static void traceColumns(ConnectionEvents w, long nanos, long acked, LongObjectMap<long[]> map,
            int kind) {
        long[] zero = map.zeroValue();
        if (zero != null) {
            w.traceChunk(nanos, answered(kind, zero[0], acked), 0, 0);
        }
        for (int i = 0, cap = map.capacity(); i < cap; i++) {
            long[] c = map.valueAt(i);
            if (c != null) {
                long key = map.keyAt(i);
                w.traceChunk(nanos, answered(kind, c[0], acked), (int) (key >> 32), (int) key);
            }
        }
    }

    private static int answered(int kind, long sequence, long acked) {
        return sequence < acked ? kind | ConnectionEvents.CHUNK_ANSWERED : kind;
    }

    private void pruneUnloads(long ackedNow) {
        int n = 0;
        long[] zero = unloads.zeroValue();
        if (zero != null && zero[0] < ackedNow) {
            chunkScratch[n++] = 0L;
        }
        for (int i = 0, cap = unloads.capacity(); i < cap; i++) {
            long[] u = unloads.valueAt(i);
            if (u != null && u[0] < ackedNow) {
                if (n == chunkScratch.length) {
                    chunkScratch = java.util.Arrays.copyOf(chunkScratch, n * 2);
                }
                chunkScratch[n++] = unloads.keyAt(i);
            }
        }
        for (int i = 0; i < n; i++) {
            releaseChunk(unloads.remove(chunkScratch[i]));
        }
    }

    private void clearUnloads() {
        long[] zero = unloads.zeroValue();
        releaseChunk(zero);
        for (int i = 0, cap = unloads.capacity(); i < cap && spareChunkCount < spareChunks.length; i++) {
            releaseChunk(unloads.valueAt(i));
        }
        unloads.clear();
    }

    private void releaseChunk(long[] c) {
        if (c != null && spareChunkCount < spareChunks.length) {
            spareChunks[spareChunkCount++] = c;
        }
    }

    /**
     * A block change carrying the state {@code state} ({@code id << 4 | data}) was written: as {@link #blockChanged},
     * and queued for {@link #reconcile}.
     */
    public synchronized void blockSent(int x, int y, int z, int state, long sequence, long nanos, long ackedNow) {
        long key = blockKey(x, y, z);
        enqueue(EVENT_BLOCK << 32 | (state & 0xFFFFFFFFL), key);
        if (resendCount > 0 && takeResend(key, state, sequence, nanos, ackedNow)) {
            return;
        }
        if (pistonMoves > 0) {
            pistonBlockSent(x, y, z, state, sequence, nanos);
        }
        long[] b = mark(x, y, z, sequence, nanos, ackedNow);
        // The answer to a touch repeats what the client holds. Not so the record's first event, what follows a change, and
        // another state than the one sent before.
        if (b[START] == nanos || (b[FIRST_SENT] < 0 ? !quiet(b, ackedNow, nanos) : b[LAST_STATE] != state)) {
            changed(b, sequence, nanos);
        }
        if (b[FIRST_SENT] < 0) {
            b[FIRST_SENT] = sequence;
        }
        b[FLAGS] &= ~(UNANSWERED | DOOR_HALF | SNOW_LAYER);
        b[LAST_STATE] = state;
        b[SENT_LAST] = 1;
        if (state >>> 4 == 36) {
            b[FLAGS] |= SENT_MOVING;
        }
        if ((b[FLAGS] & (CLICK_ONLY | PLACE_ONLY | ACT_ONLY)) != 0 && nanos - b[LAST_CLICK] > ECHO_NANOS) {
            b[FLAGS] &= ~(CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        }
        if (b[ECHO_SEQ] < 0 && nanos - b[LAST_CLICK] >= 0) {
            b[ECHO_SEQ] = sequence;
        }
        if (b[ACT_ECHO] < 0 && (b[ACT_HERE] != 0 || b[ACT_ABOVE] != 0)) {
            b[ACT_ECHO] = sequence;
        }
        if (state == 0) {
            b[FLAGS] |= SENT_AIR;
        } else if ((b[FLAGS] & SENT_SOLID) == 0) {
            b[FLAGS] |= SENT_SOLID;
            b[SENT_STATE] = state;
        } else if (b[SENT_STATE] != state) {
            b[FLAGS] |= SENT_MIXED;
        }
    }

    /** {@link #resent}: cells about to be sent again with the world's state, newest last in a ring. */
    static final int RESENDS = 64;
    /** A {@link #resent} cell's write must follow within this. */
    static final long RESEND_NANOS = 1_000_000_000L;
    private final long[] resendKeys = new long[RESENDS];
    private final int[] resendStates = new int[RESENDS];
    private final long[] resendNanos = new long[RESENDS];
    private int resendNext;
    private int resendCount;

    /**
     * Main thread: the platform is about to send this cell again with {@code state}, the state its world holds there
     * (a resync of the blocks around a setback target). Where the client already holds it (the block is settled and
     * not a ghost), or is about to (the last change of the block was a write of the same state), that write changes
     * nothing on the client, so it does not unsettle the block as other block changes do, nor put off when it settles
     * (setbacks coming faster than {@link #WINDOW_NANOS} would keep a block placed just before them unknown for good);
     * anywhere else the write counts as usual (it is what fixes the client). At most {@value #RESENDS} pending; the
     * write must follow within {@link #RESEND_NANOS}.
     */
    public synchronized void resent(int x, int y, int z, int state, long nanos) {
        resendKeys[resendNext] = blockKey(x, y, z);
        resendStates[resendNext] = state;
        resendNanos[resendNext] = nanos;
        resendNext = (resendNext + 1) % RESENDS;
        if (resendCount < RESENDS) {
            resendCount++;
        }
    }

    /**
     * True if this write is a pending {@link #resent} of a block the client already holds or was last sent (then
     * consumed).
     */
    private boolean takeResend(long key, int state, long sequence, long nanos, long ackedNow) {
        for (int k = 1; k <= resendCount; k++) {
            int i = (resendNext - k + RESENDS) % RESENDS;
            if (resendKeys[i] != key || resendStates[i] != state || resendNanos[i] == Long.MIN_VALUE
                    || nanos - resendNanos[i] > RESEND_NANOS) {
                continue;
            }
            resendNanos[i] = Long.MIN_VALUE;
            long[] b = blocks.get(key);
            long[] c = chunks.get(chunkKey((int) (key >> 38) >> 4, (int) (key << 38 >> 38) >> 4));
            if (b != null && !settled(b, ackedNow, nanos)) {
                return b[SENT_LAST] != 0 && b[LAST_STATE] == state && c != null && c[0] <= b[SEQ];
            }
            return c != null && c[0] < sequence;
        }
        return false;
    }

    /**
     * The client dug at the block ({@code C07} start, cancel or finish): it may set the block to air itself before
     * the server answers, which may refuse (WorldGuard) and send the block back. As long as nothing else changed the
     * block since it was last settled, {@link #clientState} still knows the two states the client can hold.
     */
    public synchronized void blockDug(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        blockDug(x, y, z, true, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockDug(int, int, int, long, long, long)}; {@code finished} for a {@code C07} finish (the client
     * broke the block), false for a start or cancel (it broke it only if it breaks at once, see {@link #clientState}).
     */
    public synchronized void blockDug(int x, int y, int z, boolean finished, long sequence, long nanos,
            long ackedNow) {
        blockDug(x, y, z, finished, -1, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockDug(int, int, int, boolean, long, long, long)}; {@code state} is the state the server's world
     * held at the block as the dig arrived ({@code id << 4 | data}, read before the main thread handled it), -1 if not
     * read: once the server has broken the block, {@link #clientState} knows what the client held before its break.
     */
    public synchronized void blockDug(int x, int y, int z, boolean finished, int state, long sequence, long nanos,
            long ackedNow) {
        blockDug(x, y, z, finished, true, state, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockDug(int, int, int, boolean, int, long, long, long)}; {@code mayBreak} false for a cancel, and for
     * a start that cannot have broken the block at once on this client ({@code BreakSpeed.mayBreakAtOnce}): the client
     * still holds it until a finish ({@link #held}).
     */
    public synchronized void blockDug(int x, int y, int z, boolean finished, boolean mayBreak, int state,
            long sequence, long nanos, long ackedNow) {
        long[] b = blocks.get(blockKey(x, y, z));
        boolean fresh = b == null || settled(b, ackedNow, nanos);
        b = mark(x, y, z, sequence, nanos, ackedNow);
        if (fresh) {
            b[FLAGS] = DIG_ONLY;
            b[FIRST_DIG] = nanos;
            b[DIG_STATE] = state > 0 ? state : -1;
        } else if (state >= 0 && state != b[DIG_STATE]) {
            // A read that raced the main thread, or the block changed: not known.
            b[DIG_STATE] = -1;
        }
        // A click record knows only the world's state: the dig may have broken it.
        b[FLAGS] &= ~(CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        if (finished || mayBreak) {
            changed(b, sequence, nanos);
        }
        if (finished && (b[FLAGS] & BROKE) == 0) {
            b[FLAGS] |= BROKE;
            b[FIRST_BREAK] = nanos;
        }
    }

    /**
     * A block change was written ({@code sequence} the current sent sequence) or the client dug at the block (it
     * predicts the result itself). {@code ackedNow} is the client's current acknowledged sequence, for pruning.
     */
    public synchronized void blockChanged(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        long[] b = mark(x, y, z, sequence, nanos, ackedNow);
        b[FLAGS] &= ~(DIG_ONLY | CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        changed(b, sequence, nanos);
    }

    /**
     * As {@link #blockChanged(int, int, int, long, long, long)} for a block click whose item may change the block in
     * ways not followed here (a hoe, seeds, a slab), with the click's {@code activation} ({@link #ACTIVATE_HERE},
     * {@link #ACTIVATE_BELOW} or {@link #ACTIVATE_NONE}): a block {@code onBlockActivated} changes takes the click
     * itself (the client then skips the item), so {@link #clientState} still follows it ({@link ClickEffects#activation}).
     */
    public synchronized void blockChanged(int x, int y, int z, int activation, long sequence, long nanos,
            long ackedNow) {
        long[] b = blocks.get(blockKey(x, y, z));
        boolean fresh = b == null || settled(b, ackedNow, nanos);
        b = mark(x, y, z, sequence, nanos, ackedNow);
        b[FLAGS] &= ~(DIG_ONLY | CLICK_ONLY | PLACE_ONLY);
        changed(b, sequence, nanos);
        if (activation == ACTIVATE_NONE || activation == ACTIVATE_UNKNOWN) {
            b[FLAGS] &= ~ACT_ONLY;
            return;
        }
        clicked(b, fresh, activation, nanos);
        b[LAST_CLICK] = nanos;
    }

    /**
     * The client right-clicked with a block item that places one block of a fixed shape ({@link
     * ClickEffects#simplePlace}); called for the clicked block (it takes the placement if replaceable) and the block
     * next to the clicked face. The client may set the block itself from the click on; {@link #placeConfirmed} says
     * where the server placed it, and {@link #clientState} decides from that and the echo.
     */
    public synchronized void blockPlaced(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        blockPlaced(x, y, z, -1, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockPlaced(int, int, int, long, long, long)}; {@code state} is the block the click places
     * ({@code id << 4 | data}, -1 if not known): where the server refuses it, {@link #clientState} knows the client
     * held it or the world's state until it handled the echo.
     */
    public synchronized void blockPlaced(int x, int y, int z, int state, long sequence, long nanos, long ackedNow) {
        blockPlaced(x, y, z, state, ACTIVATE_NONE, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockPlaced(int, int, int, int, long, long, long)} on the clicked block ({@code activation}
     * {@link #ACTIVATE_HERE} if the click runs {@code onBlockActivated} there: a door takes the click and nothing is
     * placed). The block next to the face ({@link #ACTIVATE_NONE}) may take the block.
     */
    public synchronized void blockPlaced(int x, int y, int z, int state, int activation, long sequence, long nanos,
            long ackedNow) {
        long[] b = blocks.get(blockKey(x, y, z));
        boolean fresh = b == null || settled(b, ackedNow, nanos);
        b = mark(x, y, z, sequence, nanos, ackedNow);
        if (activation == ACTIVATE_NONE || activation == ACTIVATE_UNKNOWN) {
            b[FLAGS] &= ~ACT_ONLY;
        } else {
            clicked(b, fresh, activation, nanos);
        }
        if (fresh || (b[FLAGS] & CLICK_ONLY) != 0) {
            // An earlier click that set nothing changed nothing.
            b[FLAGS] = PLACE_ONLY | (b[FLAGS] & (CLICKED | ACT_ONLY | UNANSWERED | DOOR_HALF | SNOW_LAYER));
            b[FIRST_DIG] = nanos;
            b[PLACE_STATE] = state;
        } else {
            b[FLAGS] &= ~DIG_ONLY;
            if (b[PLACE_STATE] != state) {
                b[PLACE_STATE] = -1;
            }
        }
        b[FLAGS] |= CLICKED;
        b[LAST_CLICK] = nanos;
        b[ECHO_SEQ] = -1;
        changed(b, sequence, nanos);
    }

    /**
     * Main thread: the server placed this player's block here ({@code BlockPlaceEvent}, not cancelled) over a block
     * that was {@link ClickEffects#airLike} ({@code priorAir}) or not.
     */
    public synchronized void placeConfirmed(int x, int y, int z, boolean priorAir) {
        placeConfirmed(x, y, z, priorAir, -1);
    }

    /**
     * As {@link #placeConfirmed(int, int, int, boolean)}; {@code priorState} is the state the placement replaced
     * ({@code id << 4 | data}, -1 if not known), for {@link #drainClickTargets}.
     */
    public synchronized void placeConfirmed(int x, int y, int z, boolean priorAir, int priorState) {
        long[] b = blocks.get(blockKey(x, y, z));
        if (b == null) {
            return;
        }
        if ((b[FLAGS] & (PLACE_ONLY | PLACED)) == PLACE_ONLY) {
            b[PRIOR_STATE] = priorState;
        }
        if ((b[FLAGS] & PLACE_ONLY) == 0) {
            b[FLAGS] &= ~CLICK_ONLY;
            changed(b, b[SEQ], b[NANOS]);
            return;
        }
        if ((b[FLAGS] & PLACED) != 0) {
            // Placed twice before settling: the block between is not known.
            b[FLAGS] &= ~PLACE_ONLY;
            return;
        }
        b[FLAGS] |= PLACED | (priorAir ? PRIOR_AIR : 0);
    }

    /**
     * True if only this client's placing clicks ({@link #blockPlaced}) with one known block and their echoes changed
     * the block since it last settled, and the server placed nothing there: {@link #clientState} decides it alone.
     */
    public synchronized boolean placing(int x, int y, int z) {
        long[] b = blocks.get(blockKey(x, y, z));
        return b != null && (b[FLAGS] & (PLACE_ONLY | PLACED)) == PLACE_ONLY && b[PLACE_STATE] > 0;
    }

    /**
     * The client right-clicked a block with an item that sets no block ({@link ClickEffects#inert}); called for the
     * clicked block, its upper and lower half and the block next to it the server echoes. The client keeps the world's
     * state there unless the block is {@link ClickEffects#activatable} ({@link #clientState} decides by the world's
     * state), so the server's echo does not make it unknown.
     */
    public synchronized void blockClicked(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        blockClicked(x, y, z, ACTIVATE_UNKNOWN, sequence, nanos, ackedNow);
    }

    /**
     * As {@link #blockClicked(int, int, int, long, long, long)}, with whether the click runs {@code onBlockActivated}
     * on this block or the one above ({@code activation}: {@link #ACTIVATE_HERE}, {@link #ACTIVATE_BELOW},
     * {@link #ACTIVATE_NONE}, {@link #ACTIVATE_UNKNOWN}). {@code PlayerControllerMP.onPlayerRightClick} runs it unless the player sneaks with an
     * item; a block it changes ({@link ClickEffects#activation}) is followed by {@link #clientState}.
     */
    public synchronized void blockClicked(int x, int y, int z, int activation, long sequence, long nanos,
            long ackedNow) {
        long[] b = blocks.get(blockKey(x, y, z));
        boolean fresh = b == null || settled(b, ackedNow, nanos);
        b = mark(x, y, z, sequence, nanos, ackedNow);
        if (fresh) {
            b[FLAGS] = CLICK_ONLY;
        }
        clicked(b, fresh, activation, nanos);
        if (activation == ACTIVATE_BELOW) {
            b[FLAGS] |= UNANSWERED;
            queueDoor(blockKey(x, y, z), -1);
        }
        b[FLAGS] |= CLICKED;
        b[LAST_CLICK] = nanos;
    }

    private void queueDoor(long key, int face) {
        if (doorClickCount < DOOR_CLICKS) {
            doorClicks[doorClickCount] = key;
            doorFaces[doorClickCount++] = face;
        }
    }

    /**
     * The client clicked {@code face} (0-5) of the block with a snow layer. {@code ItemSnow.onItemUse} goes on to the
     * block next to it if the clicked one does not take the layer itself ({@link ClickEffects#takesPlacement}), and
     * {@code ItemBlock.onItemUse} goes on once more from there if that one does not either (a liquid does not): the
     * layer ends two blocks from the clicked one. Here a click that set nothing; {@link #reconcile} decides whether it
     * may have set one there.
     */
    public synchronized void snowClicked(int x, int y, int z, int face, long sequence, long nanos, long ackedNow) {
        x += 2 * faceX(face);
        y += 2 * faceY(face);
        z += 2 * faceZ(face);
        blockClicked(x, y, z, ACTIVATE_NONE, sequence, nanos, ackedNow);
        long key = blockKey(x, y, z);
        long[] b = blocks.get(key);
        if (b == null) {
            // The table was full and is empty now: every block is unknown for a while.
            return;
        }
        if ((b[FLAGS] & (CLICK_ONLY | UNANSWERED)) == CLICK_ONLY) {
            b[FIRST_DIG] = nanos;
        }
        b[FLAGS] |= UNANSWERED;
        queueDoor(key, face);
    }

    private static int faceX(int face) {
        return face == 4 ? -1 : face == 5 ? 1 : 0;
    }

    private static int faceY(int face) {
        return face == 0 ? -1 : face == 1 ? 1 : 0;
    }

    private static int faceZ(int face) {
        return face == 2 ? -1 : face == 3 ? 1 : 0;
    }

    /**
     * Main thread: the server handles an activating click on this block now ({@code PlayerInteractEvent}, before it
     * runs {@code onBlockActivated}): {@code priorState} is the state its world holds, the state the client held
     * before its first activating click if nothing else changed the block since it settled. Only the first is kept.
     */
    public synchronized void activationSeen(int x, int y, int z, int priorState) {
        long[] b = blocks.get(blockKey(x, y, z));
        if (b != null && (b[FLAGS] & ACT_ONLY) != 0 && b[ACT_PRIOR] < 0 && priorState >= 0) {
            b[ACT_PRIOR] = priorState;
        }
    }

    /**
     * The block a {@code C08} with a face clicked, before {@link #blockPlaced}, {@link #blockClicked} or
     * {@link #blockChanged} mark it: if its chunk and the block itself were settled at the click (as {@link #stable}
     * at the client's acknowledged sequence {@code ackedNow}), the client held the world's state there, and the click
     * waits for {@link #drainClickTargets} on the main thread (at most {@value #CLICK_TARGETS} per drain).
     */
    public synchronized void clickTarget(int x, int y, int z, long nanos, long ackedNow) {
        target(x, y, z, TARGET_CLICK, -1, -1, nanos, ackedNow);
    }

    /**
     * As {@link #clickTarget(int, int, int, long, long)}, with the click's face and cursor bytes ({@code info}:
     * {@code face << 24 | cx << 16 | cy << 8 | cz}). Also keeps a click on a block only the client's own placements
     * changed since it settled ({@link #ownPlacedState}), for {@link ClickJudge#ownClicked}.
     */
    public synchronized void clickTarget(int x, int y, int z, int info, long nanos, long ackedNow) {
        target(x, y, z, TARGET_CLICK, -1, info, nanos, ackedNow);
    }

    /** A {@code C08} with a face ({@link #clickTarget}). */
    public static final int TARGET_CLICK = 0;
    /** A {@code C07} START ({@link #digTarget}). */
    public static final int TARGET_DIG_START = 1;
    /** A {@code C07} FINISH ({@link #digTarget}). */
    public static final int TARGET_DIG_FINISH = 2;
    /** A {@code C08} with a face on a block the client placed itself ({@link #ownPlacedState}). */
    private static final int TARGET_OWN = 3;

    /**
     * The block a {@code C07} START or FINISH ({@code finish}) dug, before {@link #blockDug} marks it, when the server's
     * world held a state the look ray cannot pick there at the dig ({@code priorState}, {@code id << 4 | data}, read on
     * the network thread as the packet arrived). As {@link #clickTarget}: kept only if the chunk and the block were
     * settled, so the client held the world's state; {@link #drainClickTargets} confirms it on the main thread.
     */
    public synchronized void digTarget(int x, int y, int z, boolean finish, int priorState, long nanos,
            long ackedNow) {
        target(x, y, z, finish ? TARGET_DIG_FINISH : TARGET_DIG_START, priorState, -1, nanos, ackedNow);
    }

    private void target(int x, int y, int z, int kind, int prior, int info, long nanos, long ackedNow) {
        long[] c = chunks.get(chunkKey(x >> 4, z >> 4));
        if (c == null || c[0] >= ackedNow || nanos - c[1] < WINDOW_NANOS) {
            return;
        }
        if (overflowed && (overflowSequence >= ackedNow || nanos - overflowNanos < WINDOW_NANOS)) {
            return;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        if (b != null && !settled(b, ackedNow, nanos)) {
            int own = kind == TARGET_CLICK && info >= 0 ? ownPlacedState(b) : -1;
            if (own < 0) {
                return;
            }
            kind = TARGET_OWN;
            prior = own;
        }
        if (clickCount == CLICK_TARGETS) {
            return;
        }
        clickKeys[clickCount] = blockKey(x, y, z);
        clickNanos[clickCount] = nanos;
        clickKinds[clickCount] = kind;
        clickPrior[clickCount] = prior;
        clickInfo[clickCount] = info;
        clickCount++;
    }

    /**
     * The block the client holds where only its own placements changed the block since it last settled, read before
     * the new click marks it: the server placed one known block there ({@link #placeConfirmed}) over plain air, and
     * every state sent since is that block. The client placed it itself on its click, or holds air until the echo;
     * a block click on air is not possible either, so a click there was on that block. -1 if not certain.
     */
    private static int ownPlacedState(long[] b) {
        long flags = b[FLAGS];
        if ((flags & (PLACE_ONLY | PLACED)) != (PLACE_ONLY | PLACED) || b[PLACE_STATE] <= 0 || b[PRIOR_STATE] != 0
                || (flags & (SENT_AIR | SENT_MIXED | SENT_MOVING | DIG_ONLY | CLICK_ONLY)) != 0) {
            return -1;
        }
        if ((flags & SENT_SOLID) != 0 && b[SENT_STATE] >>> 4 != b[PLACE_STATE] >>> 4) {
            return -1;
        }
        return (flags & SENT_SOLID) != 0 ? (int) b[SENT_STATE] : (int) b[PLACE_STATE];
    }

    /** What {@link #drainClickTargets} reports for each click. */
    public interface ClickJudge {
        /**
         * The block at {@code x, y, z} that the client clicked held {@code state} ({@code id << 4 | data}) on its
         * screen at the click; called only when that is certain.
         */
        void clicked(int x, int y, int z, int state);

        /**
         * As {@link #clicked(int, int, int, int)}, with the click's face and cursor ({@code info}, -1 if not given; see
         * {@link #clickTarget(int, int, int, int, long, long)}).
         */
        default void clicked(int x, int y, int z, int state, int info) {
            clicked(x, y, z, state);
        }

        /**
         * The client clicked ({@code info} as above) a block that it placed itself and that held {@code state} on its
         * screen ({@link #ownPlacedState}); not settled, so only for checks that hold on that block or air.
         */
        default void ownClicked(int x, int y, int z, int state, int info) {
        }

        /**
         * The block at {@code x, y, z} that the client dug ({@code C07} START, or FINISH with {@code finish}) held
         * {@code state} on its screen at the dig; called only when that is certain.
         */
        default void dug(int x, int y, int z, int state, boolean finish) {
        }
    }

    /** Block changes the platform saw on the main thread (block events), which no packet may have shown yet. */
    public interface MainThreadChanges {
        /** True if the block changed in the last {@link #WINDOW_NANOS} by anything else than the click's own placement. */
        boolean changed(int x, int y, int z);
    }

    /** True if clicks wait for {@link #drainClickTargets}. */
    public synchronized boolean hasClickTargets() {
        return clickCount > 0;
    }

    /**
     * Main thread: for every click {@link #clickTarget} kept, the state the client held at the clicked block, if it is
     * still certain: no packet, dig or other click changed the block since except the click itself and the server's
     * echo of the same state (or, after the server placed a block into the clicked one, the state it replaced), no
     * block event ({@code changes}), no ghost, and the world ({@code world}) loaded there.
     */
    public void drainClickTargets(WorldStates world, MainThreadChanges changes, ClickJudge judge) {
        int n;
        synchronized (this) {
            n = clickCount;
            for (int i = 0; i < n; i++) {
                long key = clickKeys[i];
                long[] b = blocks.get(key);
                int kind = clickKinds[i];
                drainedKinds[i] = kind;
                drainedInfo[i] = clickInfo[i];
                if (kind == TARGET_OWN) {
                    drainedState[i] = clickPrior[i];
                    drainedSent[i] = -1;
                } else if (kind == TARGET_CLICK) {
                    drainedState[i] = b == null ? CLICK_UNKNOWN : clickState(b, clickNanos[i]);
                    drainedSent[i] = b == null ? -1 : clickSent(b);
                } else {
                    drainedState[i] = b == null ? CLICK_UNKNOWN : digState(b, clickNanos[i], clickPrior[i]);
                    drainedSent[i] = -1;
                }
                drainedKeys[i] = key;
            }
            clickCount = 0;
        }
        for (int i = 0; i < n; i++) {
            long key = drainedKeys[i];
            int x = (int) (key >> 38);
            int y = (int) (key << 26 >> 52);
            int z = (int) (key << 38 >> 38);
            long known = drainedState[i];
            if (known == CLICK_UNKNOWN || ghost(x, y, z) || changes.changed(x, y, z)) {
                continue;
            }
            if (drainedKinds[i] == TARGET_OWN) {
                // The world must still hold the block (the server changed nothing there since but the echo).
                int now = world.state(x, y, z);
                if (now >= 0 && now >>> 4 == (int) known >>> 4) {
                    judge.ownClicked(x, y, z, (int) known, drainedInfo[i]);
                }
                continue;
            }
            if (drainedKinds[i] != TARGET_CLICK) {
                // The world must still hold the block the dig found: the server changed nothing there since.
                int now = world.state(x, y, z);
                if (now >= 0 && now >>> 4 == (int) known >>> 4) {
                    judge.dug(x, y, z, (int) known, drainedKinds[i] == TARGET_DIG_FINISH);
                }
                continue;
            }
            if (known >= 0) {
                judge.clicked(x, y, z, (int) known, drainedInfo[i]);
                continue;
            }
            int now = world.state(x, y, z);
            int sent = drainedSent[i];
            if (now >= 0 && (sent < 0 || sent == now)) {
                judge.clicked(x, y, z, now, drainedInfo[i]);
            }
        }
    }

    /** {@link #clickState}: not certain. */
    private static final long CLICK_UNKNOWN = Long.MIN_VALUE;
    /** {@link #clickState}: the client held the world's state (any state sent since must be it). */
    private static final long CLICK_WORLD = -1L;

    /**
     * The state the client held at the click at {@code nanos} on a block whose record {@code b} started with that
     * click: the state the server's placement replaced (0 or more), {@link #CLICK_WORLD} (the state sent since, if
     * any, is {@link #clickSent}) or {@link #CLICK_UNKNOWN}.
     */
    private static long clickState(long[] b, long nanos) {
        long flags = b[FLAGS];
        if (b[START] != nanos || (flags & (CLICK_ONLY | PLACE_ONLY)) == 0 || (flags & SENT_MIXED) != 0) {
            return CLICK_UNKNOWN;
        }
        if ((flags & PLACED) != 0) {
            // The server placed into the clicked block (it was replaceable): the client held what it replaced. Only
            // if no later click marked the block (its placement could be the one confirmed).
            return b[LAST_CLICK] == nanos && b[PRIOR_STATE] >= 0 ? b[PRIOR_STATE] : CLICK_UNKNOWN;
        }
        boolean air = (flags & SENT_AIR) != 0;
        boolean solid = (flags & SENT_SOLID) != 0;
        if (air && solid) {
            return CLICK_UNKNOWN;
        }
        return CLICK_WORLD;
    }

    /**
     * The state the client held at the dig at {@code nanos} on a block whose record {@code b} started with that dig:
     * {@code prior} (the server's state as the dig arrived) if every change since is that dig and the server's echo of
     * the same state, else {@link #CLICK_UNKNOWN}.
     */
    private static long digState(long[] b, long nanos, int prior) {
        long flags = b[FLAGS];
        if (prior < 0 || b[START] != nanos || b[FIRST_DIG] != nanos || (flags & DIG_ONLY) == 0
                || (flags & (SENT_MIXED | SENT_MOVING | CLICKED)) != 0) {
            return CLICK_UNKNOWN;
        }
        boolean air = (flags & SENT_AIR) != 0;
        boolean solid = (flags & SENT_SOLID) != 0;
        if (prior == 0 ? solid : air || solid && b[SENT_STATE] != prior) {
            return CLICK_UNKNOWN;
        }
        return prior;
    }

    /** The one state sent for the block since its record started, -1 if none. */
    private static int clickSent(long[] b) {
        long flags = b[FLAGS];
        return (flags & SENT_SOLID) != 0 ? (int) b[SENT_STATE] : (flags & SENT_AIR) != 0 ? 0 : -1;
    }

    /** The block's record, started anew if the last one had settled; never null (an overflow leaves a loose one). */
    private long[] mark(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        long key = blockKey(x, y, z);
        long[] b = blocks.get(key);
        if (b == null) {
            b = spareCount > 0 ? spare[--spareCount] : new long[RECORD];
            b[SEQ] = sequence;
            b[NANOS] = nanos;
            b[FLAGS] = 0;
            b[FIRST_DIG] = 0;
            b[SENT_STATE] = 0;
            b[LAST_CLICK] = 0;
            b[LAST_STATE] = 0;
            b[PRIOR_STATE] = -1;
            b[START] = nanos;
            b[PLACE_STATE] = -1;
            b[ECHO_SEQ] = -1;
            b[CHANGE_SEQ] = NO_CHANGE;
            b[FIRST_SENT] = -1;
            resetActivation(b);
            blocks.put(key, b);
        } else if (settled(b, ackedNow, nanos)) {
            b[SEQ] = sequence;
            b[NANOS] = nanos;
            b[FLAGS] = 0;
            b[PRIOR_STATE] = -1;
            b[START] = nanos;
            b[PLACE_STATE] = -1;
            b[ECHO_SEQ] = -1;
            b[CHANGE_SEQ] = NO_CHANGE;
            b[FIRST_SENT] = -1;
            resetActivation(b);
        } else {
            b[SEQ] = Math.max(b[SEQ], sequence);
            b[NANOS] = nanos;
        }
        b[SENT_LAST] = 0;
        if (blocks.size() >= PRUNE_AT && ++changesSincePrune >= PRUNE_AT / 4) {
            changesSincePrune = 0;
            prune(ackedNow, nanos);
            if (blocks.size() > MAX_BLOCKS) {
                clearBlocks();
                overflowed = true;
                overflowSequence = sequence;
                overflowNanos = nanos;
            }
        }
        return b;
    }

    /** The client may hold another block from now on ({@link #CHANGE_SEQ}). */
    private static void changed(long[] b, long sequence, long nanos) {
        b[CHANGE_SEQ] = sequence;
        b[CHANGE_NANOS] = nanos;
        b[FIRST_SENT] = -1;
    }

    /** No change since the record started, or the last one has settled, whatever touched the block after it. */
    private static boolean quiet(long[] b, long acked, long now) {
        return b[CHANGE_SEQ] == NO_CHANGE || b[CHANGE_SEQ] < acked && now - b[CHANGE_NANOS] >= WINDOW_NANOS;
    }

    private static void resetActivation(long[] b) {
        b[ACT_PRIOR] = -1;
        b[ACT_HERE] = 0;
        b[ACT_ABOVE] = 0;
        b[FIRST_ACT] = 0;
        b[LAST_ACT] = 0;
        b[ACT_ECHO] = -1;
    }

    /**
     * A click marked the record {@code b} ({@code fresh}: it had settled before): keeps {@link #ACT_ONLY} and counts an
     * activating click ({@code activation}).
     */
    private static void clicked(long[] b, boolean fresh, int activation, long nanos) {
        if (activation == ACTIVATE_UNKNOWN) {
            b[FLAGS] &= ~ACT_ONLY;
            return;
        }
        if (fresh) {
            b[FLAGS] |= ACT_ONLY;
        }
        if (activation == ACTIVATE_NONE || (b[FLAGS] & ACT_ONLY) == 0) {
            return;
        }
        if (b[ACT_HERE] == 0 && b[ACT_ABOVE] == 0) {
            b[FIRST_ACT] = nanos;
        }
        b[activation == ACTIVATE_HERE ? ACT_HERE : ACT_ABOVE]++;
        b[LAST_ACT] = nanos;
    }

    private static boolean settled(long[] b, long acked, long now) {
        return elapsed(b, acked, now) && (b[FLAGS] & DOOR_HALF) == 0;
    }

    private static boolean elapsed(long[] b, long acked, long now) {
        return b[SEQ] < acked && now - b[NANOS] >= WINDOW_NANOS;
    }

    /** Settled, or only held for a snow layer: too many of those must not fill the table ({@link #MAX_BLOCKS}). */
    private static boolean prunable(long[] b, long acked, long now) {
        return elapsed(b, acked, now) && (b[FLAGS] & (DOOR_HALF | SNOW_LAYER)) != DOOR_HALF;
    }

    /**
     * A block action for the piston at {@code x, y, z} ({@code S24}, extend or retract) was written after transaction
     * {@code sequence}: the client moves the blocks itself when it handles it (BlockPistonBase.onBlockEventReceived).
     */
    public synchronized void pistonSent(int x, int y, int z, long sequence) {
        pistonSent(x, y, z, sequence, null, 0L);
    }

    /**
     * As {@link #pistonSent(int, int, int, long)} with the move the {@code S24} carries ({@code null} if not known)
     * and when it was written: PredictionA plays it ({@link #pistonList}).
     */
    public synchronized void pistonSent(int x, int y, int z, long sequence, PistonMove move, long nanos) {
        if (pistonMove[pistonNext] != null) {
            pistonMoves--;
        }
        pistonPos[pistonNext] = blockKey(x, y, z);
        pistonSeq[pistonNext] = sequence;
        pistonHad[pistonNext] = Long.MIN_VALUE;
        pistonMove[pistonNext] = move;
        pistonNanos[pistonNext] = nanos;
        pistonEchoMin[pistonNext] = Long.MAX_VALUE;
        pistonEchoMax[pistonNext] = Long.MIN_VALUE;
        pistonEndMin[pistonNext] = Long.MAX_VALUE;
        pistonEndMax[pistonNext] = Long.MIN_VALUE;
        if (move != null) {
            pistonMoves++;
        }
        pistonNext = (pistonNext + 1) % PISTONS;
        if (pistonCount < PISTONS) {
            pistonCount++;
        }
    }

    /** A block change for one of a recent move's cells: the server's echo of the move (36) or its end. */
    private void pistonBlockSent(int x, int y, int z, int state, long sequence, long nanos) {
        for (int k = 1; k <= pistonCount; k++) {
            int i = (pistonNext - k + PISTONS) % PISTONS;
            PistonMove m = pistonMove[i];
            if (m == null) {
                continue;
            }
            if (nanos - pistonNanos[i] >= WINDOW_NANOS) {
                pistonMove[i] = null;
                pistonMoves--;
                continue;
            }
            if (sequence < pistonSeq[i] || m.cellAt(x, y, z) < 0) {
                continue;
            }
            if (state >>> 4 == 36) {
                pistonEchoMin[i] = Math.min(pistonEchoMin[i], sequence);
                pistonEchoMax[i] = Math.max(pistonEchoMax[i], sequence);
            } else {
                pistonEndMin[i] = Math.min(pistonEndMin[i], sequence);
                pistonEndMax[i] = Math.max(pistonEndMax[i], sequence);
            }
        }
    }

    /**
     * The moves PredictionA follows in the tick that had answered {@code ackedSequence} (main thread): the newest
     * {@code S24} of each piston that carried its move, from the client not having it yet until it certainly handled
     * the server's end of it, at most {@code max} (oldest first) into {@code moves}; {@code events} gets
     * {@link PredictionWorld#PISTON_NO}/{@code MAYBE}/{@code YES} for its start, echo and end (3 per move). For a 1.7
     * client, a move it plays differently ({@link PistonMove#legacyExact}) is left out (its cells stay unknown).
     * Returns the number, -1 if more than {@code max}.
     */
    public synchronized int pistonList(long ackedSequence, long nowNanos, PistonMove[] moves, int[] events,
                                       int max) {
        if (pistonMoves == 0) {
            return 0;
        }
        int n = 0;
        for (int k = pistonCount; k >= 1; k--) {
            int i = (pistonNext - k + PISTONS) % PISTONS;
            PistonMove m = pistonMove[i];
            if (m == null || nowNanos - pistonNanos[i] >= WINDOW_NANOS || newer(i, k)) {
                continue;
            }
            if (ackedSequence > pistonEndMax[i] && pistonEndMax[i] != Long.MIN_VALUE) {
                continue; // the client certainly holds the placed blocks
            }
            if (legacy && !m.legacyExact) {
                // A move a 1.7 client plays differently from the server's list: not followed, its cells stay
                // unknown to the prediction.
                continue;
            }
            if (n == max) {
                return -1;
            }
            moves[n] = m;
            events[n * 3] = status(ackedSequence, pistonSeq[i], pistonSeq[i]);
            events[n * 3 + 1] = status(ackedSequence, pistonEchoMin[i], pistonEchoMax[i]);
            events[n * 3 + 2] = status(ackedSequence, pistonEndMin[i], pistonEndMax[i]);
            n++;
        }
        return n;
    }

    /** True if an S24 newer than ring entry {@code i} ({@code k} back) is for the same piston. */
    private boolean newer(int i, int k) {
        for (int j = k - 1; j >= 1; j--) {
            if (pistonPos[(pistonNext - j + PISTONS) % PISTONS] == pistonPos[i]) {
                return true;
            }
        }
        return false;
    }

    /** Written after transactions {@code min..max} ({@link Long#MAX_VALUE}: not yet): handled before the tick? */
    private static int status(long acked, long min, long max) {
        if (min == Long.MAX_VALUE || acked < min) {
            return PredictionWorld.PISTON_NO;
        }
        return acked > max ? PredictionWorld.PISTON_YES : PredictionWorld.PISTON_MAYBE;
    }

    /** A client tick is about to be predicted (once per tick, before its {@link #pistonPhase} calls). */
    public synchronized void clientTick() {
        clientTicks++;
    }

    /**
     * Where the client is with the newest {@code S24} for the piston at {@code x, y, z} in the tick that had answered
     * {@code ackedSequence}: {@link #PISTON_NONE}, {@link #PISTON_BEFORE}, {@link #PISTON_MOVING} or
     * {@link #PISTON_DONE} ({@link #PISTON_TICKS} ticks after the first tick that answered past it).
     */
    public synchronized int pistonPhase(int x, int y, int z, long ackedSequence) {
        long key = blockKey(x, y, z);
        for (int k = 1; k <= pistonCount; k++) {
            int i = (pistonNext - k + PISTONS) % PISTONS;
            if (pistonPos[i] != key) {
                continue;
            }
            if (ackedSequence < pistonSeq[i]) {
                return PISTON_BEFORE;
            }
            if (ackedSequence == pistonSeq[i]) {
                return PISTON_MOVING;
            }
            if (pistonHad[i] == Long.MIN_VALUE) {
                pistonHad[i] = clientTicks;
            }
            return clientTicks - pistonHad[i] >= PISTON_TICKS ? PISTON_DONE : PISTON_MOVING;
        }
        return PISTON_NONE;
    }

    /**
     * For a cell a piston moved and the client has finished moving ({@link #PISTON_DONE}): true if it holds
     * {@code world}, as far as the block changes sent for it tell. The server's own changes during the move are sent
     * as echoes; only a moving block (id 36) handled after the client placed the block would leave it a box-less
     * moving block, so one sent must be followed by the final state, handled. False also after this client's own
     * clicks, digs or placements there, and for a ghost.
     */
    public synchronized boolean pistonSettled(int x, int y, int z, int world, long ackedSequence) {
        if (ghost(x, y, z)) {
            return false;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        if (b == null) {
            return true;
        }
        long flags = b[FLAGS];
        if ((flags & ~(SENT_AIR | SENT_SOLID | SENT_MIXED | SENT_MOVING)) != 0) {
            return false;
        }
        return (flags & SENT_MOVING) == 0 || ackedSequence > b[SEQ] && b[LAST_STATE] == world;
    }

    /** The client created a new world (join, respawn, world change): it has no chunks until they are sent again. */
    public synchronized void clear() {
        clear(Long.MAX_VALUE);
    }

    /**
     * As {@link #clear()}, written after transaction {@code sequence} by a platform that follows this client's chunk
     * data and unloads: once the client has answered past it, a column sent nothing since is empty ({@link #column}).
     * {@link Long#MAX_VALUE}: not followed, every column without chunk data stays not known.
     */
    public synchronized void clear(long sequence) {
        clearSequence = sequence;
        clearUnloads();
        pistonCount = 0;
        pistonMoves = 0;
        java.util.Arrays.fill(pistonMove, null);
        chunks.clear();
        clearBlocks();
        clickCount = 0;
        doorClickCount = 0;
        overflowed = false;
        changesSincePrune = 0;
        queued = 0;
        queueOverflowed = false;
        lostQueued = 0;
        lostPendingSet.clear();
        enqueue(EVENT_CLEAR << 32, 0L);
    }

    /**
     * As {@link #clear(long)} for the world of the join, when this began after the join was sent but before any chunk
     * was: what was sent meanwhile stays. False, and nothing changes, if the world is already followed.
     */
    public synchronized boolean followJoin(long sequence) {
        if (clearSequence != Long.MAX_VALUE) {
            return false;
        }
        clearSequence = sequence;
        return true;
    }

    /**
     * Main thread: compares the block states sent since the last call with {@code world} and keeps those it does not
     * hold as ghosts. Allocation-free once the buffers have grown to the busiest tick.
     */
    public void reconcile(WorldStates world) {
        long[] events;
        int n;
        boolean lost;
        long[] lostSections;
        int nLost;
        doorHalves(world);
        synchronized (this) {
            if (queued == 0 && !queueOverflowed && lostQueued == 0) {
                return;
            }
            events = queue;
            queue = draining;
            draining = events;
            n = queued;
            queued = 0;
            lost = queueOverflowed;
            queueOverflowed = false;
            lostSections = lostPending;
            lostPending = lostDraining;
            lostDraining = lostSections;
            nLost = lostQueued;
            lostQueued = 0;
            if (nLost > 0) {
                lostPendingSet.clear();
            }
        }
        if (lost) {
            ghosts.clear();
            lostGhosts.clear();
            lostCount = 0;
            ghostsLost = true;
        }
        for (int i = 0; i < n; i += 2) {
            long head = events[i];
            long key = events[i + 1];
            long kind = head >>> 32;
            if (kind == EVENT_CLEAR) {
                ghosts.clear();
                lostGhosts.clear();
                lostCount = 0;
                ghostsLost = false;
            } else if (kind == EVENT_CHUNK) {
                if (!ghosts.isEmpty()) {
                    dropGhosts(key, (int) head & ALL_SECTIONS);
                }
                if (lostCount > 0) {
                    dropLost(key, (int) head & ALL_SECTIONS);
                }
            } else {
                int x = (int) (key >> 38);
                int y = (int) (key << 26 >> 52);
                int z = (int) (key << 38 >> 38);
                int sent = (int) head;
                if (world.state(x, y, z) == sent) {
                    ghosts.remove(key);
                } else if (ghosts.size() < MAX_GHOSTS) {
                    ghosts.put(key, Boolean.TRUE);
                } else {
                    loseSection(sectionOf(key));
                }
            }
        }
        // After the events that fit: their sections may hold anything until chunk data replaces them.
        for (int i = 0; i < nLost; i++) {
            loseSection(lostSections[i]);
        }
    }

    /**
     * Main thread: which of the blocks under an activating click are a wooden door's lower half, and where a snow layer
     * may stay on the client ({@link #DOOR_HALF}).
     */
    private void doorHalves(WorldStates world) {
        int n;
        synchronized (this) {
            n = doorClickCount;
            if (n == 0) {
                return;
            }
            System.arraycopy(doorClicks, 0, drainedDoors, 0, n);
            System.arraycopy(doorFaces, 0, drainedFaces, 0, n);
            doorClickCount = 0;
        }
        for (int i = 0; i < n; i++) {
            long key = drainedDoors[i];
            int x = (int) (key >> 38);
            int y = (int) (key << 26 >> 52);
            int z = (int) (key << 38 >> 38);
            int lower = world.state(x, y, z);
            int face = drainedFaces[i];
            if (face >= 0 ? !snowMayStay(world, x, y, z, lower, face) : lower <= 0 || ClickEffects.activation(lower, false, true) != ClickEffects.TOGGLES
                    || world.state(x, y + 1, z) >>> 4 != lower >>> 4) {
                continue;
            }
            synchronized (this) {
                long[] b = blocks.get(key);
                if (b != null && (b[FLAGS] & UNANSWERED) != 0) {
                    b[FLAGS] |= face < 0 ? DOOR_HALF : DOOR_HALF | SNOW_LAYER;
                }
            }
        }
    }

    /**
     * True if the client puts a snow layer at {@code x, y, z} ({@code state}) by a click on {@code face} of the block
     * two on ({@link #snowClicked}), and it changes how the client moves there: in place of a liquid or a vine.
     */
    private static boolean snowMayStay(WorldStates world, int x, int y, int z, int state, int face) {
        if (!wetOrVine(state) || !ClickEffects.holdsSnow(world.state(x, y - 1, z))) {
            return false;
        }
        int dx = faceX(face);
        int dy = faceY(face);
        int dz = faceZ(face);
        int clicked = world.state(x - 2 * dx, y - 2 * dy, z - 2 * dz);
        // No ray hits a liquid, and a layer on a layer stays in that block.
        return clicked > 0 && !ClickEffects.takesPlacement(clicked) && !wet(clicked)
                && !(clicked >>> 4 == SNOW && dy > 0)
                && !ClickEffects.takesPlacement(world.state(x - dx, y - dy, z - dz));
    }

    private static boolean wet(int state) {
        return state >>> 4 >= 8 && state >>> 4 <= 11;
    }

    private static boolean wetOrVine(int state) {
        return state > 0 && (wet(state) || state >>> 4 == 106);
    }

    // Main thread only: 16-block sections whose ghosts are not known (value 1; 0 once chunk data replaced them).
    private final LongIntMap lostGhosts = new LongIntMap();
    private int lostCount;

    private void loseSection(long section) {
        if (ghostsLost || lostGhosts.get(section, 0) != 0) {
            return;
        }
        if (lostCount >= MAX_LOST_SECTIONS) {
            ghosts.clear();
            lostGhosts.clear();
            lostCount = 0;
            ghostsLost = true;
            return;
        }
        lostGhosts.put(section, 1, 0);
        lostCount++;
    }

    /** Chunk data replaced these sections on the client: what was lost there is known again. */
    private void dropLost(long chunkKey, int sections) {
        int chunkX = (int) (chunkKey >> 32);
        int chunkZ = (int) chunkKey;
        for (int sy = 0; sy < 16; sy++) {
            if ((sections & (1 << sy)) == 0) {
                continue;
            }
            long section = blockKey(chunkX, sy, chunkZ);
            if (lostGhosts.get(section, 0) != 0) {
                lostGhosts.put(section, 0, 0);
                lostCount--;
            }
        }
        if (lostCount == 0) {
            lostGhosts.clear();
        }
    }

    private static long sectionOf(long blockKey) {
        int x = (int) (blockKey >> 38);
        int y = (int) (blockKey << 26 >> 52);
        int z = (int) (blockKey << 38 >> 38);
        return blockKey(x >> 4, y >> 4, z >> 4);
    }

    /** Main thread: the client was sent a state for this block that the world did not hold. */
    public boolean ghost(int x, int y, int z) {
        return ghostsLost || (!ghosts.isEmpty() && ghosts.containsKey(blockKey(x, y, z)))
                || lostCount > 0 && lostGhosts.get(blockKey(x >> 4, y >> 4, z >> 4), 0) != 0;
    }

    int ghostCount() {
        return ghosts.size();
    }

    /**
     * True if the block's state on the client at an attack with acknowledged sequence {@code ackedSequence} was
     * certainly the one the server's world holds at {@code now}, as far as packets tell (the platform must still rule
     * out changes it made but has not sent yet).
     */
    public synchronized boolean stable(int x, int y, int z, long ackedSequence, long now) {
        if (!settledAround(x, y, z, ackedSequence, now)) {
            return false;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        return b == null || settled(b, ackedSequence, now);
    }

    /**
     * True if the client certainly held the block {@code id} (0 for air) the server's world holds at {@code now} at an
     * attack with acknowledged sequence {@code ackedSequence}: it was {@link #stable}, or would be without the client's own
     * touches that leave the block as it is, and the server's answers to them. A click on a wall, or a dig that is not
     * finished, must not turn off the proofs that rest on the wall for 3 s, or a cheat repeats one and is never judged.
     * Such a touch is
     * <ul>
     *   <li>a right click with an item that sets no block ({@link #blockClicked}), unless the block may open or be eaten
     *       ({@link ClickEffects#activatable});</li>
     *   <li>a dig's start that cannot have broken the block at once on this client, or its cancel
     *       ({@link #blockDug(int, int, int, boolean, boolean, int, long, long, long)}). The client breaks it at the
     *       finish, which counts as a change.</li>
     * </ul>
     * A change settles as in {@link #stable}, after {@link #WINDOW_NANOS} and an answer, and no touch puts that off. The
     * server answers a click with the block it holds: every state sent since the last change must be {@code id}, and the
     * client must have handled the first of them; until then it may still hold what a plugin replaced without an event.
     */
    public synchronized boolean held(int x, int y, int z, int id, long ackedSequence, long now) {
        if (id < 0 || !settledAround(x, y, z, ackedSequence, now)) {
            return false;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        if (b == null || settled(b, ackedSequence, now)) {
            return true;
        }
        if (!quiet(b, ackedSequence, now) || (b[FLAGS] & CLICKED) != 0 && ClickEffects.activatable(id)) {
            return false;
        }
        // 36: a block on the move.
        return b[FIRST_SENT] < 0 || b[FIRST_SENT] < ackedSequence && id != 36 && b[LAST_STATE] >>> 4 == id;
    }

    /** The client had the block's chunk for a while, and the block is no ghost: what remains is the block's record. */
    private boolean settledAround(int x, int y, int z, long ackedSequence, long now) {
        long[] c = chunks.get(chunkKey(x >> 4, z >> 4));
        if (c == null || c[0] >= ackedSequence || now - c[1] < WINDOW_NANOS) {
            return false;
        }
        if (overflowed && (overflowSequence >= ackedSequence || now - overflowNanos < WINDOW_NANOS)) {
            return false;
        }
        return !ghost(x, y, z);
    }

    /** {@link #clientState}: the client holds the world's state or air (bit 30 set on the state). */
    public static final int OR_AIR = com.rajozost.anticheat.core.movement.BlockStates.OR_AIR;

    /**
     * The block the client held at a tick that had answered {@code ackedSequence} and arrived at {@code tickNanos},
     * given the state {@code world} the server's world holds at {@code now}: {@code world} if it was settled (as
     * {@link #stable}), -1 if not known, or, while only the client's own digging changed it, what that leaves:
     * <ul>
     * <li>world air, nothing else sent: air from the client's break on (the first FINISH, or the first dig if none
     * finished: a start that broke it at once; the server let it through); before it the block the world held as the
     * digs arrived (not known if that was not read);</li>
     * <li>world not air, no air sent and nothing else sent: before the first dig the world's state, from it on the
     * world's state {@link #OR_AIR} (broken on the client and maybe not yet restored, the WorldGuard cobweb); but only
     * the world's state before the first FINISH if no restore was sent, or if the block cannot break at the start
     * ({@code startBreaks} false: a cobweb never does in survival, so a NoWeb that keeps starting digs at it is still
     * judged in it).</li>
     * </ul>
     */
    public synchronized int clientState(int x, int y, int z, int world, long ackedSequence, long now, long tickNanos) {
        return clientState(x, y, z, world, null, ackedSequence, now, tickNanos);
    }

    /** Whether a {@code C07} start may break a block at once on this client. */
    public interface StartBreaks {
        /** {@code state} as {@code id << 4 | data}, not air. */
        boolean mayBreakAtStart(int state);
    }

    /**
     * As {@link #clientState(int, int, int, int, long, long, long)}; {@code startBreaks} is asked only for a block
     * dug but not finished (null: every block may break at the start).
     */
    public synchronized int clientState(int x, int y, int z, int world, StartBreaks startBreaks, long ackedSequence,
            long now, long tickNanos) {
        timed = false;
        // The chunk data is the world's state when it was written; every change after it is a block record. Once the
        // client has handled it, it holds that: no time window (the wall checks keep theirs, see stable).
        long[] c = chunks.get(chunkKey(x >> 4, z >> 4));
        if (c == null || c[0] >= ackedSequence) {
            return -1;
        }
        if (overflowed && (overflowSequence >= ackedSequence || now - overflowNanos < WINDOW_NANOS)) {
            return -1;
        }
        if (ghost(x, y, z)) {
            return -1;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        if (b == null || settled(b, ackedSequence, now)) {
            return world;
        }
        timed = true;
        long flags = b[FLAGS];
        if (world < 0) {
            return -1;
        }
        if ((flags & SNOW_LAYER) != 0 && ((flags & CLICK_ONLY) != 0 || elapsed(b, ackedSequence, now))) {
            return wetOrVine(world) && tickNanos - b[FIRST_DIG] >= 0 ? BlockStates.either(SNOW << 4, world) : world;
        }
        if ((flags & ACT_ONLY) != 0) {
            // Only clicks and their echoes: only onBlockActivated may have changed it on the client.
            int s0 = b[ACT_PRIOR] >= 0 ? (int) b[ACT_PRIOR] : world;
            int act = b[ACT_HERE] == 0 && b[ACT_ABOVE] == 0 || s0 == 0 ? ClickEffects.KEEPS
                    : activation(s0, b[ACT_HERE] > 0, b[ACT_ABOVE] > 0);
            if (act == ClickEffects.TOGGLES || act == ClickEffects.EATS) {
                return activatedState(b, flags, s0, world, act, ackedSequence, tickNanos);
            }
            if (act == ClickEffects.OTHER) {
                return -1;
            }
            // The clicks left this block as it was on the client: as for clicks that set nothing (below).
        } else if ((flags & CLICKED) != 0 && ClickEffects.activatable(world >>> 4)) {
            return -1;
        }
        if ((flags & CLICK_ONLY) != 0) {
            // Only clicks that set no block and their echoes: the echoes must carry the world's state.
            if ((flags & SENT_MIXED) != 0 || (flags & SENT_SOLID) != 0 && b[SENT_STATE] != world
                    || (flags & SENT_AIR) != 0 && world != 0) {
                return -1;
            }
            return world;
        }
        if ((flags & PLACE_ONLY) != 0) {
            return placedState(b, flags, world, ackedSequence, tickNanos);
        }
        if ((flags & DIG_ONLY) == 0) {
            return -1;
        }
        boolean afterDig = tickNanos - b[FIRST_DIG] >= 0;
        // The client breaks a block itself at the FINISH of its dig (PlayerControllerMP.onPlayerDamageBlock, before
        // the tick's move), or at a START that breaks it at once (clickBlock).
        boolean broken = (flags & BROKE) != 0 && tickNanos - b[FIRST_BREAK] >= 0;
        if (world == 0) {
            if ((flags & SENT_SOLID) != 0) {
                return -1;
            }
            if (broken || afterDig && (flags & BROKE) == 0) {
                return answeredEarly && ackedSequence <= b[SEQ] + held && b[DIG_STATE] > 0
                        ? (int) b[DIG_STATE] | OR_AIR : 0;
            }
            // Not yet broken on the client: the block it dug at, as the world held it when the dig arrived. A dig that
            // finished had not broken it at an earlier START either (the client never digs at air).
            int dug = (int) b[DIG_STATE];
            return dug > 0 ? dug : -1;
        }
        if ((flags & SENT_AIR) != 0 || (flags & SENT_MIXED) != 0
                || ((flags & SENT_SOLID) != 0 && b[SENT_STATE] != world)) {
            return -1;
        }
        if (!afterDig) {
            // A restore sent before the tick may have replaced another state the client held: only sure if none was.
            return (flags & SENT_SOLID) == 0 ? world : -1;
        }
        if (!broken && ((flags & BROKE) != 0 && (flags & SENT_SOLID) == 0
                || startBreaks != null && !startBreaks.mayBreakAtStart(world))) {
            // Before the first FINISH: the client still holds the block (a restore sent the same state back); a START
            // broke it at once only if it can, and not before a later FINISH unless a restore brought it back.
            return world;
        }
        return world | OR_AIR;
    }

    /** The client is 1.7 (ViaRewind): it sees an iron trapdoor as a wooden one and opens it by hand. */
    private volatile boolean legacy;

    /** Whether the client is 1.7 ({@code PlayerContext.legacyClient}); may change once its version is known. */
    public void legacyClient(boolean legacy) {
        this.legacy = legacy;
    }

    /**
     * The transactions after a click, a dig or its echo within which the answer that ends a 1.19+ client's own block
     * change is there: ViaVersion sends it two ticks after the action, each tick starts with a transaction, and a
     * knockback adds its own.
     */
    private static final int ANSWER_WITHIN = 5;

    /** {@link #ANSWER_WITHIN} for a 1.19+ client, 0 for one that takes every block packet at once. */
    private volatile int held;
    /** The answer may also come before the server has handled the action (ViaVersion on the proxy). */
    private volatile boolean answeredEarly;

    /**
     * 1.19+ ({@code Protocols.putsBack}): the client keeps the block it changed itself, whatever block packets say, until
     * the answer to its action, and takes the server's state then ({@code BlockStatePredictionHandler}). {@code proxy}:
     * ViaVersion on the proxy answers at once, so the old state comes back before the server's own packet.
     */
    public void predicts(boolean predicts, boolean proxy) {
        held = predicts ? ANSWER_WITHIN : 0;
        answeredEarly = predicts && proxy;
    }

    /** {@link ClickEffects#activation} on the block the client sees. */
    private int activation(int state, boolean here, boolean above) {
        return ClickEffects.activation(legacy && state >>> 4 == 167 ? 96 << 4 | (state & 15) : state, here, above);
    }

    /** True if the last {@link #clientState} found the block not settled: its answer may depend on the tick's time. */
    private boolean timed;

    /** {@link #clientState}'s last answer came from a block not settled (it may differ for another tick time). */
    public synchronized boolean lastTimed() {
        return timed;
    }

    /**
     * A block only activating clicks and their echoes changed since it settled, one that the 1.8.9 client changes in
     * {@code onBlockActivated} ({@code act}: {@link ClickEffects#TOGGLES} or {@link ClickEffects#EATS}), which held
     * {@code s0} before the first click (the server's state when it handled it, or the world's if it has not yet):
     * <ul>
     * <li>before the first click: {@code s0};</li>
     * <li>after the last click, with every block change sent since handled and the last one sent after that click:
     * the world's state (the server's answer replaced whatever the client set);</li>
     * <li>after the last click, before it can have handled any echo: {@code s0} flipped once per click
     * ({@link ClickEffects#toggled}); a cake {@code s0} or one slice less (only the client knows whether it could
     * eat);</li>
     * <li>after one toggling click whose echoes all carry the toggled shape: that;</li>
     * <li>otherwise either of the two.</li>
     * </ul>
     * A 1.19+ client ({@link #predicts}): either of the two until the answer to the last click, then the world's state.
     * Not known if the world or a state sent is neither of the two, or for two clicks on a cake.
     */
    private int activatedState(long[] b, long flags, int s0, int world, int act, long ackedSequence,
            long tickNanos) {
        long clicks = act == ClickEffects.TOGGLES && ClickEffects.activation(s0, false, true) == ClickEffects.TOGGLES
                ? b[ACT_HERE] + b[ACT_ABOVE] : b[ACT_HERE];
        if (act == ClickEffects.EATS && clicks > 1) {
            return -1;
        }
        int t0 = act == ClickEffects.TOGGLES ? ClickEffects.toggled(s0) : ClickEffects.eaten(s0);
        if (!ClickEffects.sameShape(world, s0) && !ClickEffects.sameShape(world, t0)) {
            return -1;
        }
        if ((flags & SENT_MOVING) != 0 || (flags & SENT_AIR) != 0 && t0 != 0
                || (flags & SENT_SOLID) != 0 && !ClickEffects.sameShape((int) b[SENT_STATE], s0)
                && !ClickEffects.sameShape((int) b[SENT_STATE], t0)
                || (flags & SENT_MIXED) != 0 && !ClickEffects.sameShape((int) b[LAST_STATE], s0)
                && !ClickEffects.sameShape((int) b[LAST_STATE], t0)) {
            return -1;
        }
        if (tickNanos - b[FIRST_ACT] < 0) {
            return s0;
        }
        boolean afterAll = tickNanos - b[LAST_ACT] >= 0;
        if (held > 0) {
            // Its own flip until the answer to the last click, then the server's state.
            return !afterAll || ackedSequence <= b[SEQ] + held ? BlockStates.either(t0, s0)
                    : b[ACT_ECHO] < 0 || ClickEffects.sameShape((int) b[LAST_STATE], world) ? world : -1;
        }
        if (afterAll && b[ACT_ECHO] >= 0 && ackedSequence > b[SEQ] && b[NANOS] - b[LAST_CLICK] > 0) {
            return ClickEffects.sameShape((int) b[LAST_STATE], world) ? world : -1;
        }
        if (afterAll && act == ClickEffects.TOGGLES && (b[ACT_ECHO] < 0 || ackedSequence < b[ACT_ECHO])) {
            return (clicks & 1) == 0 ? s0 : t0;
        }
        if (afterAll && act == ClickEffects.TOGGLES && clicks == 1 && (flags & (SENT_AIR | SENT_MIXED)) == 0
                && ClickEffects.sameShape((int) b[SENT_STATE], t0)) {
            // One click, every echo since carries what it set: whichever the client handled, that shape.
            return t0;
        }
        return BlockStates.either(t0, s0);
    }

    /**
     * A {@link #PLACE_ONLY} block: where the server placed the block over air, air before the first click, the
     * world's state {@link #OR_AIR} from it on (the client may not have placed it itself, or not yet) and the world's
     * state once the client has handled the echo; where it did not place, the world's state if the client could not
     * have placed there either (not replaceable); else not known.
     */
    private int placedState(long[] b, long flags, int world, long ackedSequence, long tickNanos) {
        if ((flags & PLACED) == 0 && b[PLACE_STATE] > 0 && ClickEffects.airLike(world >>> 4)
                && (flags & SENT_MIXED) == 0 && ((flags & SENT_SOLID) == 0 || b[SENT_STATE] == world)
                && ((flags & SENT_AIR) == 0 || world == 0)) {
            // Not placed (refused, or not handled yet) where the client could place: the world's state before the
            // first click and once the client has handled the echo of the last one, the placed block or that between.
            if (tickNanos - b[FIRST_DIG] < 0 || b[ECHO_SEQ] >= 0 && ackedSequence > b[ECHO_SEQ] + held) {
                return world;
            }
            return (int) b[PLACE_STATE] | OR_AIR;
        }
        if (world == 0 || (flags & SENT_MIXED) != 0 || (flags & SENT_AIR) != 0
                || (flags & SENT_SOLID) != 0 && b[SENT_STATE] != world) {
            return -1;
        }
        if ((flags & PLACED) != 0) {
            if ((flags & SENT_SOLID) != 0 && ackedSequence > b[SEQ]) {
                // The client has handled the echo.
                return world;
            }
            if ((flags & PRIOR_AIR) == 0) {
                return -1;
            }
            return tickNanos - b[FIRST_DIG] >= 0 ? world | OR_AIR : 0;
        }
        if ((flags & SENT_SOLID) == 0 || ClickEffects.replaceable(world >>> 4)) {
            // No echo yet (the server has not handled the click) or a block the click could place into.
            return -1;
        }
        return world;
    }

    /**
     * Another player placed or broke this block at {@code changeNanos} (a block event), so that the world now holds
     * {@code world}: 1 if the client has certainly handled the block change sent after it (it holds {@code world}), 0
     * if it may not have (it holds the old state or {@code world}), -1 if not known (any other change since the block
     * last settled, a different state sent, a ghost, a chunk not settled).
     */
    public synchronized int otherChange(int x, int y, int z, int world, long changeNanos, long ackedSequence,
            long now) {
        return otherChange(x, y, z, world, -1, changeNanos, ackedSequence, now);
    }

    /**
     * As {@link #otherChange(int, int, int, int, long, long, long)}, with the state the block held before the change
     * ({@code prior}, -1 if not known): clicks before it that ran {@code onBlockActivated} only leave the old state
     * if they could not change {@code prior} on the client ({@link ClickEffects#activation}).
     */
    public synchronized int otherChange(int x, int y, int z, int world, int prior, long changeNanos,
            long ackedSequence, long now) {
        long[] c = chunks.get(chunkKey(x >> 4, z >> 4));
        if (c == null || c[0] >= ackedSequence) {
            return -1;
        }
        if (overflowed && (overflowSequence >= ackedSequence || now - overflowNanos < WINDOW_NANOS)) {
            return -1;
        }
        if (ghost(x, y, z)) {
            return -1;
        }
        long[] b = blocks.get(blockKey(x, y, z));
        if (b == null) {
            // Nothing sent yet: the change goes out at the end of the server tick.
            return 0;
        }
        long flags = b[FLAGS];
        if (b[NANOS] - changeNanos < 0) {
            // Only clicks that set nothing or their echoes before the change: the client held the old state.
            if ((flags & ~(CLICK_ONLY | CLICKED | ACT_ONLY | UNANSWERED | DOOR_HALF | SNOW_LAYER | SENT_AIR | SENT_SOLID)) != 0) {
                return -1;
            }
            if (b[ACT_HERE] == 0 && b[ACT_ABOVE] == 0) {
                return 0;
            }
            return (flags & ACT_ONLY) != 0 && prior >= 0
                    && activation(prior, b[ACT_HERE] > 0, b[ACT_ABOVE] > 0) == ClickEffects.KEEPS ? 0 : -1;
        }
        if ((flags & ~(SENT_AIR | SENT_SOLID)) != 0 || (flags & SENT_AIR) != 0 && (flags & SENT_SOLID) != 0
                || (flags & SENT_AIR) != 0 && world != 0
                || (flags & SENT_SOLID) != 0 && b[SENT_STATE] != world) {
            return -1;
        }
        return ackedSequence > b[SEQ] ? 1 : 0;
    }

    synchronized int trackedBlocks() {
        return blocks.size();
    }

    private void enqueue(long head, long key) {
        if (queueOverflowed) {
            return;
        }
        if (queued + 2 > queue.length) {
            if (queue.length >= 2 * MAX_QUEUE) {
                // Only the sections of what does not fit are lost (a dropped chunk event only keeps ghosts longer).
                if (head >>> 32 == EVENT_BLOCK) {
                    if (lostQueued == lostPending.length) {
                        if (lostQueued >= MAX_LOST_SECTIONS) {
                            queueOverflowed = true;
                            queued = 0;
                            lostQueued = 0;
                            lostPendingSet.clear();
                            return;
                        }
                        lostPending = java.util.Arrays.copyOf(lostPending, lostQueued * 2);
                    }
                    long section = sectionOf(key);
                    if (lostPendingSet.put(section, 1, 0) == 0) {
                        lostPending[lostQueued++] = section;
                    }
                }
                return;
            }
            queue = java.util.Arrays.copyOf(queue, queue.length * 2);
        }
        queue[queued++] = head;
        queue[queued++] = key;
    }

    /** Chunk data replaced these sections on the client: its ghosts there are gone. */
    private void dropGhosts(long chunkKey, int sections) {
        int chunkX = (int) (chunkKey >> 32);
        int chunkZ = (int) chunkKey;
        int n = 0;
        if (ghosts.zeroValue() != null && inSections(0L, chunkX, chunkZ, sections)) {
            ghostScratch[n++] = 0L;
        }
        for (int i = 0, cap = ghosts.capacity(); i < cap; i++) {
            long key = ghosts.keyAt(i);
            if (ghosts.valueAt(i) != null && inSections(key, chunkX, chunkZ, sections)) {
                if (n == ghostScratch.length) {
                    ghostScratch = java.util.Arrays.copyOf(ghostScratch, n * 2);
                }
                ghostScratch[n++] = key;
            }
        }
        for (int i = 0; i < n; i++) {
            ghosts.remove(ghostScratch[i]);
        }
    }

    private void prune(long ackedNow, long now) {
        int n = 0;
        long[] zero = blocks.zeroValue();
        if (zero != null && prunable(zero, ackedNow, now)) {
            scratchKeys[n++] = 0L;
        }
        for (int i = 0, cap = blocks.capacity(); i < cap; i++) {
            long[] b = blocks.valueAt(i);
            if (b != null && prunable(b, ackedNow, now)) {
                if (n == scratchKeys.length) {
                    scratchKeys = java.util.Arrays.copyOf(scratchKeys, n * 2);
                }
                scratchKeys[n++] = blocks.keyAt(i);
            }
        }
        for (int i = 0; i < n; i++) {
            release(blocks.remove(scratchKeys[i]));
        }
    }

    /** Every block record dropped (the records kept for reuse as far as they fit). */
    private void clearBlocks() {
        long[] zero = blocks.zeroValue();
        if (zero != null) {
            release(zero);
        }
        for (int i = 0, cap = blocks.capacity(); i < cap && spareCount < SPARE_RECORDS; i++) {
            long[] b = blocks.valueAt(i);
            if (b != null) {
                release(b);
            }
        }
        blocks.clear(PRUNE_AT * 2);
    }

    private void release(long[] b) {
        if (b != null && spareCount < SPARE_RECORDS) {
            spare[spareCount++] = b;
        }
    }

    private static boolean inSections(long key, int chunkX, int chunkZ, int sections) {
        int x = (int) (key >> 38);
        int y = (int) (key << 26 >> 52);
        int z = (int) (key << 38 >> 38);
        return x >> 4 == chunkX && z >> 4 == chunkZ && (sections & (1 << (y >> 4))) != 0;
    }

    private static long chunkKey(int chunkX, int chunkZ) {
        return ((long) chunkX << 32) | (chunkZ & 0xFFFFFFFFL);
    }

    /** Minecraft's packed block position: 26 bits x, 12 bits y, 26 bits z. */
    private static long blockKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }
}
