package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.version.TickGrid;

/**
 * The way from slot to slot of a chest (ChestStealerD) or the own inventory (RefillC). A hand needs longer the farther the next slot is (Fitts' law:
 * {@code log2(distance / width + 1)} bits, at some bits a second); a stealer waits as long for the far corner as for the
 * slot beside. One {@link Evidence} of four kinds, all but the last of shift-clicks on one slot after another:
 *
 * <ul>
 *   <li><b>Speed</b>: slots over {@value #FAR} apart at {@value #FAST_BITS} bits a second and more, the click included.
 *       Only where the mouse turns back at the slot it leaves: a sweep along a row does not stop there.</li>
 *   <li><b>Rhythm</b>: a far slot as soon as the near one before or after it, within a tick, at {@value #BRISK_BITS} bits
 *       a second and more. Slower than that a hand has time to spare and may keep a beat.</li>
 *   <li><b>Jump</b>: a way counted for speed at {@value #JUMP_BITS} bits a second and more.</li>
 *   <li><b>At once</b>: two slots over {@value #ACROSS} apart in one tick, by any click.</li>
 * </ul>
 *
 * <p>Clicks on empty slots and several slots in one tick speak for a hand ({@link #SWEEP}). On a 1.8 server
 * clients from 1.17 on do not say what they clicked on and are only judged by two slots at once.
 *
 * <p>Network thread only, no allocation unless it reports. See {@code docs/checks/cheststealer.md}.
 */
public final class SlotPace implements TickGrid.Ticks {

    private static final int COLUMNS = 9;
    private static final int MODE_SHIFT = 1;
    private static final int MODE_CLONE = 3;
    private static final int MODE_DROP = 4;
    /** Stands for the item of a stack thrown out: the packet does not name it. */
    private static final int THROWN = -9;
    private static final int SPEED = 0;
    private static final int RHYTHM = 1;
    private static final int JUMP = 2;
    private static final int AT_ONCE = 3;
    private static final long TICK_NANOS = 50_000_000L;
    private static final double TICKS_A_SECOND = 20.0D;

    /** Slots apart from which a fast click is at least 4 ticks: less says little in whole ticks. */
    private static final double FAR = 4.3D;
    private static final double FAST_BITS = 12.0D;
    /** Share of far slots reached that fast: more than any hand's, and a stealer's. */
    private static final double HAND_FAST = 0.40D;
    private static final double MODULE_FAST = 0.90D;
    /** Twice as fast as the fastest hand, and what share of far slots a hand and a quick module reach so. */
    private static final double JUMP_BITS = 24.0D;
    private static final double HAND_JUMPS = 0.05D;
    private static final double MODULE_JUMPS = 0.50D;
    private static final double JUMPED = Math.log(MODULE_JUMPS / HAND_JUMPS);
    private static final double NOT_JUMPED = Math.log((1D - MODULE_JUMPS) / (1D - HAND_JUMPS));
    /** Slots apart no mouse crosses between two clicks in one tick, not even in a flick over the window. */
    private static final double ACROSS = 6.5D;
    /** Two of those in one tick: a hand's own share of that is 0, a frame that hung unseen may show it. */
    private static final double TWO_AT_ONCE = Math.log(0.50D / 0.01D);
    /** A frame that hung longer than this before a click may have read two presses at once. */
    private static final long HUNG_NANOS = 85_000_000L;
    private static final double FAST = Math.log(MODULE_FAST / HAND_FAST);
    private static final double SLOW = Math.log((1D - MODULE_FAST) / (1D - HAND_FAST));

    /** Bits the far way is harder than the near one beside it. */
    private static final double HARDER = 1.0D;
    private static final double BRISK_BITS = 10.5D;
    private static final double HAND_SAME = 0.45D;
    private static final double MODULE_SAME = 0.95D;
    private static final double SAME = Math.log(MODULE_SAME / HAND_SAME);
    private static final double LONGER = Math.log((1D - MODULE_SAME) / (1D - HAND_SAME));
    /**
     * A click on an empty slot, or two slots in one tick: a mouse that sweeps over the slots with quick clicks (or a mod
     * that takes what it passes) goes any way at any speed. A slow stealer does neither: once in 50 clicks at most.
     */
    private static final double SWEEP = Math.log(0.02D);
    /** A way of more ticks is no way: the player read the slots. */
    private static final int LONGEST = 20;

