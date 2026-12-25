package com.rajozost.anticheat.core.check.wall;

import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICKED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.CLICK_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.DIG_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.PLACE_ONLY;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_AIR;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MIXED;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_MOVING;
import static com.rajozost.anticheat.core.check.wall.BlockRecord.SENT_SOLID;

/** The clicks and digs that wait for the main thread to say what the client held there, by {@link BlockSync}'s lock. */
final class ClickTargets {
    /** A {@code C08} with a face on a block the client placed itself ({@link #ownPlacedState}). */
    private static final int TARGET_OWN = 3;
    /** {@link BlockSync#clickTarget}: clicks waiting for the main thread. */
    static final int CLICK_TARGETS = 16;
    private final long[] keys = new long[CLICK_TARGETS];
    private final long[] times = new long[CLICK_TARGETS];
    /** {@link BlockSync#TARGET_CLICK}, {@link BlockSync#TARGET_DIG_START} or {@link BlockSync#TARGET_DIG_FINISH}. */
    private final int[] kinds = new int[CLICK_TARGETS];
    /** Dig targets: the state the server's world held when the dig arrived. */
    private final int[] priors = new int[CLICK_TARGETS];
    /** Block clicks: {@code face << 24 | cursor x << 16 | y << 8 | z} (ScaffoldH), -1 if not given. */
    private final int[] infos = new int[CLICK_TARGETS];
    private int count;
    // Main thread: the drained ones.
    private final int[] drainedKinds = new int[CLICK_TARGETS];
    private final int[] drainedInfo = new int[CLICK_TARGETS];
    private final long[] drainedKeys = new long[CLICK_TARGETS];
    private final long[] drainedState = new long[CLICK_TARGETS];
    private final int[] drainedSent = new int[CLICK_TARGETS];
    /** {@link #clickState}: not certain. */
    private static final long CLICK_UNKNOWN = Long.MIN_VALUE;
    /** {@link #clickState}: the client held the world's state (any state sent since must be it). */
    private static final long CLICK_WORLD = -1L;

    boolean waiting() {
        return count > 0;
    }

    void clear() {
        count = 0;
    }

    /** {@code b}: the block's record if it has not settled, null if the client certainly held the world's state. */
    void add(int x, int y, int z, int kind, int prior, int info, long nanos, BlockRecord b) {
        if (b != null) {
            int own = kind == BlockSync.TARGET_CLICK && info >= 0 ? ownPlacedState(b) : -1;
            if (own < 0) {
                return;
            }
            kind = TARGET_OWN;
            prior = own;
        }
        if (count == CLICK_TARGETS) {
            return;
        }
        keys[count] = BlockKeys.block(x, y, z);
        times[count] = nanos;
        kinds[count] = kind;
        priors[count] = prior;
        infos[count] = info;
        count++;
    }

    /**
     * The block the client holds where only its own placements changed the block since it last settled, read before
     * the new click marks it: the server placed one known block there ({@link BlockSync#placeConfirmed}) over plain
     * air, and every state sent since is that block. The client placed it itself on its click, or holds air until the
     * echo; a block click on air is not possible either, so a click there was on that block. -1 if not certain.
     */
    private static int ownPlacedState(BlockRecord b) {
        long flags = b.flags;
        if ((flags & (PLACE_ONLY | PLACED)) != (PLACE_ONLY | PLACED) || b.placeState <= 0 || b.priorState != 0
                || (flags & (SENT_AIR | SENT_MIXED | SENT_MOVING | DIG_ONLY | CLICK_ONLY)) != 0) {
            return -1;
        }
        if ((flags & SENT_SOLID) != 0 && b.sentState >>> 4 != b.placeState >>> 4) {
            return -1;
        }
        return (flags & SENT_SOLID) != 0 ? b.sentState : b.placeState;
    }

