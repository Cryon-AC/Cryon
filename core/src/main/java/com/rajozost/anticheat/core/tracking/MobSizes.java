package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * Hitbox sizes of the 1.8.9 mobs ({@code S0F SpawnMob} type ids, {@code EntityList}) whose client-side position comes
 * only from the server's updates, interpolated like a player's ({@code EntityLivingBase.onLivingUpdate}: 3 increments;
 * the client moves no mob by its motion, {@code moveEntityWithHeading} runs only on the server). Each size in
 * the tables is the largest the type can have on a 1.8.9 client: grown ones and the wither skeleton ({@code
 * EntitySkeleton.setSkeletonType}). A larger box is never stricter than the client's, so a hit judged on it is fair
 * whatever else the mob's metadata says. Babies have a box of their own ({@link #grows}), but not foals. {@code
 * MobSizeOracleTest} holds the 1.8 and 1.7.10 numbers to Mojang's own mobs, {@code MobSizeModernOracleTest} those of
 * 1.9+.
 *
 * <p>Slimes and magma cubes have their size from the metadata ({@link #slimeWidth}); they are tracked for 1.8 viewers
 * and newer, each with its own release's size.
 *
 * <p>Left out (size 0, not tracked): giants, the ender dragon (parts with
 * their own ids), and mobs that move on the client by their own motion or swim/fly with client-side movement (ghast,
 * bat, squid, guardian, wither). Armor stands, boats and minecarts are objects ({@code S0E}), not mobs; the end crystal
 * is one too, but stands still, so its box is known (1.9+ clients only, {@code PlayerContext.serverSpawnObject}).
 *
 * <p>Other releases build the same mobs with their own sizes ({@link #halfWidth(int, int)}; docs/CLIENT-1.9.md,
 * "Other entities"): 1.7.10's constructors ({@code setSize}; ViaRewind shows a rabbit as a chicken and an endermite as
 * a squid, which moves on its own and is not tracked), and 1.9+ ({@code setSize} up to 1.13, {@code
 * EntityType.Builder.sized} from 1.14; the same from 1.9.4 to 1.21.11, the rabbit 0.49 by 0.6 from 26.1), each the
 * largest variant ViaVersion can show (wither skeleton, zombie villager, horse, mule, donkey, zombie and skeleton
 * horse, cat).
 */
public final class MobSizes {

    /** The {@code EntityList} id of the end crystal ({@code EntityEnderCrystal}, {@code S0E} type 51): 2 x 2. */
    public static final int ENDER_CRYSTAL = 200;

    private static final float[] WIDTH = new float[ENDER_CRYSTAL + 1];
    private static final float[] HEIGHT = new float[ENDER_CRYSTAL + 1];
    private static final String[] NAME = new String[ENDER_CRYSTAL + 1];
    private static final float[] WIDTH_17 = new float[ENDER_CRYSTAL + 1];
    private static final float[] HEIGHT_17 = new float[ENDER_CRYSTAL + 1];
    private static final float[] WIDTH_19 = new float[ENDER_CRYSTAL + 1];
    private static final float[] HEIGHT_19 = new float[ENDER_CRYSTAL + 1];
    private static final int SKELETON = 51;
    private static final int SLIME = 55;
    private static final int MAGMA_CUBE = 62;
    /** Half the width of {@code Entity}'s own size, which a mob that sets none in its constructor is spawned with. */
    static final double SPAWN_HALF_WIDTH = (double) (0.6F / 2.0F);
    private static final int RABBIT = 101;
    private static final int ZOMBIE = 54;
    private static final int PIG_ZOMBIE = 57;
    private static final int PIG = 90;
    private static final int CHICKEN = 93;
    private static final int WOLF = 95;
    private static final int MOOSHROOM = 96;
    private static final int OCELOT = 98;
    private static final int VILLAGER = 120;
    /** The size of a mob that is no slime ({@link EntitySize#onMobSize}): a grown one, or a baby. */
    static final int GROWN = 0;
    static final int BABY = -1;
    private static final int ENDERMITE = 67;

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

        NAME[SLIME] = "Slime";
        NAME[MAGMA_CUBE] = "LavaSlime";

        // 1.7.10 (bao/sg EntityList, each class's setSize; Entity's own 0.6 by 1.8 where a class sets none).
        legacy(50, 0.6F, 1.8F);
        legacy(51, 0.72F, 2.34F); // wither skeleton
        legacy(52, 1.4F, 0.9F);
        legacy(54, 0.6F, 1.8F);
        legacy(57, 0.6F, 1.8F);
        legacy(58, 0.6F, 2.9F);
        legacy(59, 0.7F, 0.5F);
        legacy(60, 0.3F, 0.7F);
        legacy(61, 0.6F, 1.8F);
        legacy(66, 0.6F, 1.8F);
        legacy(90, 0.9F, 0.9F);
        legacy(91, 0.9F, 1.3F);
        legacy(92, 0.9F, 1.3F);
        legacy(93, 0.3F, 0.7F);
        legacy(95, 0.6F, 0.8F);
        legacy(96, 0.9F, 1.3F);
        legacy(97, 0.4F, 1.8F);
        legacy(98, 0.6F, 0.8F);
        legacy(99, 1.4F, 2.9F);
        legacy(100, 1.4F, 1.6F);
        legacy(RABBIT, 0.3F, 0.7F); // shown as a chicken
        legacy(120, 0.6F, 1.8F);

        // 1.9.4-1.21.11 (1.9.4 and 1.12.2 setSize, 1.14.4-1.21.11 EntityType).
        modern(50, 0.6F, 1.7F);
        modern(51, 0.7F, 2.4F); // wither skeleton (skeleton 0.6 by 1.99)
        modern(52, 1.4F, 0.9F);
        modern(54, 0.6F, 1.95F);
        modern(57, 0.6F, 1.95F);
        modern(58, 0.6F, 2.9F);
        modern(59, 0.7F, 0.5F);
        modern(60, 0.4F, 0.3F);
        modern(61, 0.6F, 1.8F);
        modern(66, 0.6F, 1.95F);
        modern(ENDERMITE, 0.4F, 0.3F);
        modern(90, 0.9F, 0.9F);
        modern(91, 0.9F, 1.3F);
        modern(92, 0.9F, 1.4F);
        modern(93, 0.4F, 0.7F);
        modern(95, 0.6F, 0.85F);
        modern(96, 0.9F, 1.4F);
        modern(97, 0.7F, 1.9F);
        modern(98, 0.6F, 0.7F);
        modern(99, 1.4F, 2.7F);
        modern(100, 1.3964844F, 1.6F);
        modern(RABBIT, 0.4F, 0.5F);
        modern(120, 0.6F, 1.95F);
        modern(ENDER_CRYSTAL, 2.0F, 2.0F);
    }

    /** 26.1+: {@code EntityTypes.RABBIT sized(0.49F, 0.6F)}. */
    private static final float RABBIT_WIDTH_26 = 0.49F;
    private static final float RABBIT_HEIGHT_26 = 0.6F;

    private static void legacy(int type, float width, float height) {
        WIDTH_17[type] = width;
        HEIGHT_17[type] = height;
    }

    private static void modern(int type, float width, float height) {
        WIDTH_19[type] = width;
        HEIGHT_19[type] = height;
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

    /**
     * True if mobs of this type are tracked for a viewer on {@code protocol}: as {@link #tracked(int)}, but not the
     * endermite for 1.7 (ViaRewind shows it as a squid, which the client moves itself).
     */
    public static boolean tracked(int type, int protocol) {
        return tracked(type) && !(Protocols.legacy(protocol) && type == ENDERMITE);
    }

    /** Half the width a viewer on {@code protocol} gives a tracked type ({@code (double) (width / 2.0F)}, all releases). */
    public static double halfWidth(int type, int protocol) {
        return (double) (width(type, protocol) / 2.0F);
    }

    /** The height a viewer on {@code protocol} gives a tracked type. */
    public static double height(int type, int protocol) {
        if (Protocols.legacy(protocol)) {
            return (double) HEIGHT_17[type];
        }
        if (!Protocols.newerThan18(protocol)) {
            return (double) HEIGHT[type];
        }
        return type == RABBIT && protocol >= Protocols.V26_1 ? (double) RABBIT_HEIGHT_26 : (double) HEIGHT_19[type];
    }

    /**
     * How far from its position a mob's box can reach sideways until the client moves it for the first time. Before
     * 1.11 the wither skeleton is spawned as a skeleton (0.6 wide) and grows on its first tick, and {@code
     * Entity.setSize} keeps the box's lowest corner: from 0.3 on one side to 0.42 on the other, until the next
     * {@code setPosition} puts the box around the position. Every other tracked type: {@link #halfWidth(int, int)}.
     */
    public static double spawnHalfWidth(int type, int protocol) {
        return type == SKELETON && protocol < Protocols.V1_11
                ? (double) width(type, protocol) - SPAWN_HALF_WIDTH : halfWidth(type, protocol);
    }

    /** A type whose size is in its metadata ({@code EntitySlime}, {@code EntityMagmaCube}). */
    public static boolean slime(int type) {
        return type == SLIME || type == MAGMA_CUBE;
    }

    /** The width and height of a slime of {@code size} for a viewer on {@code protocol}. */
    public static double slimeWidth(int size, int protocol) {
        return (double) slime(size, protocol);
    }

    /** Half of it as {@code Entity.setPosition} computes it. */
    public static double slimeHalfWidth(int size, int protocol) {
        return (double) (slime(size, protocol) / 2.0F);
    }

    /**
     * 1.7.10 sets the size at the end of {@code EntitySlime.onUpdate}, 1.8 to 1.13 in {@code onDataWatcherUpdate}; from
     * 1.14 {@code Slime.getDimensions} scales its type's: 2.04 by a quarter of the size, from 1.20.5 0.52 by the size.
     */
    private static float slime(int size, int protocol) {
        return protocol >= Protocols.V1_20_5 ? 0.52F * (float) size
                : protocol >= Protocols.V1_14 ? 2.04F * (0.255F * (float) size)
                : (Protocols.legacy(protocol) ? 0.6F : 0.51000005F) * (float) size;
    }

    /** Half the width of a slime on {@code protocol} before its metadata: 1.14 to 1.20.4 give it its type's 2.04. */
    static double slimeSpawnHalfWidth(int protocol) {
        return protocol >= Protocols.V1_14 ? (double) (2.04F / 2.0F) : SPAWN_HALF_WIDTH;
    }

    /**
     * How far from its position a slime's box reaches sideways when it gets {@code size}, before its next update: a
     * client up to 1.14 keeps the box's lowest corner, {@code corner} from the position ({@code Entity.setSize},
     * {@code refreshDimensions}), from 1.13 only when it grows. Newer ones put the box around the position again.
     * On 1.7 the mob moves to its box instead ({@link OwnMotion#onShift}).
     */
    static double slimeReach(int size, double corner, int protocol) {
        double width = slimeWidth(size, protocol);
        if (Protocols.legacy(protocol) || protocol >= Protocols.V1_15 || protocol >= Protocols.V1_13 && width < 2.0D * corner) {
            return slimeHalfWidth(size, protocol);
        }
        return Math.max(corner, width - corner);
    }

    /**
     * Types whose babies have a box of their own for a viewer on {@code protocol}, by their age in the metadata. Not a
     * 1.8 or older client's zombies, which stay as wide and high as grown ones, a 1.7 client's rabbit (shown as a
     * chicken) and foals, whose box differs by release and keeps the grown horse's here.
     */
    public static boolean grows(int type, int protocol) {
        return animal(type) ? !(type == RABBIT && Protocols.legacy(protocol))
                : (type == ZOMBIE || type == PIG_ZOMBIE) && Protocols.newerThan18(protocol);
    }

    /** {@code EntityAgeable}s but the horse: watcher index 12 is negative for a baby. */
    public static boolean animal(int type) {
        return type >= PIG && type <= CHICKEN || type == WOLF || type == MOOSHROOM || type == OCELOT || type == RABBIT
                || type == VILLAGER;
    }

    /** {@code EntityZombie}s: watcher index 12 is not 0 for a baby. */
    public static boolean zombie(int type) {
        return type == ZOMBIE || type == PIG_ZOMBIE;
    }

    /** The width of a mob of {@code size}: a slime's, {@link #BABY} or {@link #GROWN}. */
    static float width(int type, int size, int protocol) {
        if (slime(type)) {
            return slime(size, protocol);
        }
        if (size != BABY) {
            return width(type, protocol);
        }
        if (protocol >= Protocols.V26_1) {
            float own = zombie(type) || type == VILLAGER ? 0.49F : type == CHICKEN ? 0.3F : type == RABBIT ? 0.24F : 0.0F;
            if (own > 0.0F) {
                return own;
            }
        }
        return width(type, protocol) * 0.5F;
    }

    /** As {@link #width(int, int, int)}. */
    static float height(int type, int size, int protocol) {
        if (slime(type)) {
            return slime(size, protocol);
        }
        if (size != BABY) {
            return (float) height(type, protocol);
        }
        if (protocol >= Protocols.V26_1) {
            float own = zombie(type) || type == VILLAGER ? (protocol == Protocols.V26_1 ? 0.99F : 0.98F)
                    : type == CHICKEN || type == RABBIT ? 0.4F : 0.0F;
            if (own > 0.0F) {
                return own;
            }
        }
        return (float) height(type, protocol) * 0.5F;
    }

    /**
     * How far from its position the box of a mob reaches sideways when it gets another size, until its next update: up
     * to 1.16.5 it keeps the lowest corner, {@code corner} from the position, from 1.11 only when it grows. Newer
     * clients put the box around the position again. On 1.7 the mob moves instead ({@link OwnMotion#onShift}).
     */
    static double resizedReach(int type, int size, double corner, int protocol) {
        if (slime(type)) {
            return slimeReach(size, corner, protocol);
        }
        double width = (double) width(type, size, protocol);
        if (Protocols.legacy(protocol) || protocol >= Protocols.V1_17
                || protocol >= Protocols.V1_11 && width < 2.0D * corner) {
            return (double) (width(type, size, protocol) / 2.0F);
        }
        return Math.max(corner, width - corner);
    }

    private static float width(int type, int protocol) {
        if (Protocols.legacy(protocol)) {
            return WIDTH_17[type];
        }
        if (!Protocols.newerThan18(protocol)) {
            return WIDTH[type];
        }
        return type == RABBIT && protocol >= Protocols.V26_1 ? RABBIT_WIDTH_26 : WIDTH_19[type];
    }
}
