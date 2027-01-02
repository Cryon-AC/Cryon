package com.rajozost.anticheat.core.blocks;

/**
 * What the 1.8.9 client sets where it clicks with an item whose block has a shape of its own ({@code Block.onBlockPlaced}),
 * or with one that is no block itself ({@code ItemReed}, {@code ItemSeeds} and the like). Data that gives the block no other
 * shape is left out ({@link #shape}). Whether the block has what it needs to stand on is not asked: a block that may have
 * been placed may have been refused as well.
 */
final class ShapedItems {

    /** Stairs' data by the look's quarter turn: south, west, north, east. */
    private static final int[] STAIRS_DATA = {2, 1, 3, 0};
    /** Cocoa's data by the side of the log it hangs on: it faces the log. */
    private static final int[] COCOA_DATA = {-1, -1, 0, 2, 3, 1};

    private static final int FLINT_AND_STEEL = 259;
    private static final int DYE = 351;
    private static final int COCOA_BEANS = 3;
    private static final int COCOA = 127;

    private ShapedItems() {
    }

    /**
     * The state the item sets, or {@link OwnClicks#NOTHING}: also for a block that is no item, and for an item that leaves
     * it all to the server (a sign, a hoe, a minecart). {@code quarter}: where the client looks, south 0, west, north, east;
     * {@code upper}: it clicked the upper half of a side, or from below.
     */
    static int placed(int item, int data, int face, boolean upper, int quarter) {
        switch (item) {
            case 44: case 126: case 182: // slabs: the kind tells whether two become one
                return item << 4 | data & 7 | (upper ? 8 : 0);
            case 53: case 67: case 108: case 109: case 114: case 128: case 134: case 135: case 136: case 156: case 163:
            case 164: case 180:
                return item << 4 | STAIRS_DATA[quarter] | (upper ? 4 : 0);
            case 107: case 183: case 184: case 185: case 186: case 187: // gates
                return item << 4 | quarter;
            case 145: // an anvil lies across the look
                return item << 4 | quarter + 1 & 3;
            case 96: case 167:
                return face < 2 ? OwnClicks.NOTHING : item << 4 | face - 2 | (upper ? 8 : 0);
            case 29: case 33: // pistons, drawn in
            case 54: case 81: case 85: case 101: case 102: case 111: case 113: case 116: case 120: case 122: case 139:
            case 146: case 151: case 154: case 160: case 171: case 188: case 189: case 190: case 191: case 192:
                return item << 4;
            case DYE:
                return data != COCOA_BEANS || face < 2 ? OwnClicks.NOTHING : COCOA << 4 | COCOA_DATA[face];
            default:
                int block = face == 1 ? crop(item) : 0;
                block = block == 0 ? block(item) : block;
                return block == 0 ? OwnClicks.NOTHING : block << 4;
        }
    }

    /** {@code ItemSeeds}, {@code ItemSeedFood}: what grows from it on top of the clicked block, or 0. */
    private static int crop(int item) {
        switch (item) {
            case 295:
                return 59;
            case 361:
                return 104;
            case 362:
                return 105;
            case 372:
                return 115;
            case 391:
                return 141;
            case 392:
                return 142;
            default:
                return 0;
        }
    }

    /** The block of an item that is not one itself ({@code ItemReed}, {@code ItemRedstone}, flint and steel), or 0. */
    private static int block(int item) {
        switch (item) {
            case FLINT_AND_STEEL:
                return 51;
            case 287:
                return 132;
            case 331:
                return 55;
            case 338:
                return 83;
            case 354:
                return 92;
            case 356:
                return 93;
            case 379:
                return 117;
            case 380:
                return 118;
            case 390:
                return 140;
            case 404:
                return 149;
            default:
                return 0;
        }
    }

    /** Whether the item goes into air only, beside the clicked block ({@code World.isAirBlock}). */
    static boolean intoAir(int item) {
        return item == FLINT_AND_STEEL || item == DYE || crop(item) != 0;
    }

    /** The state without the data that does not change how the block stands in the way of a 1.8 client. */
    static int shape(int state) {
        int id = state >>> 4;
        switch (id) {
            case 44: case 126: case 182:
                return state & ~7;
            case 107: case 183: case 184: case 185: case 186: case 187:
                return id << 4 | ((state & 4) != 0 ? 4 : state & 1);
            case 145:
                return state & ~14;
            case 120:
                return state & ~11;
            case 54: case 81: case 85: case 93: case 94: case 101: case 102: case 111: case 113: case 116: case 117:
            case 118: case 122: case 139: case 140: case 146: case 149: case 150: case 151: case 154: case 160: case 171:
            case 178: case 188: case 189: case 190: case 191: case 192:
                return state & ~15;
            default:
                return state;
        }
    }
}
