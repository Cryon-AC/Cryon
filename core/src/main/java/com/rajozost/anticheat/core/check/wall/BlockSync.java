package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PistonMove;
import com.rajozost.anticheat.core.movement.PredictionWorld;

import static com.rajozost.anticheat.core.check.wall.BlockRecord.ACT_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICKED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICK_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.DIG_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.DOOR_HALF;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACE_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_AIR;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MIXED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MOVING;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_SOLID;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SNOW_LAYER;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.UNANSWERED;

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
 *
 * <p>Each part keeps its own state, by the lock of this class: {@link SentChunks} the chunks, {@link BlockRecords} what
 * happened to each block ({@link BlockRecord}), {@link UnsettledBlocks} what that leaves the client with,
 * {@link SentPistons}, {@link GhostBlocks}, and the clicks that wait for the main thread ({@link ClickTargets},
 * {@link DoorClicks}).
 */
public final class BlockSync {

    /** Changes this recent never count as settled, whatever the client acknowledged. */
    public static final long WINDOW_NANOS = 3_000_000_000L;
    static final int PRUNE_AT = 4096;
    static final int MAX_BLOCKS = 16384;

    /** The state the server's world holds at a block, {@code id << 4 | data} as 1.8 sends it; main thread. */
    public interface WorldStates {
        /** {@code id << 4 | data}, or -1 if the chunk is not loaded. */
        int state(int x, int y, int z);
    }

    /** Unloads kept beyond this many: the ones the client has handled are dropped (view distance 15: 961). */
    static final int MAX_UNLOADS = 2048;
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

    /**
     * The server echoes a block click while handling it, on its next tick; a block change later than this after the
     * last click is something else (a plugin setting blocks without an event) and makes the block unknown.
     */
    public static final long ECHO_NANOS = 250_000_000L;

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

    private final SentChunks chunks = new SentChunks();
    private final BlockRecords records = new BlockRecords();
    private final SentPistons pistons = new SentPistons();
    private final Resends resends = new Resends();
    private final ClickTargets targets = new ClickTargets();
    private final DoorClicks doors = new DoorClicks();
    private final UnsettledBlocks unsettled = new UnsettledBlocks();
    private final GhostBlocks ghosts = new GhostBlocks();

    /** A full chunk (ground-up with sections) was written: the client replaces whatever it had there. */
    public synchronized void chunkLoaded(int chunkX, int chunkZ, long sequence, long nanos) {
        chunks.loaded(chunkX, chunkZ, sequence, nanos);
        ghosts.chunkSent(chunkX, chunkZ, GhostBlocks.ALL_SECTIONS);
    }

