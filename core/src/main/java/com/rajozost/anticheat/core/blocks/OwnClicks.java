package com.rajozost.anticheat.core.blocks;

import com.rajozost.anticheat.core.check.wall.ClickEffects;
import com.rajozost.anticheat.core.movement.BlockHardness;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;

/**
 * What a 1.8 client does to its own blocks before the server answers: a dig, a click that opens a door, an item placed.
 * An action is one of these on one cell; whether it took place is only known afterwards, so a cell may be as before too.
 */
final class OwnClicks {

    /** A finished dig: air. */
    static final int GONE = 1;
    /** A started dig: air if the block breaks at once, for its hardness or (state 1) the client's tool or mode. */
    static final int START = 2;
    /** The item goes into the clicked cell, or the next one ({@link #NEXT}), if there is room. */
    static final int PLACE = 3;
    static final int NEXT = 4;
    /** The click opens or eats the block, or the lower half of the door clicked right above it ({@link #ABOVE}). */
    static final int TOGGLE = 5;
    static final int ABOVE = 6;
    /** Anything ({@link PlayerBlocks#touched}). */
    static final int UNSURE = 7;

    /** {@link #placed}: the item sets nothing here. */
    static final int NOTHING = -3;

    private static final int SLAB = 44;
    private static final int DOUBLE_SLAB = 43;
    private static final int STAIRS = 53;
    private static final int LADDER = 65;
    static final int SNOW = 78;
    private static final int TRAPDOOR = 96;
    /** Stairs' data by the look's quarter turn: south, west, north, east. */
    private static final int[] STAIRS_DATA = {2, 1, 3, 0};
    private static final int[] LADDER_SIDES = {2, 5, 3, 4};

    private OwnClicks() {
    }

    /** Whether a cell next to the clicked one holds a full cube: 1 yes, 0 no, -1 not known. */
    interface Solid {
        int solid(int x, int y, int z);
    }

    /** Adds to {@code out} what action {@code kind} may leave of {@code state}; {@code arg}: the state placed. */
    static void apply(int kind, int face, int arg, int state, StateSet out) {
        if (kind == GONE) {
            out.add(0);
            return;
        }
        out.add(state);
        if (state == BlockStates.UNKNOWN) {
            return;
        }
        switch (kind) {
            case START:
                if (arg == 1 || state != 0 && BlockHardness.mayBreakAtStart(state >>> 4, -1)) {
                    out.add(0);
                }
                return;
            case UNSURE:
                out.add(BlockStates.UNKNOWN);
                return;
            case TOGGLE:
            case ABOVE:
                activate(state, kind == TOGGLE, out);
                return;
            default:
                place(kind, face, arg, state, out);
        }
    }

    private static void activate(int state, boolean here, StateSet out) {
        if (state == 0) {
            return;
        }
        int effect = ClickEffects.activation(state, here, !here);
        if (effect == ClickEffects.TOGGLES) {
            out.add(ClickEffects.toggled(state));
        } else if (effect == ClickEffects.EATS) {
            out.add(ClickEffects.eaten(state));
        } else if (effect == ClickEffects.OTHER) {
            out.add(BlockStates.UNKNOWN);
        }
    }

    private static void place(int kind, int face, int placed, int state, StateSet out) {
        int id = state >>> 4;
        boolean room = ClickEffects.replaceable(id);
        int item = placed >>> 4;
        if (placed != BlockStates.UNKNOWN && item == SNOW && id == SNOW) {
            if ((state & 7) < 7) {
                out.add(state + 1);
            }
        } else if (placed != BlockStates.UNKNOWN && item == SLAB && id == SLAB && (state & 7) == (placed & 7)
                && (kind == NEXT || face == 1 && (state & 8) == 0 || face == 0 && (state & 8) != 0)) {
            out.add(DOUBLE_SLAB << 4 | state & 7);
        } else if (room) {
            out.add(placed);
        }
    }

    /**
     * The state {@code ItemBlock} sets at the cell, {@link BlockStates#UNKNOWN} for an item whose block is not worked out
     * here, or {@link #NOTHING}. {@code data}: the item's damage; {@code hitY}: where on the block's side it was clicked.
     */
    static int placed(int item, int data, int face, float hitY, float yaw, int x, int y, int z, Solid around) {
        boolean upper = face == 0 || face != 1 && hitY > 0.5F;
        switch (item) {
            case SLAB:
                return SLAB << 4 | data & 7 | (upper ? 8 : 0);
            case STAIRS:
                return STAIRS << 4 | STAIRS_DATA[(int) Math.floor(yaw * 4.0F / 360.0F + 0.5D) & 3] | (upper ? 4 : 0);
            case TRAPDOOR:
                return face < 2 ? NOTHING : TRAPDOOR << 4 | face - 2 | (hitY > 0.5F ? 8 : 0);
            case LADDER:
                return ladder(face, x, y, z, around);
            case SNOW:
                return SNOW << 4;
            default:
                if (ClickEffects.inert(item)) {
                    return NOTHING;
                }
                // A block item whose data does not shape it. The rest hangs on the look or the blocks around it.
                return item > 0 && item < 256 && (ClickEffects.simplePlace(item) || !BlockShapes.dataMatters(item))
                        ? item << 4 | data & 15 : BlockStates.UNKNOWN;
        }
    }

    /** {@code BlockLadder.onBlockPlaced}: on the clicked side if that is a wall, else on the first wall around it. */
    private static int ladder(int face, int x, int y, int z, Solid around) {
        for (int i = face < 2 ? 0 : -1; i < 4; i++) {
            int side = i < 0 ? face : LADDER_SIDES[i];
            int solid = around.solid(x + (side == 4 ? 1 : side == 5 ? -1 : 0), y,
                    z + (side == 2 ? 1 : side == 3 ? -1 : 0));
            if (solid != 0) {
                return solid < 0 ? BlockStates.UNKNOWN : LADDER << 4 | side;
            }
        }
        return NOTHING;
    }
}
