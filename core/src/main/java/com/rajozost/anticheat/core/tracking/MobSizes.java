package com.rajozost.anticheat.core.tracking;

/**
 * Hitbox sizes of the 1.8.9 mobs ({@code S0F SpawnMob} type ids, {@code EntityList}) whose client-side position comes
 * only from the server's updates, interpolated like a player's ({@code EntityLivingBase.onLivingUpdate}: 3 increments;
 * the client moves no mob by its motion, {@code moveEntityWithHeading} runs only on the server). Each size is the
 * largest the type can have on a 1.8.9 client: adults ({@code EntityAgeable.setScale}, {@code EntityZombie.multiplySize}
 * only shrink children) and the wither skeleton ({@code EntitySkeleton.setSkeletonType}). A larger box is never
 * stricter than the client's, so a hit judged on it is fair whatever the mob's metadata says.
 *
 * <p>Left out (size 0, not tracked): slimes and magma cubes (size from metadata), giants, the ender dragon (parts with
 * their own ids), and mobs that move on the client by their own motion or swim/fly with client-side movement (ghast,
 * bat, squid, guardian, wither). Armor stands, boats and minecarts are objects ({@code S0E}), not mobs; the end crystal
 * is one too, but stands still, so its box is known (1.9+ clients only, {@code PlayerContext.serverSpawnObject}).
 */
public final class MobSizes {

    /** The {@code EntityList} id of the end crystal ({@code EntityEnderCrystal}, {@code S0E} type 51): 2 x 2. */
    public static final int ENDER_CRYSTAL = 200;

    private static final float[] WIDTH = new float[ENDER_CRYSTAL + 1];
    private static final float[] HEIGHT = new float[ENDER_CRYSTAL + 1];
    private static final String[] NAME = new String[ENDER_CRYSTAL + 1];

    static {
        size(50, 0.6F, 1.8F, "Creeper");
        size(51, 0.72F, 2.535F, "Skeleton");
        size(52, 1.4F, 0.9F, "Spider");
        size(54, 0.6F, 1.95F, "Zombie");
        size(57, 0.6F, 1.95F, "PigZombie");
        size(58, 0.6F, 2.9F, "Enderman");
        size(59, 0.7F, 0.5F, "CaveSpider");
        size(60, 0.4F, 0.3F, "Silverfish");
        size(61, 0.6F, 1.8F, "Blaze");
        size(66, 0.6F, 1.95F, "Witch");
        size(67, 0.4F, 0.3F, "Endermite");
        size(90, 0.9F, 0.9F, "Pig");
        size(91, 0.9F, 1.3F, "Sheep");
        size(92, 0.9F, 1.3F, "Cow");
        size(93, 0.4F, 0.7F, "Chicken");
        size(95, 0.6F, 0.8F, "Wolf");
        size(96, 0.9F, 1.3F, "MushroomCow");
        size(97, 0.7F, 1.9F, "SnowMan");
        size(98, 0.6F, 0.7F, "Ozelot");
        size(99, 1.4F, 2.9F, "VillagerGolem");
        size(100, 1.4F, 1.6F, "EntityHorse");
        size(101, 0.6F, 0.7F, "Rabbit");
        size(120, 0.6F, 1.8F, "Villager");
        size(ENDER_CRYSTAL, 2.0F, 2.0F, "EnderCrystal");
    }

    private MobSizes() {
    }

    private static void size(int type, float width, float height, String name) {
        WIDTH[type] = width;
        HEIGHT[type] = height;
        NAME[type] = name;
    }

    /** The {@code EntityList} name of a tracked type, or "mob". */
    public static String name(int type) {
        return type >= 0 && type < NAME.length && NAME[type] != null ? NAME[type] : "mob";
    }

    /** True if mobs of this {@code S0F} type are tracked and judged. */
    public static boolean tracked(int type) {
        return type >= 0 && type < WIDTH.length && WIDTH[type] > 0.0F;
    }

    /** Half the width as {@code Entity.setPosition} computes it: {@code (double) (width / 2.0F)}. */
    public static double halfWidth(int type) {
        return (double) (WIDTH[type] / 2.0F);
    }

    public static double height(int type) {
        return (double) HEIGHT[type];
    }
}
