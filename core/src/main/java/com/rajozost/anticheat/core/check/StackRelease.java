package com.rajozost.anticheat.core.check;

/**
 * Whether the release of a shift double-click may come: vanilla then shift-clicks every stack of one item in one frame
 * ({@code GuiContainer.mouseReleased}). It takes two presses on one slot. With an empty cursor both of them shift-click
 * that slot; with a stack on the cursor they send nothing, but that stack was picked up with a click before. Many slots at
 * once with neither before them are no hand's.
 *
 * <p>Network thread only, no allocation.
 */
public final class StackRelease {

    private static final int MODE_SHIFT = 1;
    private static final int NO_SLOT = Integer.MIN_VALUE;

    /** A click that may have left a stack on the cursor, since the client closed its last window. */
    private boolean cursor;
    private int lastSlot = NO_SLOT;
    /** The last two shift-clicks before this were on one slot. */
    private boolean pressedTwice;
    /** Another slot followed the two: the release, if it was one. */
    private boolean used;

    /** Every {@code C0E}, before {@link #possible} is asked about it. */
    public void click(int slot, int mode) {
        if (mode != MODE_SHIFT) {
            cursor = true;
            return;
        }
        if (slot == lastSlot) {
            pressedTwice = true;
            used = false;
        } else if (pressedTwice) {
            used = true;
        }
        lastSlot = slot;
    }

    /** The shift-clicks of this tick may be a release. */
    public boolean possible() {
        return cursor || pressedTwice;
    }

    /** The tick is over: a release came in one. */
    public void endTick() {
        if (used) {
            pressedTwice = false;
            used = false;
        }
    }

    /** The client closed its window, and the cursor's stack went with it. */
    public void close() {
        cursor = false;
        pressedTwice = false;
        used = false;
        lastSlot = NO_SLOT;
    }
}
