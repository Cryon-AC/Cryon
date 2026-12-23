package com.rajozost.anticheat.core;

/** The 1.8 items whose use depends on more than the item: food on the hunger, the bow on an arrow. */
public final class UsableItems {

    private static final int BOW = 261;
    private static final int GOLDEN_APPLE = 322;
    /** {@code ItemFood} and its subclasses, by id. */
    private static final boolean[] FOOD = new boolean[512];

    static {
        for (int id : new int[] {260, 282, 297, 319, 320, GOLDEN_APPLE, 349, 350, 357, 360, 363, 364, 365, 366, 367,
            375, 391, 392, 393, 394, 396, 400, 411, 412, 413, 423, 424}) {
            FOOD[id] = true;
        }
    }

    private UsableItems() {
    }

    /** Food a full player cannot eat ({@code EntityPlayer.canEat}; a golden apple always can be). */
    public static boolean needsHunger(int id) {
        return id != GOLDEN_APPLE && id >= 0 && id < FOOD.length && FOOD[id];
    }

    /** An item the client may use although the server finds it cannot: its hunger or its arrows are not the server's. */
    public static boolean dependsOnClient(int id) {
        return id == BOW || needsHunger(id);
    }
}