    /** Takes the waiting ones, with what their records tell; returns how many for {@link #judge}. */
    int take(BlockRecords blocks) {
        int n = count;
        for (int i = 0; i < n; i++) {
            long key = keys[i];
            BlockRecord b = blocks.get(key);
            int kind = kinds[i];
            drainedKinds[i] = kind;
            drainedInfo[i] = infos[i];
            if (kind == TARGET_OWN) {
                drainedState[i] = priors[i];
                drainedSent[i] = -1;
            } else if (kind == BlockSync.TARGET_CLICK) {
                drainedState[i] = b == null ? CLICK_UNKNOWN : clickState(b, times[i]);
                drainedSent[i] = b == null ? -1 : clickSent(b);
            } else {
                drainedState[i] = b == null ? CLICK_UNKNOWN : digState(b, times[i], priors[i]);
                drainedSent[i] = -1;
            }
            drainedKeys[i] = key;
        }
        count = 0;
        return n;
    }

    /** Main thread, without the lock. See {@link BlockSync#drainClickTargets}. */
    void judge(int n, BlockSync.WorldStates world, BlockSync.MainThreadChanges changes, GhostBlocks ghosts,
            BlockSync.ClickJudge judge) {
        for (int i = 0; i < n; i++) {
            long key = drainedKeys[i];
            int x = BlockKeys.x(key);
            int y = BlockKeys.y(key);
            int z = BlockKeys.z(key);
            long known = drainedState[i];
            if (known == CLICK_UNKNOWN || ghosts.ghost(x, y, z) || changes.changed(x, y, z)) {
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
            // A placement into the clicked block (known >= 0 for a click) is itself such a change.
            if ((known == CLICK_WORLD || drainedKinds[i] != BlockSync.TARGET_CLICK) && changes.unsent(x, y, z)) {
                continue;
            }
            if (drainedKinds[i] != BlockSync.TARGET_CLICK) {
                // The world must still hold the block the dig found: the server changed nothing there since.
                int now = world.state(x, y, z);
                if (now >= 0 && now >>> 4 == (int) known >>> 4) {
                    judge.dug(x, y, z, (int) known, drainedKinds[i] == BlockSync.TARGET_DIG_FINISH);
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

    /**
     * The state the client held at the click at {@code nanos} on a block whose record {@code b} started with that
     * click: the state the server's placement replaced (0 or more), {@link #CLICK_WORLD} (the state sent since, if
     * any, is {@link #clickSent}) or {@link #CLICK_UNKNOWN}.
     */
    private static long clickState(BlockRecord b, long nanos) {
        long flags = b.flags;
        if (b.start != nanos || (flags & (CLICK_ONLY | PLACE_ONLY)) == 0 || (flags & SENT_MIXED) != 0) {
            return CLICK_UNKNOWN;
        }
        if ((flags & PLACED) != 0) {
            // The server placed into the clicked block (it was replaceable): the client held what it replaced. Only
            // if no later click marked the block (its placement could be the one confirmed).
            return b.lastClick == nanos && b.priorState >= 0 ? b.priorState : CLICK_UNKNOWN;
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
    private static long digState(BlockRecord b, long nanos, int prior) {
        long flags = b.flags;
        if (prior < 0 || b.start != nanos || b.firstDig != nanos || (flags & DIG_ONLY) == 0
                || (flags & (SENT_MIXED | SENT_MOVING | CLICKED)) != 0) {
            return CLICK_UNKNOWN;
        }
        boolean air = (flags & SENT_AIR) != 0;
        boolean solid = (flags & SENT_SOLID) != 0;
        if (prior == 0 ? solid : air || solid && b.sentState != prior) {
            return CLICK_UNKNOWN;
        }
        return prior;
    }

    /** The one state sent for the block since its record started, -1 if none. */
    private static int clickSent(BlockRecord b) {
        long flags = b.flags;
        return (flags & SENT_SOLID) != 0 ? b.sentState : (flags & SENT_AIR) != 0 ? 0 : -1;
    }
}