    /** {@code log2(distance + 1)} by columns and rows apart. */
    private static final double[][] BITS = new double[COLUMNS][6];

    static {
        for (int x = 0; x < COLUMNS; x++) {
            for (int y = 0; y < 6; y++) {
                BITS[x][y] = Math.log(Math.hypot(x, y) + 1D) / Math.log(2D);
            }
        }
    }

    private static final double ACROSS_BITS = Math.log(ACROSS + 1D) / Math.log(2D);
    private static final double FAR_BITS = Math.log(FAR + 1D) / Math.log(2D);

    /** Stacks thrown out with the drop key count too: it does nothing over an empty slot, so a sweep does not show. */
    private final boolean drops;

    private final TickGrid grid = new TickGrid(this);
    private final Evidence evidence = new Evidence(4);

    private final StackRelease release = new StackRelease();
    /** The slot any click was on last (-1: none), and its tick. */
    private int hand = -1;
    private long handTick;

    /** The window judged, its first slot and how many; -1 for none. */
    private int window = -1;
    private int firstSlot;
    private int slots;
    /** The slot clicked last (-1: none to go by), its item, tick and time. */
    private int slot = -1;
    private int item;
    private long clickTick;
    private long clickNanos;
    /** The way to {@link #slot}: columns, rows and ticks; 0 ticks for none. */
    private int columns;
    private int rows;
    private int ticks;
    /** The last way to another row, in rows. */
    private int lastRow;
    /** The way to {@link #slot} was between two stacks of one item. */
    private boolean sameItem;

    private long judged;
    private int fast;
    private int fastOf;
    private int jumps;
    private int atOnce;
    private int same;
    private int sameOf;

    public SlotPace() {
        this(false);
    }

    public SlotPace(boolean drops) {
        this.drops = drops;
    }

    /** {@code windowId} opens; judged are {@code count} slots from {@code first} on, {@value #COLUMNS} a row; 0 for none. */
    public void open(int windowId, int first, int count) {
        window = count > 0 && count <= 6 * COLUMNS ? windowId : -1;
        firstSlot = first;
        slots = count;
        slot = -1;
        hand = -1;
    }

    public void close() {
        window = -1;
        slot = -1;
        hand = -1;
        release.close();
    }

    /** @return {@link Evidence#settle()} */
    public int click(PlayerContext player, int windowId, int windowSlot, int mode, int stack, long nanos) {
        if (windowId != window) {
            return 0;
        }
        grid.arrive(player, nanos);
        release.click(windowSlot, mode);
        int clicked = windowSlot - firstSlot;
        jump(clicked >= 0 && clicked < slots && mode <= MODE_DROP && mode != MODE_CLONE ? clicked : -1, mode, nanos);
        boolean thrown = drops && mode == MODE_DROP;
        if (mode != MODE_SHIFT && !thrown || clicked < 0 || clicked >= slots || stack == PlayerContext.NO_ITEM) {
            slot = -1;
            return evidence.settle();
        }
        long tick = grid.open();
        boolean empty = stack < 0 && !thrown;
        if (empty || slot >= 0 && clicked != slot && tick == clickTick) {
            slot = -1;
            evidence.add(SPEED, SWEEP);
            evidence.add(RHYTHM, SWEEP);
            evidence.add(JUMP, SWEEP);
            if (empty) {
                evidence.add(AT_ONCE, SWEEP);
            }
            return evidence.settle();
        }
        int result = 0;
        if (slot < 0) {
            ticks = 0;
            sameItem = false;
        } else if (clicked != slot) {
            // After a frame that froze the ticks come late: then the clock counts.
            int took = (int) Math.min(LONGEST + 1L, Math.max(tick - clickTick, (nanos - clickNanos) / TICK_NANOS));
            result = way(clicked, thrown ? THROWN : stack, took);
        }
        slot = clicked;
        item = thrown ? THROWN : stack;
        clickTick = tick;
        clickNanos = nanos;
        return result;
    }

