package com.rajozost.anticheat.core.blocks;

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
    /** An item used in the air sets its block, if the one there makes way for a liquid. */
    static final int POUR = 7;
    /** As {@link #NEXT}, for a snow layer that goes on behind that cell. */
    static final int BEHIND = 8;
    /** An empty bucket takes a liquid's source. */
    static final int SCOOP = 9;
    /** The item goes into the next cell if that is air ({@link ShapedItems#intoAir}). */
    static final int INTO_AIR = 10;

    /** {@link #placed}: the item sets nothing. */
    static final int NOTHING = -3;

    /** Set by the server alone ({@code ItemBed.onItemUse}: the client returns at once). */
    private static final int BED = 355;
    private static final int TNT = 46;
    private static final int FLINT_AND_STEEL = 259;
    private static final int FIRE_CHARGE = 385;
    private static final int TALL_PLANT = 175;
    private static final int UPPER = 8;
    private static final int LADDER = 65;
    static final int SNOW = 78;
    private static final int ANVIL = 145;
    private static final int[] LADDER_SIDES = {2, 5, 3, 4};

    /** {@code Material.isSolid} is false: asked in vanilla 1.8.8 for every block. */
    private static final boolean[] WASHED_AWAY = new boolean[4096];

    static {
        for (int id : new int[] {0, 6, 8, 9, 10, 11, 27, 28, 31, 32, 37, 38, 39, 40, 50, 51, 55, 59, 65, 66, 69, 75, 76, 77,
                78, 83, 90, 93, 94, 104, 105, 106, 111, 115, 119, 127, 131, 132, 140, 141, 142, 143, 144, 149, 150, 157,
                171, 175}) {
            WASHED_AWAY[id] = true;
        }
    }

    private OwnClicks() {
    }

    private static boolean source(int state) {
        int id = state >>> 4;
        return id >= 8 && id <= 11 && (state & 15) == 0;
    }

    /** Whether a cell with this block is {@code what} {@link Around} is asked for. */
    static boolean matches(int what, int state) {
        int id = state >>> 4;
        switch (what) {
            case CUBE:
                return BlockShapes.normalCube(id);
            case ROOM:
                return ClickEffects.replaceable(id);
            case SOURCE:
                return source(state);
            case WASHED:
                return WASHED_AWAY[id];
            case HIT:
                return id != 0 && (id < 8 || id > 11) && id != 51;
            case WHOLE:
                return BlockShapes.normalCube(id) && BlockShapes.known(id) && id != END_PORTAL_FRAME;
            default:
                return id == what;
        }
    }

    /** What {@link Around} asks of a cell, or the id of a block. */
    static final int CUBE = -1;
    static final int ROOM = -2;
    /** The source of a liquid. */
    static final int SOURCE = -3;
    /** A block a poured liquid replaces: air, or one of a material that is not solid. */
    static final int WASHED = -4;
    /** A block a look can end on, liquids aside. */
    static final int HIT = -5;
    /** A block no look gets past: a full cube, but not the end portal frame, which is a normal one 13/16 high. */
    static final int WHOLE = -6;
    private static final int END_PORTAL_FRAME = 120;

    /** Whether a cell near the clicked one holds a full cube, has room for a block, or holds that block. */
    interface Around {
        /** 1 yes, 0 no, -1 not known. */
        int is(int what, int x, int y, int z);
    }

    /**
     * Adds to {@code out} what action {@code kind} may leave of {@code state}; {@code arg}: the state placed or two, for
     * {@link #TOGGLE} the item in hand (-1 not known).
     */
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
            case INTO_AIR:
                if (state == 0) {
                    out.add(arg);
                }
                return;
            case POUR:
                if (WASHED_AWAY[state >>> 4]) {
                    out.add(arg);
                }
                return;
            case SCOOP:
                if (source(state)) {
                    out.add(0);
                }
                return;
            case TOGGLE:
            case ABOVE:
                if (kind == TOGGLE && state >>> 4 == TNT && (arg < 0 || arg == FLINT_AND_STEEL || arg == FIRE_CHARGE)) {
                    // BlockTNT.onBlockActivated: a lit one is gone on the client at once.
                    out.add(0);
                }
                activate(state, kind == TOGGLE, out);
                return;
            default:
                if (BlockStates.twoStates(arg)) {
                    place(kind, face, BlockStates.first(arg), state, out);
                    place(kind, face, BlockStates.second(arg), state, out);
                } else {
                    place(kind, face, arg, state, out);
                }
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
        } else if (placed != BlockStates.UNKNOWN && slab(item) && id == item && (state & 7) == (placed & 7)
                && (kind == NEXT || face == 1 && (state & 8) == 0 || face == 0 && (state & 8) != 0)) {
            // Each kind's double slab is the id before it.
            out.add(id - 1 << 4 | state & 7);
        } else if (room || item == ANVIL && kind == NEXT && circuit(id)) {
            out.add(placed);
        }
    }

    private static boolean slab(int id) {
        return id == 44 || id == 126 || id == 182;
    }

    /** {@code Material.circuits}: an anvil goes where one of these is ({@code World.canBlockBePlaced}). */
    private static boolean circuit(int id) {
        switch (id) {
            case 27: case 28: case 50: case 55: case 65: case 66: case 69: case 75: case 76: case 77: case 93: case 94:
            case 131: case 132: case 140: case 143: case 144: case 149: case 150: case 157:
                return true;
            default:
                return false;
        }
    }

    /**
     * The state the item sets at the cell, or two ({@link BlockStates#either}), {@link BlockStates#UNKNOWN} for an item not
     * known or a block that hangs on ones not known, or {@link #NOTHING}. {@code data}: the item's damage; {@code hitY}:
     * where on the block's side it was clicked.
     */
    static int placed(int item, int data, int face, float hitY, float yaw, int x, int y, int z, Around around) {
        switch (item) {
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
                if (item < 0) {
                    return BlockStates.UNKNOWN;
                }
                if (ClickEffects.inert(item)) {
                    return NOTHING;
                }
                // A block item whose data does not shape it.
                if (ClickEffects.simplePlace(item) || BlockShapes.known(item) && !BlockShapes.dataMatters(item)) {
                    return item << 4 | data & 15;
                }
                // The client tells sixteenths, cut off, and goes by the height itself: one told as half is above half, or
                // just half, which is the lower part.
                int set = ShapedItems.placed(item, data, face, face == 0 || face != 1 && hitY >= 0.5F, quarter(yaw));
                return face < 2 || hitY != 0.5F ? set
                        : BlockStates.either(set, ShapedItems.placed(item, data, face, false, quarter(yaw)));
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
