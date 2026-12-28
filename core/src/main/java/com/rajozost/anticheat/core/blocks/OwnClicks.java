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
    /** As {@link #NEXT}, for a snow layer that goes on behind that cell. */
    static final int BEHIND = 8;

    /** {@link #placed}: the item sets nothing here. */
    static final int NOTHING = -3;

    /** Set by the server alone ({@code ItemBed.onItemUse}: the client returns at once). */
    private static final int BED = 355;
    private static final int TALL_PLANT = 175;
    private static final int UPPER = 8;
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

    /** What {@link Around} asks of a cell, or the id of a block. */
    static final int CUBE = -1;
    static final int ROOM = -2;

    /** Whether a cell near the clicked one holds a full cube, has room for a block, or holds that block. */
    interface Around {
        /** 1 yes, 0 no, -1 not known. */
        int is(int what, int x, int y, int z);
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
            if ((state & 7) < 7 && kind != BEHIND) {
                out.add(state + 1);
            }
            // ItemBlock takes over from a full one (clicked on its top, or next to the clicked block): any snow is room.
            if (kind == BEHIND || kind == NEXT && (face == 1 || (state & 7) == 7)) {
                out.add(placed);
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
    static int placed(int item, int data, int face, float hitY, float yaw, int x, int y, int z, Around around) {
        boolean upper = face == 0 || face != 1 && hitY > 0.5F;
        switch (item) {
            case SLAB:
                return SLAB << 4 | data & 7 | (upper ? 8 : 0);
            case STAIRS:
                return STAIRS << 4 | STAIRS_DATA[quarter(yaw)] | (upper ? 4 : 0);
            case TRAPDOOR:
                return face < 2 ? NOTHING : TRAPDOOR << 4 | face - 2 | (hitY > 0.5F ? 8 : 0);
            case LADDER:
                return ladder(face, x, y, z, around);
            case SNOW:
                return SNOW << 4;
            case BED:
                return NOTHING;
            default:
                int door = door(item);
                if (door != 0) {
                    return face != 1 ? NOTHING : door << 4 | quarter(yaw) + 1 & 3;
                }
                if (ClickEffects.inert(item)) {
                    return NOTHING;
                }
                // A block item whose data does not shape it. The rest hangs on the look or the blocks around it.
                return item > 0 && item < 256 && (ClickEffects.simplePlace(item) || !BlockShapes.dataMatters(item))
                        ? item << 4 | data & 15 : BlockStates.UNKNOWN;
        }
    }

    /** {@code EnumFacing.fromAngle}: south, west, north, east. */
    private static int quarter(float yaw) {
        return (int) Math.floor(yaw * 4.0F / 360.0F + 0.5D) & 3;
    }

    /** The block of a door item, or 0. */
    private static int door(int item) {
        return item == 324 ? 64 : item == 330 ? 71 : item >= 427 && item <= 431 ? item - 427 + 193 : 0;
    }

    /**
     * What an item two blocks high ({@link ClickEffects#twoHigh}) sets above its lower half {@code lower} at the cell
     * ({@code BlockDoublePlant.onBlockPlacedBy}, {@code ItemDoor.placeDoor}), {@link BlockStates#UNKNOWN} if it hangs on
     * blocks not known.
     */
    static int above(int lower, int x, int y, int z, Around around) {
        int id = lower >>> 4;
        if (lower == BlockStates.UNKNOWN || id == TALL_PLANT) {
            return lower == BlockStates.UNKNOWN ? lower : TALL_PLANT << 4 | UPPER;
        }
        // The door looks along the quarter turn before its data's; right of that is the way of its data.
        int way = lower & 3;
        int dx = way == 1 ? -1 : way == 3 ? 1 : 0;
        int dz = way == 0 ? 1 : way == 2 ? -1 : 0;
        int right = 0;
        boolean leftDoor = false;
        boolean rightDoor = false;
        for (int i = 0; i < 4; i++) {
            int side = i < 2 ? 1 : -1;
            int cube = around.is(CUBE, x + side * dx, y + (i & 1), z + side * dz);
            int door = around.is(id, x + side * dx, y + (i & 1), z + side * dz);
            if (cube < 0 || door < 0) {
                return BlockStates.UNKNOWN;
            }
            right += side * cube;
            rightDoor |= side > 0 && door == 1;
            leftDoor |= side < 0 && door == 1;
        }
        return id << 4 | UPPER | (leftDoor && !rightDoor || right > 0 ? 1 : 0);
    }

    /** {@code BlockLadder.onBlockPlaced}: on the clicked side if that is a wall, else on the first wall around it. */
    private static int ladder(int face, int x, int y, int z, Around around) {
        for (int i = face < 2 ? 0 : -1; i < 4; i++) {
            int side = i < 0 ? face : LADDER_SIDES[i];
            int solid = around.is(CUBE, x + (side == 4 ? 1 : side == 5 ? -1 : 0), y,
                    z + (side == 2 ? 1 : side == 3 ? -1 : 0));
            if (solid != 0) {
                return solid < 0 ? BlockStates.UNKNOWN : LADDER << 4 | side;
            }
        }
        return NOTHING;
    }
}