    /**
     * Two far slots in one tick, by any click: no mouse does that, unless a frame hung before it or a shift double-click's
     * release took them.
     */
    private void jump(int to, int mode, long nanos) {
        long tick = grid.open();
        long last = grid.last();
        if (hand >= 0 && to >= 0 && tick == handTick && !(mode == MODE_SHIFT && release.possible())
                && bits(to % COLUMNS - hand % COLUMNS, to / COLUMNS - hand / COLUMNS) >= ACROSS_BITS
                && last > 0L && grid.single(last) && nanos - grid.arrived(last) <= HUNG_NANOS) {
            evidence.add(AT_ONCE, TWO_AT_ONCE);
            atOnce++;
        }
        hand = to;
        handTick = tick;
    }

    private void jumped(boolean yes) {
        jumps += yes ? 1 : 0;
        if (!evidence.add(JUMP, yes ? JUMPED : NOT_JUMPED)) {
            jumps = 0;
        }
    }

    /** The mouse went from {@link #slot} to {@code to} in {@code took} ticks. */
    private int way(int to, int stack, int took) {
        int x = to % COLUMNS - slot % COLUMNS;
        int y = to / COLUMNS - slot / COLUMNS;
        // The release of a shift double-click takes every other stack of the item at once: one way no mouse went.
        boolean released = !sameItem && stack == item && stack != THROWN;
        sameItem = stack == item;
        if (took > LONGEST || released) {
            ticks = 0;
            return 0;
        }
        double bits = bits(x, y);
        // Quick presses of the drop key while the mouse sweeps over the rows go one way through them, or back to the first.
        boolean backARow = y * lastRow < 0 && Math.abs(y) == 1;
        lastRow = y != 0 ? y : lastRow;
        if (ticks > 0) {
            judged++;
            boolean thrown = stack == THROWN || item == THROWN;
            if (bits >= FAR_BITS && x * columns + y * rows <= 0 && !(thrown && !backARow)) {
                double speed = bits / took * TICKS_A_SECOND;
                speed(speed >= FAST_BITS);
                jumped(speed >= JUMP_BITS);
            }
            double before = bits(columns, rows);
            if (thrown) {
                // The mouse sweeps on between two presses: their beat says nothing.
                before = bits;
            } else if (bits - before >= HARDER) {
                rhythm(bits, took, ticks);
            } else if (before - bits >= HARDER) {
                rhythm(before, ticks, took);
            }
        }
        columns = x;
        rows = y;
        ticks = took;
        return evidence.settle();
    }

    private static double bits(int x, int y) {
        return BITS[Math.abs(x)][Math.abs(y)];
    }

    private void speed(boolean quick) {
        fastOf++;
        fast += quick ? 1 : 0;
        if (!evidence.add(SPEED, quick ? FAST : SLOW)) {
            fastOf = 0;
            fast = 0;
        }
    }

    private void rhythm(double farBits, int far, int near) {
        boolean longer = far > near + 1;
        if (!longer && farBits / far * TICKS_A_SECOND < BRISK_BITS) {
            return;
        }
        sameOf++;
        same += longer ? 0 : 1;
        if (!evidence.add(RHYTHM, longer ? LONGER : SAME)) {
            sameOf = 0;
            same = 0;
        }
    }

    // ---- ticks -----------------------------------------------------------------------------------------------------

    public void acked(PlayerContext player, long sequence, long nanos) {
        grid.acked(player, sequence, nanos);
    }

    public void tick(PlayerContext player, long nanos) {
        grid.tick(player, nanos);
    }

    @Override
    public void onTickClosed(PlayerContext player, boolean idle) {
        release.endTick();
        if (slot >= 0 && !grid.single(grid.last())) {
            slot = -1;
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** {@code where}: whose slots. */
    public String detail(String where) {
        if (evidence.strongest() == AT_ONCE) {
            return String.format("clicked two far slots of %s in one tick, %d times", where, atOnce);
        }
        if (evidence.strongest() == JUMP) {
            return String.format("jumped to %d far slots of %s twice as fast as a hand", jumps, where);
        }
        return evidence.strongest() == SPEED
                ? String.format("reached %d of %d far slots of %s faster than a hand", fast, fastOf, where)
                : String.format("reached %d of %d far slots of %s as fast as the one beside", same, sameOf,
                        where);
    }

    /** Ways from slot to slot that were judged. */
    public long judged() {
        return judged;
    }

    public double evidence() {
        return evidence.value();
    }
}
