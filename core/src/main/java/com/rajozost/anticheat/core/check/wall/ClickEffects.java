package com.rajozost.anticheat.core.check.wall;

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

    /** True if right-clicking block {@code blockId} may change its collision on the client (door, cake, ...). */
    public static boolean activatable(int blockId) {
        return blockId < 0 || blockId >= ACTIVATABLE.length || ACTIVATABLE[blockId];
    }
}
