package com.rajozost.anticheat.core.blocks;

/**
 * What a 1.8.9 right click on a block ({@code C08} with a face) can change in the client's own world before the server
 * answers. {@code PlayerControllerMP.onPlayerRightClick} calls {@code Block.onBlockActivated} on the clicked block,
 * then {@code ItemStack.onItemUse}; an item listed {@link #inert} has no {@code onItemUse} that sets a block on the
 * client, and only the blocks listed {@link #activatable} change their collision in {@code onBlockActivated}. The
 * server answers every block click with the clicked block and the one next to it ({@code NetHandlerPlayServer}), so a
 * click with an inert item leaves the client holding the world's state there.
 */
public final class ClickEffects {

    private static final boolean[] INERT = new boolean[2268];
    private static final boolean[] ACTIVATABLE = new boolean[256];
    private static final boolean[] SIMPLE = new boolean[256];
    private static final boolean[] HOLDS_SNOW = new boolean[256];

    static {
        int[] inert = {
                0,
                256, 257, 258, 261, 262, 263, 264, 265, 266, 267, 268, 269, 270, 271, 272, 273, 274, 275, 276, 277,
                278, 279, 280, 281, 282, 283, 284, 285, 286, 288, 289, 296, 297, 318, 319, 320, 322, 329, 332, 334,
                335, 336, 337, 339, 340, 341, 344, 345, 346, 347, 348, 349, 350, 352, 353, 357, 358, 359, 360, 363,
                364, 365, 366, 367, 368, 369, 370, 371, 373, 374, 375, 376, 377, 378, 382, 384, 386, 387, 388, 393,
                394, 395, 396, 398, 399, 400, 401, 402, 403, 405, 406, 409, 410, 411, 412, 413, 414, 415, 417, 418,
                419, 421, 423, 424,
        };
        for (int id : inert) {
            INERT[id] = true;
        }
        // Armor.
        for (int id = 298; id <= 317; id++) {
            INERT[id] = true;
        }
        // Records: the jukebox takes them on the server only.
        for (int id = 2256; id <= 2267; id++) {
            INERT[id] = true;
        }
        // Doors, trapdoors and fence gates toggle, cake is eaten, a bed is slept in, the dragon egg teleports, redstone
        // ore lights up.
        int[] activatable = {26, 64, 71, 73, 74, 92, 96, 107, 122, 167, 183, 184, 185, 186, 187, 193, 194, 195, 196,
                197};
        for (int id : activatable) {
            ACTIVATABLE[id] = true;
        }
        // Block items that place one block with a fixed collision box, whatever the player's look or the neighbours:
        // no slabs, snow, stairs, chests, fences, panes, walls, anvils or falling blocks.
        int[] simple = {1, 2, 3, 4, 5, 7, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 35, 41, 42, 45, 46, 47, 48,
                49, 56, 57, 58, 61, 79, 80, 82, 84, 86, 87, 88, 89, 91, 95, 97, 98, 99, 100, 103, 110, 112, 121, 123,
                129, 130, 133, 152, 153, 155, 158, 159, 161, 162, 165, 168, 169, 170, 172, 173, 174, 179};
        for (int id : simple) {
            SIMPLE[id] = true;
        }
        // BlockSnow.canPlaceBlockAt, asked in vanilla 1.8.8 for every block (a snow layer: holdsSnow).
        int[] holdsSnow = {1, 2, 3, 4, 5, 7, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 24, 25, 35, 41, 42, 43, 45, 46,
                47, 48, 49, 56, 57, 58, 61, 62, 73, 74, 80, 82, 84, 86, 87, 88, 89, 91, 97, 98, 99, 100, 103, 110, 112,
                121, 123, 124, 125, 129, 133, 137, 152, 153, 155, 158, 159, 161, 162, 168, 169, 170, 172, 173, 179,
                181};
        for (int id : holdsSnow) {
            HOLDS_SNOW[id] = true;
        }
    }

    private ClickEffects() {
    }

    /**
     * True if a block click holding item {@code itemId} (0 for an empty hand, -1 if not known) sets no block on the
     * client: no block item, no seeds, hoe, bucket, flint and steel, dye, spawn egg or anything else that places.
     */
    public static boolean inert(int itemId) {
        return itemId >= 0 && itemId < INERT.length && INERT[itemId];
    }

    /**
     * True if a block click holding item {@code itemId} places at most one block, next to the clicked face or into a
     * replaceable clicked block, and the client and the server shape it alike ({@code ItemBlock} of a full or fixed box
     * block).
     */
    public static boolean simplePlace(int itemId) {
        return itemId > 0 && itemId < SIMPLE.length && SIMPLE[itemId];
    }

    /**
     * True if a block click holding item {@code itemId} may also set the block above the one it places, which the
     * server does not echo: a door or a tall plant, or an item not known (-1).
     */
    public static boolean twoHigh(int itemId) {
        return itemId < 0 || itemId == 175 || itemId == 324 || itemId == 330 || itemId >= 427 && itemId <= 431;
    }

