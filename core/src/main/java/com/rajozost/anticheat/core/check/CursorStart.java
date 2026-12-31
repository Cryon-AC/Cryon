package com.rajozost.anticheat.core.check;

/**
 * How far a slot is from where the cursor starts when a window opens: {@code MouseHelper.ungrabMouseCursor} puts it in the
 * middle of the game's window, which is the middle of every container's. A click at once on a slot there takes a finger, one
 * on a far slot a mouse that has moved. In pixels of the interface; a slot is 18 wide.
 */
public final class CursorStart {

    /** A mouse in full flight gets this far in one tick, and none farther than {@link #FAR}. */
    public static final double NEAR = 45.5D;
    public static final double FAR = 63.0D;
    /** Weight of a click between the two: five in a row are confirmed instead of three. */
    public static final double FLICK = 0.6D;

    private static final int COLUMNS = 9;
    private static final int MIDDLE_X = 88;
    private static final int FIRST_MAIN = 9;
    private static final int FIRST_HOTBAR = 36;
    private static final int LAST_HOTBAR = 44;
    /** Slots of the player's own below a chest's: three rows and the hotbar. */
    private static final int OWN_ROWS = 27;
    private static final int OWN_SLOTS = 36;

    private CursorStart() {
    }

    /** To a slot of the own inventory (176 by 166); {@link #FAR} for armour, crafting and outside. */
    public static double inventory(int slot) {
        if (slot < FIRST_MAIN || slot > LAST_HOTBAR) {
            return FAR;
        }
        return way(slot % COLUMNS, (slot >= FIRST_HOTBAR ? 150 : 74 + 18 * (slot / COLUMNS)) - 83);
    }

    /** To a slot of a chest with {@code slots} slots (176 by 114 and 18 a row), or of the player's below it. */
    public static double chest(int slots, int slot) {
        if (slots <= 0 || slot < 0 || slot >= slots + OWN_SLOTS) {
            return FAR;
        }
        int rows = slots / COLUMNS;
        int own = slot - slots;
        int y = own < 0 ? 26 + 18 * (slot / COLUMNS) : own < OWN_ROWS ? 39 + 18 * (rows + own / COLUMNS) : 97 + 18 * rows;
        return way(slot % COLUMNS, y - 57 - 9 * rows);
    }

    private static double way(int column, int down) {
        return Math.hypot(16 + 18 * column - MIDDLE_X, down);
    }
}