    /** Chunk sections were written for a chunk the client may already have (many changes in one section). */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, long sequence, long nanos) {
        chunkUpdated(chunkX, chunkZ, GhostBlocks.ALL_SECTIONS, sequence, nanos);
    }

    /** As {@link #chunkUpdated(int, int, long, long)}; {@code sections} is the packet's mask of 16-high sections. */
    public synchronized void chunkUpdated(int chunkX, int chunkZ, int sections, long sequence, long nanos) {
        ghosts.chunkSent(chunkX, chunkZ, sections);
        chunks.updated(chunkX, chunkZ, sequence, nanos);
    }

    /** The client drops the chunk (1.8: a ground-up chunk packet without sections). */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ) {
        chunks.unloaded(chunkX, chunkZ);
        ghosts.chunkSent(chunkX, chunkZ, GhostBlocks.ALL_SECTIONS);
    }

    /**
     * As {@link #chunkUnloaded(int, int)}, written after transaction {@code sequence}: once the client has answered
     * past it, the column is empty there ({@link #column}). {@code ackedNow} drops unloads it has handled.
     */
    public synchronized void chunkUnloaded(int chunkX, int chunkZ, long sequence, long ackedNow) {
        chunks.unloaded(chunkX, chunkZ, sequence, ackedNow);
        ghosts.chunkSent(chunkX, chunkZ, GhostBlocks.ALL_SECTIONS);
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
        return chunks.column(x, z, ackedSequence);
    }

    /**
     * The columns as followed here, for a trace or replay segment that starts now ({@code traceChunk}): the new world
     * (followed or not), a load per column with chunk data and an unload per unload kept, each with
     * {@link ConnectionEvents#CHUNK_ANSWERED} where the client has answered past it. Netty thread, at a trace's start
     * or a keyframe; allocates nothing.
     */
    public synchronized void traceColumns(ConnectionEvents w, long nanos, long ackedSequence) {
        chunks.trace(w, nanos, ackedSequence);
    }

    /**
     * A block change carrying the state {@code state} ({@code id << 4 | data}) was written: as {@link #blockChanged},
     * and queued for {@link #reconcile}.
     */
    public synchronized void blockSent(int x, int y, int z, int state, long sequence, long nanos, long ackedNow) {
        long key = BlockKeys.block(x, y, z);
        ghosts.blockSent(key, state);
        if (resends.take(key, state, nanos) && holds(x, y, z, state, sequence, nanos, ackedNow)) {
            return;
        }
        pistons.blockSent(x, y, z, state, sequence, nanos);
        records.mark(x, y, z, sequence, nanos, ackedNow).sent(state, sequence, ackedNow);
    }

    /**
     * Main thread: the platform is about to send this cell again with {@code state}, the state its world holds there
     * (a resync of the blocks around a setback target). Where the client already holds it (the block is settled and
     * not a ghost), or is about to (the last change of the block was a write of the same state), that write changes
     * nothing on the client, so it does not unsettle the block as other block changes do, nor put off when it settles
     * (setbacks coming faster than {@link #WINDOW_NANOS} would keep a block placed just before them unknown for good);
     * anywhere else the write counts as usual (it is what fixes the client). At most {@value Resends#RESENDS} pending;
     * the write must follow within {@link Resends#RESEND_NANOS}.
     */
    public synchronized void resent(int x, int y, int z, int state, long nanos) {
        resends.add(BlockKeys.block(x, y, z), state, nanos);
    }

    /** A {@link #resent} write that changes nothing: the client holds {@code state} already, or was last sent it. */
    private boolean holds(int x, int y, int z, int state, long sequence, long nanos, long ackedNow) {
        BlockRecord b = records.get(x, y, z);
        if (b != null && !b.settled(ackedNow, nanos)) {
            return b.sentLast && b.lastState == state && chunks.sentBefore(x, z, b.seq, true);
        }
        return chunks.sentBefore(x, z, sequence, false);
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
        boolean fresh = records.settled(x, y, z, ackedNow, nanos);
        records.mark(x, y, z, sequence, nanos, ackedNow).dug(fresh, finished, mayBreak, state, sequence);
    }

    /**
     * A block change was written ({@code sequence} the current sent sequence) or the client dug at the block (it
     * predicts the result itself). {@code ackedNow} is the client's current acknowledged sequence, for pruning.
     */
    public synchronized void blockChanged(int x, int y, int z, long sequence, long nanos, long ackedNow) {
        BlockRecord b = records.mark(x, y, z, sequence, nanos, ackedNow);
        b.flags &= ~(DIG_ONLY | CLICK_ONLY | PLACE_ONLY | ACT_ONLY);
        b.changed(sequence);
    }

    /**
     * As {@link #blockChanged(int, int, int, long, long, long)} for a block click whose item may change the block in
     * ways not followed here (a hoe, seeds, a slab), with the click's {@code activation} ({@link #ACTIVATE_HERE},
     * {@link #ACTIVATE_BELOW} or {@link #ACTIVATE_NONE}): a block {@code onBlockActivated} changes takes the click
     * itself (the client then skips the item), so {@link #clientState} still follows it
     * ({@link ClickEffects#activation}).
     */
    public synchronized void blockChanged(int x, int y, int z, int activation, long sequence, long nanos,
            long ackedNow) {
        boolean fresh = records.settled(x, y, z, ackedNow, nanos);
        BlockRecord b = records.mark(x, y, z, sequence, nanos, ackedNow);
        b.flags &= ~(DIG_ONLY | CLICK_ONLY | PLACE_ONLY);
        b.changed(sequence);
        if (activation == ACTIVATE_NONE || activation == ACTIVATE_UNKNOWN) {
            b.flags &= ~ACT_ONLY;
            return;
        }
        b.clicked(fresh, activation);
        b.lastClick = nanos;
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
        boolean fresh = records.settled(x, y, z, ackedNow, nanos);
        records.mark(x, y, z, sequence, nanos, ackedNow).placed(fresh, state, activation, sequence);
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
        BlockRecord b = records.get(x, y, z);
        if (b != null) {
            b.placeConfirmed(priorAir, priorState);
        }
    }

    /**
     * True if only this client's placing clicks ({@link #blockPlaced}) with one known block and their echoes changed
     * the block since it last settled, and the server placed nothing there: {@link #clientState} decides it alone.
     */
    public synchronized boolean placing(int x, int y, int z) {
        BlockRecord b = records.get(x, y, z);
        return b != null && (b.flags & (PLACE_ONLY | PLACED)) == PLACE_ONLY && b.placeState > 0;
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
     * {@link #ACTIVATE_NONE}, {@link #ACTIVATE_UNKNOWN}). {@code PlayerControllerMP.onPlayerRightClick} runs it unless
     * the player sneaks with an item; a block it changes ({@link ClickEffects#activation}) is followed by
     * {@link #clientState}.
     */
    public synchronized void blockClicked(int x, int y, int z, int activation, long sequence, long nanos,
            long ackedNow) {
        boolean fresh = records.settled(x, y, z, ackedNow, nanos);
        BlockRecord b = records.mark(x, y, z, sequence, nanos, ackedNow);
        if (fresh) {
            b.flags = CLICK_ONLY;
        }
        b.clicked(fresh, activation);
        if (activation == ACTIVATE_BELOW) {
            b.flags |= UNANSWERED;
            doors.add(BlockKeys.block(x, y, z), -1);
        }
        b.flags |= CLICKED;
        b.lastClick = nanos;
    }

    /**
     * The client clicked {@code face} (0-5) of the block with a snow layer. {@code ItemSnow.onItemUse} goes on to the
     * block next to it if the clicked one does not take the layer itself ({@link ClickEffects#takesPlacement}), and
     * {@code ItemBlock.onItemUse} goes on once more from there if that one does not either (a liquid does not): the
     * layer ends two blocks from the clicked one. Here a click that set nothing; {@link #reconcile} decides whether it
     * may have set one there.
     */
    public synchronized void snowClicked(int x, int y, int z, int face, long sequence, long nanos, long ackedNow) {
        x += 2 * DoorClicks.faceX(face);
        y += 2 * DoorClicks.faceY(face);
        z += 2 * DoorClicks.faceZ(face);
        blockClicked(x, y, z, ACTIVATE_NONE, sequence, nanos, ackedNow);
        long key = BlockKeys.block(x, y, z);
        BlockRecord b = records.get(key);
        if (b == null) {
            // The table was full and is empty now: every block is unknown for a while.
            return;
        }
        if ((b.flags & (CLICK_ONLY | UNANSWERED)) == CLICK_ONLY) {
            b.firstDig = nanos;
        }
        b.flags |= UNANSWERED;
        doors.add(key, face);
    }

    /**
     * Main thread: the server handles an activating click on this block now ({@code PlayerInteractEvent}, before it
     * runs {@code onBlockActivated}): {@code priorState} is the state its world holds, the state the client held
     * before its first activating click if nothing else changed the block since it settled. Only the first is kept.
     */
    public synchronized void activationSeen(int x, int y, int z, int priorState) {
        BlockRecord b = records.get(x, y, z);
        if (b != null && (b.flags & ACT_ONLY) != 0 && b.actPrior < 0 && priorState >= 0) {
            b.actPrior = priorState;
        }
    }

    /**
     * The block a {@code C08} with a face clicked, before {@link #blockPlaced}, {@link #blockClicked} or
     * {@link #blockChanged} mark it: if its chunk and the block itself were settled at the click (as {@link #stable}
     * at the client's acknowledged sequence {@code ackedNow}), the client held the world's state there, and the click
     * waits for {@link #drainClickTargets} on the main thread (at most {@value ClickTargets#CLICK_TARGETS} per drain).
     */
    public synchronized void clickTarget(int x, int y, int z, long nanos, long ackedNow) {
        target(x, y, z, TARGET_CLICK, -1, -1, nanos, ackedNow);
    }

    /**
     * As {@link #clickTarget(int, int, int, long, long)}, with the click's face and cursor bytes ({@code info}:
     * {@code face << 24 | cx << 16 | cy << 8 | cz}). Also keeps a click on a block only the client's own placements
     * changed since it settled ({@link ClickTargets#ownPlacedState}), for {@link ClickJudge#ownClicked}.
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

    /**
     * The block a {@code C07} START or FINISH ({@code finish}) dug, before {@link #blockDug} marks it, when the
     * server's world held a state the look ray cannot pick there at the dig ({@code priorState},
     * {@code id << 4 | data}, read on the network thread as the packet arrived). As {@link #clickTarget}: kept only if
     * the chunk and the block were settled, so the client held the world's state; {@link #drainClickTargets} confirms
     * it on the main thread.
     */
    public synchronized void digTarget(int x, int y, int z, boolean finish, int priorState, long nanos,
            long ackedNow) {
        target(x, y, z, finish ? TARGET_DIG_FINISH : TARGET_DIG_START, priorState, -1, nanos, ackedNow);
    }

    private void target(int x, int y, int z, int kind, int prior, int info, long nanos, long ackedNow) {
        if (chunks.settled(x, z, ackedNow, nanos) && !records.lost(ackedNow, nanos)) {
            BlockRecord b = records.get(x, y, z);
            targets.add(x, y, z, kind, prior, info, nanos, b == null || b.settled(ackedNow, nanos) ? null : b);
        }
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
         * screen ({@link ClickTargets#ownPlacedState}); not settled, so only for checks that hold on that block or air.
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
        /**
         * True if the block changed in the last {@link #WINDOW_NANOS} by anything else than the click's own placement.
         */
        boolean changed(int x, int y, int z);
    }

    /** True if clicks wait for {@link #drainClickTargets}. */
    public synchronized boolean hasClickTargets() {
        return targets.waiting();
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
            n = targets.take(records);
        }
        targets.judge(n, world, changes, ghosts, judge);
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
        pistons.sent(x, y, z, sequence, move, nanos);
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
        return pistons.list(ackedSequence, nowNanos, unsettled.legacyClient(), moves, events, max);
    }

    /** A client tick is about to be predicted (once per tick, before its {@link #pistonPhase} calls). */
    public synchronized void clientTick() {
        pistons.clientTick();
    }

    /**
     * Where the client is with the newest {@code S24} for the piston at {@code x, y, z} in the tick that had answered
     * {@code ackedSequence}: {@link #PISTON_NONE}, {@link #PISTON_BEFORE}, {@link #PISTON_MOVING} or
     * {@link #PISTON_DONE} ({@link #PISTON_TICKS} ticks after the first tick that answered past it).
     */
    public synchronized int pistonPhase(int x, int y, int z, long ackedSequence) {
        return pistons.phase(x, y, z, ackedSequence);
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
        BlockRecord b = records.get(x, y, z);
        if (b == null) {
            return true;
        }
        long flags = b.flags;
        if ((flags & ~(SENT_AIR | SENT_SOLID | SENT_MIXED | SENT_MOVING)) != 0) {
            return false;
        }
        return (flags & SENT_MOVING) == 0 || ackedSequence > b.seq && b.lastState == world;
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
        chunks.clear(sequence);
        pistons.clear();
        records.clear();
        targets.clear();
        doors.clear();
        ghosts.clear();
    }

    /**
     * As {@link #clear(long)} for the world of the join, when this began after the join was sent but before any chunk
     * was: what was sent meanwhile stays. False, and nothing changes, if the world is already followed.
     */
    public synchronized boolean followJoin(long sequence) {
        return chunks.followJoin(sequence);
    }

    /**
     * Main thread: compares the block states sent since the last call with {@code world} and keeps those it does not
     * hold as ghosts. Allocation-free once the buffers have grown to the busiest tick.
     */
    public void reconcile(WorldStates world) {
        doorHalves(world);
        boolean sent;
        synchronized (this) {
            sent = ghosts.take();
        }
        if (sent) {
            ghosts.compare(world);
        }
    }

    /**
     * Main thread: which of the blocks under an activating click are a wooden door's lower half, and where a snow layer
     * may stay on the client ({@link BlockRecord#DOOR_HALF}).
     */
    private void doorHalves(WorldStates world) {
        int n;
        synchronized (this) {
            n = doors.take();
        }
        for (int i = 0; i < n; i++) {
            if (!doors.mayKeep(i, world)) {
                continue;
            }
            synchronized (this) {
                BlockRecord b = records.get(doors.key(i));
                if (b != null && (b.flags & UNANSWERED) != 0) {
                    b.flags |= doors.snow(i) ? DOOR_HALF | SNOW_LAYER : DOOR_HALF;
                }
            }
        }
    }

    /** Main thread: the client was sent a state for this block that the world did not hold. */
    public boolean ghost(int x, int y, int z) {
        return ghosts.ghost(x, y, z);
    }

    int ghostCount() {
        return ghosts.count();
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
        BlockRecord b = records.get(x, y, z);
        return b == null || b.settled(ackedSequence, now);
    }

    /**
     * True if the client certainly held the block {@code id} (0 for air) the server's world holds at {@code now} at an
     * attack with acknowledged sequence {@code ackedSequence}: it was {@link #stable}, or would be without the client's
     * own touches that leave the block as it is, and the server's answers to them. A click on a wall, or a dig that is
     * not finished, must not turn off the proofs that rest on the wall for 3 s, or a cheat repeats one and is never
     * judged. Such a touch is
     * <ul>
     *   <li>a right click with an item that sets no block ({@link #blockClicked}), unless the block may open or be
     * eaten ({@link ClickEffects#activatable});</li>
     *   <li>a dig's start that cannot have broken the block at once on this client, or its cancel
     *       ({@link #blockDug(int, int, int, boolean, boolean, int, long, long, long)}). The client breaks it at the
     *       finish, which counts as a change.</li>
     * </ul>
     * A change settles as in {@link #stable}, after {@link #WINDOW_NANOS} and an answer, and no touch puts that off.
     * The server answers a click with the block it holds: every state sent since the last change must be {@code id},
     * and the client must have handled the first of them; until then it may still hold what a plugin replaced without
     * an event.
     */
    public synchronized boolean held(int x, int y, int z, int id, long ackedSequence, long now) {
        if (id < 0 || !settledAround(x, y, z, ackedSequence, now)) {
            return false;
        }
        BlockRecord b = records.get(x, y, z);
        if (b == null || b.settled(ackedSequence, now)) {
            return true;
        }
        if (!b.quiet(ackedSequence, now) || (b.flags & CLICKED) != 0 && ClickEffects.activatable(id)) {
            return false;
        }
        // 36: a block on the move.
        return b.firstSent < 0 || b.firstSent < ackedSequence && id != 36 && b.lastState >>> 4 == id;
    }

    /** The client had the block's chunk for a while, and the block is no ghost: what remains is the block's record. */
    private boolean settledAround(int x, int y, int z, long ackedSequence, long now) {
        return chunks.settled(x, z, ackedSequence, now) && !records.lost(ackedSequence, now) && !ghost(x, y, z);
    }

    /** {@link #clientState}: the client holds the world's state or air (bit 30 set on the state). */
    public static final int OR_AIR = BlockStates.OR_AIR;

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
        if (!chunks.has(x, z, ackedSequence) || records.lost(ackedSequence, now) || ghost(x, y, z)) {
            return -1;
        }
        BlockRecord b = records.get(x, y, z);
        if (b == null || b.settled(ackedSequence, now)) {
            return world;
        }
        timed = true;
        return unsettled.state(b, world, startBreaks, ackedSequence, now, tickNanos);
    }

    /** Whether the client is 1.7 ({@code PlayerContext.legacyClient}); may change once its version is known. */
    public void legacyClient(boolean legacy) {
        unsettled.legacyClient(legacy);
    }

    /**
     * 1.19+ ({@code Protocols.putsBack}): the client keeps the block it changed itself, whatever block packets say,
     * until the answer to its action, and takes the server's state then ({@code BlockStatePredictionHandler}).
     * {@code proxy}: ViaVersion on the proxy answers at once, so the old state comes back before the server's own
     * packet.
     */
    public void predicts(boolean predicts, boolean proxy) {
        unsettled.predicts(predicts, proxy);
    }

    /** True if the last {@link #clientState} found the block not settled: its answer may depend on the tick's time. */
    private boolean timed;

    /** {@link #clientState}'s last answer came from a block not settled (it may differ for another tick time). */
    public synchronized boolean lastTimed() {
        return timed;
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
        if (!chunks.has(x, z, ackedSequence) || records.lost(ackedSequence, now) || ghost(x, y, z)) {
            return -1;
        }
        BlockRecord b = records.get(x, y, z);
        // Nothing sent yet: the change goes out at the end of the server tick.
        return b == null ? 0 : unsettled.otherChange(b, world, prior, changeNanos, ackedSequence);
    }

    synchronized int trackedBlocks() {
        return records.size();
    }

}