    /**
     * True if a block holding {@code blockId} before a placement left the client's movement as air would: air, tall
     * grass, dead bush, fire (no box, not climbable, no liquid).
     */
    public static boolean airLike(int blockId) {
        return blockId == 0 || blockId == 31 || blockId == 32 || blockId == 51;
    }

    /** True if a block can be placed into: the clicked block takes the placement (snow layer, grass, vine, liquid). */
    public static boolean replaceable(int blockId) {
        return blockId == 0 || blockId == 8 || blockId == 9 || blockId == 10 || blockId == 11 || blockId == 31
                || blockId == 32 || blockId == 51 || blockId == 78 || blockId == 106 || blockId == 175;
    }

    /**
     * {@code Block.isReplaceable}: a block clicked at {@code state} ({@code id << 4 | data}) takes the placement itself
     * (air, tall grass, dead bush, vine, one snow layer, double grass and fern). Not a liquid: a placement next to it
     * goes into it by its material ({@link #replaceable}).
     */
    public static boolean takesPlacement(int state) {
        int id = state >> 4;
        return state >= 0 && (id == 0 || id == 31 || id == 32 || id == 106 || id == 78 && (state & 7) == 0
                || id == 175 && ((state & 15) == 2 || (state & 15) == 3));
    }

    /** {@code BlockSnow.canPlaceBlockAt}: a snow layer stands on {@code state} (also on one of seven layers or more). */
    public static boolean holdsSnow(int state) {
        int id = state >> 4;
        return state > 0 && id < HOLDS_SNOW.length && (HOLDS_SNOW[id] || id == 78 && (state & 7) >= 6);
    }

    /** True if right-clicking block {@code blockId} may change its collision on the client (door, cake, ...). */
    public static boolean activatable(int blockId) {
        return blockId < 0 || blockId >= ACTIVATABLE.length || ACTIVATABLE[blockId];
    }

    /** {@link #activation}: the click does not change this block's collision on the client or on the server. */
    public static final int KEEPS = 0;
    /** {@link #activation}: {@code onBlockActivated} flips the block open or shut ({@link #toggled}). */
    public static final int TOGGLES = 1;
    /** {@link #activation}: cake, eaten by one slice if the player can eat ({@link #eaten}), which only it knows. */
    public static final int EATS = 2;
    /** {@link #activation}: anything else (the dragon egg the server teleports away): not known. */
    public static final int OTHER = 3;

    /**
     * What a click that runs {@code onBlockActivated} on the clicked block does to the block {@code state}
     * ({@code id << 4 | data}, not air) on a 1.8.9 client, where {@code here} says the click was on this block and
     * {@code above} that it was on the block right above it (a door's lower half follows a click on its upper half,
     * {@code BlockDoor.onBlockActivated}). Wooden doors (lower half), wooden trapdoors and fence gates flip
     * {@code OPEN} ({@link #TOGGLES}); cake loses a slice ({@link #EATS}); iron doors return false and iron trapdoors
     * true without a change, a bed returns at once on the client ({@code isRemote}), lit redstone ore keeps its full
     * cube, a door's upper half keeps its own state ({@link #KEEPS}); the dragon egg is {@link #OTHER}. A block the
     * click is not on (and no door half under it) {@link #KEEPS}.
     */
    public static int activation(int state, boolean here, boolean above) {
        int id = state >>> 4;
        int data = state & 15;
        if (isDoor(id) && id != 71 && (data & 8) == 0) {
            return here || above ? TOGGLES : KEEPS;
        }
        if (!here) {
            return KEEPS;
        }
        if (id == 96 || isGate(id)) {
            return TOGGLES;
        }
        if (id == 92) {
            return EATS;
        }
        return id == 122 ? OTHER : KEEPS;
    }

    /**
     * The state the 1.8.9 client sets when {@code onBlockActivated} flips {@code state} ({@link #TOGGLES}):
     * {@code cycleProperty(OPEN)}, meta bit 4 for a door's lower half, a trapdoor and a fence gate. A gate that opens
     * may turn to the player's facing, which keeps its axis ({@code BlockFenceGate}: only when it faces the other
     * way), so {@link #sameShape} counts it the same.
     */
    public static int toggled(int state) {
        return state ^ 4;
    }

    /**
     * The cake after one more slice ({@code BlockCake.eatCake}): {@code BITES} + 1, air after the last (6).
     */
    public static int eaten(int state) {
        return (state & 15) >= 6 ? 0 : state + 1;
    }

    /**
     * True if the 1.8.9 client collides with {@code a} and {@code b} alike: the same state, or two fence gates of one
     * kind that are both open (no box) or both shut along the same axis (the facing's other direction, the powered
     * bit).
     */
    public static boolean sameShape(int a, int b) {
        if (a == b) {
            return true;
        }
        if (a < 0 || b < 0 || a >>> 4 != b >>> 4 || !isGate(a >>> 4) || (a & 4) != (b & 4)) {
            return false;
        }
        return (a & 4) != 0 || (a & 1) == (b & 1);
    }

    static boolean isDoor(int id) {
        return id == 64 || id == 71 || id >= 193 && id <= 197;
    }

    static boolean isGate(int id) {
        return id == 107 || id >= 183 && id <= 187;
    }
}
