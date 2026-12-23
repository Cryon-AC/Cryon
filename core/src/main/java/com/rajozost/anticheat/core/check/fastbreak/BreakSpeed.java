package com.rajozost.anticheat.core.check.fastbreak;

import com.rajozost.anticheat.core.movement.BlockHardness;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * How fast a 1.8 client breaks a block with an item: {@code Block.getPlayerRelativeBlockHardness} without the parts the
 * server cannot see here (potion effects, on ground, in water), which {@link FastBreakChecks} applies per tick.
 *
 * <pre>
 * f = held.getStrVsBlock(block)                    1 for an empty hand or a non-tool
 * if (f > 1 and efficiency > 0) f += efficiency^2 + 1
 * damage per tick = f / hardness / (canHarvest ? 30 : 100)
 * canHarvest = !material.requiresTool || held.canHarvestBlock(block)
 * </pre>
 *
 * Hardness and materials are the 1.8 values ({@code Block.registerBlocks}); tool rules from {@code ItemPickaxe},
 * {@code ItemAxe}, {@code ItemSpade}, {@code ItemSword} and {@code ItemShears}. Blocks not listed (fluids, unbreakable
 * blocks, ids after 1.8) are unknown and never judged.
 *
 * <p>A 1.9+ client (ViaVersion) digs the same 1.8 blocks with its own release's rules. Where they differ from 1.8's and
 * break faster ({@link #modernStrength}, {@link #modernHardness}; decompiled 1.14.4, 1.15.2, 1.16.1 and 1.21.4: a rule
 * of a later one that an earlier one lacks counts from the release after the earlier one), {@code FastBreakChecks}
 * takes the faster of the two. Every other 1.8 block has the same hardness and tool in those releases.
 */
public final class BreakSpeed {

    // Materials, only as far as tools tell them apart.
    private static final byte UNKNOWN = 0;
    private static final byte OTHER = 1;
    private static final byte ROCK = 2;
    private static final byte IRON = 3;
    private static final byte ANVIL = 4;
    private static final byte WOOD = 5;
    private static final byte PLANTS = 6;
    private static final byte VINE = 7;
    private static final byte LEAVES = 8;
    private static final byte GOURD = 9;
    private static final byte WEB = 10;
    /** Snow layer ({@code Material.snow}) and snow block ({@code Material.craftedSnow}): both need a tool. */
    private static final byte SNOW = 11;
    private static final byte CLOTH = 12;

    private static final int MAX_ID = 197;
    private static final float[] HARDNESS = new float[MAX_ID + 1];
    private static final byte[] MATERIAL = new byte[MAX_ID + 1];
    private static final boolean[] PICKAXE_SET = new boolean[MAX_ID + 1];
    private static final boolean[] AXE_SET = new boolean[MAX_ID + 1];
    private static final boolean[] SHOVEL_SET = new boolean[MAX_ID + 1];

    private static final int PICKAXE = 1;
    private static final int AXE = 2;
    private static final int SHOVEL = 3;
    private static final int SWORD = 4;
    private static final int SHEARS = 5;
    /** Hoes dig leaves, sponges and hay from 1.16 ({@code HoeItem.DIGGABLES}); 1.8 has no such rule. */
    private static final int HOE = 6;

    private static final int OBSIDIAN = 49;
    private static final int WEB_ID = 30;
    private static final int WOOL = 35;

    static {
        block(1, 1.5F, ROCK);      // stone
        block(2, 0.6F, OTHER);     // grass
        block(3, 0.5F, OTHER);     // dirt
        block(4, 2.0F, ROCK);      // cobblestone
        block(5, 2.0F, WOOD);      // planks
        block(6, 0.0F, PLANTS);    // sapling
        block(12, 0.5F, OTHER);    // sand
        block(13, 0.6F, OTHER);    // gravel
        block(14, 3.0F, ROCK);     // gold ore
        block(15, 3.0F, ROCK);     // iron ore
        block(16, 3.0F, ROCK);     // coal ore
        block(17, 2.0F, WOOD);     // log
        block(18, 0.2F, LEAVES);   // leaves
        block(19, 0.6F, OTHER);    // sponge
        block(20, 0.3F, OTHER);    // glass
        block(21, 3.0F, ROCK);     // lapis ore
        block(22, 3.0F, IRON);     // lapis block
        block(23, 3.5F, ROCK);     // dispenser
        block(24, 0.8F, ROCK);     // sandstone
        block(25, 0.8F, WOOD);     // note block
        block(26, 0.2F, CLOTH);    // bed
        block(27, 0.7F, OTHER);    // golden rail
        block(28, 0.7F, OTHER);    // detector rail
        block(29, 0.5F, OTHER);    // sticky piston
        block(30, 4.0F, WEB);      // web
        block(31, 0.0F, VINE);     // tall grass
        block(32, 0.0F, VINE);     // dead bush
        block(33, 0.5F, OTHER);    // piston
        block(34, 0.5F, OTHER);    // piston head
        block(35, 0.8F, CLOTH);    // wool
        for (int id = 37; id <= 40; id++) {
            block(id, 0.0F, PLANTS); // flowers, mushrooms
        }
        block(41, 3.0F, IRON);     // gold block
        block(42, 5.0F, IRON);     // iron block
        block(43, 2.0F, ROCK);     // double stone slab
        block(44, 2.0F, ROCK);     // stone slab
        block(45, 2.0F, ROCK);     // bricks
        block(46, 0.0F, OTHER);    // tnt
        block(47, 1.5F, WOOD);     // bookshelf
        block(48, 2.0F, ROCK);     // mossy cobblestone
        block(49, 50.0F, ROCK);    // obsidian
        block(50, 0.0F, OTHER);    // torch
        block(51, 0.0F, OTHER);    // fire
        block(52, 5.0F, ROCK);     // mob spawner
        block(53, 2.0F, WOOD);     // oak stairs
        block(54, 2.5F, WOOD);     // chest
        block(55, 0.0F, OTHER);    // redstone wire
        block(56, 3.0F, ROCK);     // diamond ore
        block(57, 5.0F, IRON);     // diamond block
        block(58, 2.5F, WOOD);     // crafting table
        block(59, 0.0F, PLANTS);   // wheat
        block(60, 0.6F, OTHER);    // farmland
        block(61, 3.5F, ROCK);     // furnace
        block(62, 3.5F, ROCK);     // lit furnace
        block(63, 1.0F, WOOD);     // standing sign
        block(64, 3.0F, WOOD);     // oak door
        block(65, 0.4F, OTHER);    // ladder
        block(66, 0.7F, OTHER);    // rail
        block(67, 2.0F, ROCK);     // cobblestone stairs
        block(68, 1.0F, WOOD);     // wall sign
        block(69, 0.5F, OTHER);    // lever
        block(70, 0.5F, ROCK);     // stone pressure plate
        block(71, 5.0F, IRON);     // iron door
        block(72, 0.5F, WOOD);     // wooden pressure plate
        block(73, 3.0F, ROCK);     // redstone ore
        block(74, 3.0F, ROCK);     // lit redstone ore
        block(75, 0.0F, OTHER);    // redstone torch (off)
        block(76, 0.0F, OTHER);    // redstone torch
        block(77, 0.5F, OTHER);    // stone button
        block(78, 0.1F, SNOW);     // snow layer
        block(79, 0.5F, OTHER);    // ice
        block(80, 0.2F, SNOW);     // snow block
        block(81, 0.4F, OTHER);    // cactus
        block(82, 0.6F, OTHER);    // clay
        block(83, 0.0F, PLANTS);   // reeds
        block(84, 2.0F, WOOD);     // jukebox
        block(85, 2.0F, WOOD);     // oak fence
        block(86, 1.0F, GOURD);    // pumpkin
        block(87, 0.4F, ROCK);     // netherrack
        block(88, 0.5F, OTHER);    // soul sand
        block(89, 0.3F, OTHER);    // glowstone
        block(91, 1.0F, GOURD);    // jack o'lantern
        block(92, 0.5F, OTHER);    // cake
        block(93, 0.0F, OTHER);    // repeater (off)
        block(94, 0.0F, OTHER);    // repeater
        block(95, 0.3F, OTHER);    // stained glass
        block(96, 3.0F, WOOD);     // trapdoor
        block(97, 0.75F, OTHER);   // monster egg (Material.clay)
        block(98, 1.5F, ROCK);     // stone bricks
        block(99, 0.2F, WOOD);     // brown mushroom block
        block(100, 0.2F, WOOD);    // red mushroom block
        block(101, 5.0F, IRON);    // iron bars
        block(102, 0.3F, OTHER);   // glass pane
        block(103, 1.0F, GOURD);   // melon
        block(104, 0.0F, PLANTS);  // pumpkin stem
        block(105, 0.0F, PLANTS);  // melon stem
        block(106, 0.2F, VINE);    // vine
        block(107, 2.0F, WOOD);    // oak fence gate
        block(108, 2.0F, ROCK);    // brick stairs
        block(109, 1.5F, ROCK);    // stone brick stairs
        block(110, 0.6F, OTHER);   // mycelium
        block(111, 0.0F, PLANTS);  // lily pad
        block(112, 2.0F, ROCK);    // nether brick
        block(113, 2.0F, ROCK);    // nether brick fence
        block(114, 2.0F, ROCK);    // nether brick stairs
        block(115, 0.0F, PLANTS);  // nether wart
        block(116, 5.0F, ROCK);    // enchanting table
        block(117, 0.5F, IRON);    // brewing stand
        block(118, 2.0F, IRON);    // cauldron
        block(121, 3.0F, ROCK);    // end stone
        block(122, 3.0F, OTHER);   // dragon egg
        block(123, 0.3F, OTHER);   // redstone lamp
        block(124, 0.3F, OTHER);   // lit redstone lamp
        block(125, 2.0F, WOOD);    // double wooden slab
        block(126, 2.0F, WOOD);    // wooden slab
        block(127, 0.2F, PLANTS);  // cocoa
        block(128, 0.8F, ROCK);    // sandstone stairs
        block(129, 3.0F, ROCK);    // emerald ore
        block(130, 22.5F, ROCK);   // ender chest
        block(131, 0.0F, OTHER);   // tripwire hook
        block(132, 0.0F, OTHER);   // tripwire
        block(133, 5.0F, IRON);    // emerald block
        block(134, 2.0F, WOOD);    // spruce stairs
        block(135, 2.0F, WOOD);    // birch stairs
        block(136, 2.0F, WOOD);    // jungle stairs
        block(138, 3.0F, OTHER);   // beacon
        block(139, 2.0F, ROCK);    // cobblestone wall
        block(140, 0.0F, OTHER);   // flower pot
        block(141, 0.0F, PLANTS);  // carrots
        block(142, 0.0F, PLANTS);  // potatoes
        block(143, 0.5F, OTHER);   // wooden button
        block(144, 1.0F, OTHER);   // skull
        block(145, 5.0F, ANVIL);   // anvil
        block(146, 2.5F, WOOD);    // trapped chest
        block(147, 0.5F, IRON);    // light weighted pressure plate
        block(148, 0.5F, IRON);    // heavy weighted pressure plate
        block(149, 0.0F, OTHER);   // comparator (off)
        block(150, 0.0F, OTHER);   // comparator
        block(151, 0.2F, WOOD);    // daylight detector
        block(152, 5.0F, IRON);    // redstone block
        block(153, 3.0F, ROCK);    // quartz ore
        block(154, 3.0F, IRON);    // hopper
        block(155, 0.8F, ROCK);    // quartz block
        block(156, 0.8F, ROCK);    // quartz stairs
        block(157, 0.7F, OTHER);   // activator rail
        block(158, 3.5F, ROCK);    // dropper
        block(159, 1.25F, ROCK);   // stained hardened clay
        block(160, 0.3F, OTHER);   // stained glass pane
        block(161, 0.2F, LEAVES);  // leaves2
        block(162, 2.0F, WOOD);    // log2
        block(163, 2.0F, WOOD);    // acacia stairs
        block(164, 2.0F, WOOD);    // dark oak stairs
        block(165, 0.0F, OTHER);   // slime
        block(167, 5.0F, IRON);    // iron trapdoor
        block(168, 1.5F, ROCK);    // prismarine
        block(169, 0.3F, OTHER);   // sea lantern
        block(170, 0.5F, OTHER);   // hay block (Material.grass)
        block(171, 0.1F, OTHER);   // carpet
        block(172, 1.25F, ROCK);   // hardened clay
        block(173, 5.0F, ROCK);    // coal block
        block(174, 0.5F, OTHER);   // packed ice
        block(175, 0.0F, PLANTS);  // double plant
        block(176, 1.0F, WOOD);    // standing banner
        block(177, 1.0F, WOOD);    // wall banner
        block(178, 0.2F, WOOD);    // inverted daylight detector
        block(179, 0.8F, ROCK);    // red sandstone
        block(180, 0.8F, ROCK);    // red sandstone stairs
        block(181, 2.0F, ROCK);    // double stone slab2
        block(182, 2.0F, ROCK);    // stone slab2
        for (int id = 183; id <= 192; id++) {
            block(id, 2.0F, WOOD); // fence gates, fences
        }
        for (int id = 193; id <= 197; id++) {
            block(id, 3.0F, WOOD); // doors
        }

        set(PICKAXE_SET, 157, 16, 4, 28, 57, 56, 43, 27, 41, 14, 79, 42, 22, 21, 74, 48, 87, 174, 66, 73, 24, 179, 1,
                44);
        set(AXE_SET, 5, 47, 17, 162, 54, 86, 91, 103, 65);
        set(SHOVEL_SET, 82, 3, 60, 2, 13, 110, 12, 80, 78, 88);
    }

    private BreakSpeed() {
    }

    private static void block(int id, float hardness, byte material) {
        HARDNESS[id] = hardness;
        MATERIAL[id] = material;
    }

    private static void set(boolean[] set, int... ids) {
        for (int id : ids) {
            set[id] = true;
        }
    }

    /**
     * Damage per tick (1 breaks the block) for {@code blockId} dug with {@code itemId} at {@code efficiency}, on the
     * ground, dry and without effects. NaN if the block is unknown or cannot be broken, infinite if it breaks at once.
     */
    public static double damage(int blockId, int itemId, int efficiency) {
        if (blockId <= 0 || blockId > MAX_ID || MATERIAL[blockId] == UNKNOWN) {
            return Double.NaN;
        }
        float hardness = HARDNESS[blockId];
        if (hardness <= 0.0F) {
            return Double.POSITIVE_INFINITY;
        }
        return relativeDamage(blockId, effectiveStrength(blockId, itemId, efficiency), canHarvest(blockId, itemId));
    }

    /** Levels of Haste {@link #mayBreakAtOnce} always allows for: a client keeps an effect until it handles its end. */
    static final int SPARE_HASTE = 10;
    /** An infested block: hardness 0 on 1.14.4-1.16.1 clients. */
    private static final int MONSTER_EGG = 97;

    /**
     * True if a dig's START may break {@code blockId} at once on a survival client of {@code protocol}
     * ({@code PlayerControllerMP.clickBlock}: one tick's damage is 1 or more), holding {@code itemId} at {@code
     * efficiency}, with {@code hasteLevel} levels of Haste or {@value #SPARE_HASTE}, whichever is more. True where that is
     * not known. A sword or an empty hand breaks no wall block of 0.2 or harder at once, whatever the Haste up to 10.
     */
    public static boolean mayBreakAtOnce(int blockId, int itemId, int efficiency, int hasteLevel, int protocol) {
        double damage = damage(blockId, itemId, efficiency);
        if (Double.isNaN(damage)) {
            // Not listed here: bedrock, barriers and end portal frames no survival client breaks, the rest is unknown.
            return BlockHardness.mayBreakAtStart(blockId, Short.MAX_VALUE);
        }
        if (blockId == MONSTER_EGG && Protocols.newerThan18(protocol)) {
            return true;
        }
        float modern = modernStrength(blockId, itemId, protocol);
        if (modern > 1.0F && !Double.isInfinite(damage)) {
            float speed = efficiency > 0 ? modern + (float) (efficiency * efficiency + 1) : modern;
            damage = Math.max(damage, relativeDamage(modernHardness(blockId, protocol), speed, true));
        }
        return damage * (1.0D + 0.2D * Math.max(hasteLevel, SPARE_HASTE)) >= 1.0D;
    }

    /** The caller already checked the block. The client applies Efficiency before effects and hardness. */
    static float effectiveStrength(int blockId, int itemId, int efficiency) {
        float f = strength(blockId, itemId);
        if (f > 1.0F && efficiency > 0) {
            f += (float) (efficiency * efficiency + 1);
        }
        return f;
    }

    static float relativeDamage(int blockId, float speed, boolean harvest) {
        return relativeDamage(HARDNESS[blockId], speed, harvest);
    }

    static float relativeDamage(float hardness, float speed, boolean harvest) {
        return speed / hardness / (harvest ? 30.0F : 100.0F);
    }

    /** 1.8's hardness of a known block. */
    static float hardness(int blockId) {
        return HARDNESS[blockId];
    }

    /**
     * A 1.9+ client of {@code protocol}: its release's speed of {@code itemId} on {@code blockId} (before Efficiency)
     * where it has a tool rule 1.8 lacks, else -1. None of these blocks needs a tool, in either version:
     * <ul>
     *   <li>pickaxe on stone buttons (1.14.4 {@code PickaxeItem.DIGGABLES}; every 1.9+ release) and infested blocks
     *       (1.21.4 {@code mineable/pickaxe}; every 1.9+ release), on pistons from 1.16 ({@code DIGGABLES} of 1.16.1,
     *       not 1.15.2);</li>
     *   <li>axe on wooden buttons (1.14.4 {@code AxeItem.DIGGABLES}; every 1.9+ release);</li>
     *   <li>hoe on leaves, sponges and hay from 1.16 (1.16.1 {@code HoeItem.DIGGABLES}, not 1.15.2);</li>
     *   <li>shears on vines, 2.0, from 1.16.2 (1.21.4 {@code ShearsItem.createToolProperties}, not 1.16.1).</li>
     * </ul>
     */
    static float modernStrength(int blockId, int itemId, int protocol) {
        if (!Protocols.newerThan18(protocol)) {
            return -1.0F;
        }
        switch (kind(itemId)) {
            case PICKAXE:
                return blockId == 77 || blockId == 97 || protocol >= Protocols.V1_16 && piston(blockId)
                        ? efficiency(itemId) : -1.0F;
            case AXE:
                return blockId == 143 ? efficiency(itemId) : -1.0F;
            case HOE:
                return protocol >= Protocols.V1_16 && (blockId == 18 || blockId == 161 || blockId == 19
                        || blockId == 170) ? efficiency(itemId) : -1.0F;
            case SHEARS:
                return protocol >= Protocols.V1_16_2 && blockId == 106 ? 2.0F : -1.0F;
            default:
                return -1.0F;
        }
    }

    /**
     * A 1.9+ client's hardness of {@code blockId} where {@link #modernStrength} applies: pistons 1.5 from 1.16 (1.16.1;
     * 0.5 in 1.14.4 and 1.8), infested blocks half their host's (1.21.4 {@code InfestedBlock}: 0.75 for stone and
     * stone bricks, 1.0 cobblestone; 0, broken at once, in 1.14.4-1.16.1), so 0.75 as in 1.8.
     */
    static float modernHardness(int blockId, int protocol) {
        return protocol >= Protocols.V1_16 && piston(blockId) ? 1.5F : HARDNESS[blockId];
    }

    private static boolean piston(int blockId) {
        return blockId == 29 || blockId == 33 || blockId == 34;
    }

    /** {@code ItemStack.getStrVsBlock}: the item's speed against the block, 1 for a hand or a non-tool. */
    static float strength(int blockId, int itemId) {
        byte material = MATERIAL[blockId];
        switch (kind(itemId)) {
            case PICKAXE:
                return PICKAXE_SET[blockId] || material == ROCK || material == IRON || material == ANVIL
                        ? efficiency(itemId) : 1.0F;
            case AXE:
                return AXE_SET[blockId] || material == WOOD || material == PLANTS || material == VINE
                        ? efficiency(itemId) : 1.0F;
            case SHOVEL:
                return SHOVEL_SET[blockId] ? efficiency(itemId) : 1.0F;
            case SWORD:
                if (blockId == WEB_ID) {
                    return 15.0F;
                }
                return material == PLANTS || material == VINE || material == LEAVES || material == GOURD ? 1.5F : 1.0F;
            case SHEARS:
                if (blockId == WEB_ID || material == LEAVES) {
                    return 15.0F;
                }
                return blockId == WOOL ? 5.0F : 1.0F;
            default:
                return 1.0F;
        }
    }

    /** {@code EntityPlayer.canHarvestBlock}: no tool needed, or the held item can harvest it. */
    static boolean canHarvest(int blockId, int itemId) {
        byte material = MATERIAL[blockId];
        boolean requiresTool = material == ROCK || material == IRON || material == ANVIL || material == WEB
                || material == SNOW;
        if (!requiresTool) {
            return true;
        }
        switch (kind(itemId)) {
            case PICKAXE:
                int level = harvestLevel(itemId);
                switch (blockId) {
                    case OBSIDIAN:
                        return level >= 3;
                    case 57: case 56: case 129: case 133: case 41: case 14: case 73: case 74:
                        return level >= 2;
                    case 42: case 15: case 22: case 21:
                        return level >= 1;
                    default:
                        return material == ROCK || material == IRON || material == ANVIL;
                }
            case SHOVEL:
                return material == SNOW;
            case SWORD:
            case SHEARS:
                return blockId == WEB_ID;
            default:
                return false;
        }
    }

    private static int kind(int itemId) {
        switch (itemId) {
            case 270: case 274: case 257: case 278: case 285:
                return PICKAXE;
            case 271: case 275: case 258: case 279: case 286:
                return AXE;
            case 269: case 273: case 256: case 277: case 284:
                return SHOVEL;
            case 268: case 272: case 267: case 276: case 283:
                return SWORD;
            case 359:
                return SHEARS;
            case 290: case 291: case 292: case 293: case 294:
                return HOE;
            default:
                return 0;
        }
    }

    /** {@code Item.ToolMaterial.getEfficiencyOnProperMaterial}. */
    private static float efficiency(int itemId) {
        switch (tier(itemId)) {
            case 0: return 2.0F;
            case 1: return 4.0F;
            case 2: return 6.0F;
            case 3: return 8.0F;
            default: return 12.0F;
        }
    }

    /** {@code Item.ToolMaterial.getHarvestLevel}. */
    private static int harvestLevel(int itemId) {
        int tier = tier(itemId);
        return tier == 4 ? 0 : tier;
    }

    /** 0 wood, 1 stone, 2 iron, 3 diamond, 4 gold. */
    private static int tier(int itemId) {
        switch (itemId) {
            case 268: case 269: case 270: case 271: case 290:
                return 0;
            case 272: case 273: case 274: case 275: case 291:
                return 1;
            case 256: case 257: case 258: case 267: case 292:
                return 2;
            case 276: case 277: case 278: case 279: case 293:
                return 3;
            default:
                return 4;
        }
    }
}
