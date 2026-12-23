package com.rajozost.anticheat.core.movement;

/** What the client's code asks of a block by its id. */
public final class Materials {

    private Materials() {
    }

    /** A moving piston block (36) is never a normal cube ({@code isFullCube} false), with or without its box. */
    static boolean openKnown(int id) {
        return id == 36 || BlockShapes.known(id);
    }

    /** 1 the block {@code id}, 0 another one, -1 not known (unknown, or that block or not). */
    static int is(int s, int id) {
        if (s == BlockStates.UNKNOWN) {
            return -1;
        }
        if ((s & BlockStates.OR_STATE) != 0) {
            int a = is(BlockStates.first(s), id);
            return a == is(BlockStates.second(s), id) ? a : -1;
        }
        boolean it = (s & ~BlockStates.OR_AIR) >>> 4 == id;
        return it && (s & BlockStates.OR_AIR) != 0 ? -1 : it ? 1 : 0;
    }

    /** {@code Block.slipperiness} of a 1.8 block id: ice and packed ice 0.98, slime 0.8, every other block 0.6. */
    public static float slipperiness(int id) {
        switch (id) {
            case 79: case 174:
                return 0.98F;
            case 165:
                return 0.8F;
            default:
                return 0.6F;
        }
    }

    /** {@code isOnLadder}'s blocks: a ladder or a vine. */
    public static boolean ladder(int id) {
        return id == 65 || id == 106;
    }

    /**
     * {@code Entity.moveEntity}'s block under the feet: below an air block, a fence, wall or fence gate one further
     * down counts ({@code instanceof BlockFence}, {@code BlockWall}, {@code BlockFenceGate}).
     */
    public static boolean fenceLike(int id) {
        return id == 85 || id == 113 || (id >= 188 && id <= 192) || id == 139 || id == 107 || (id >= 183 && id <= 187);
    }

    /** {@code Material.water}: still and flowing water. */
    public static boolean water(int id) {
        return id == 8 || id == 9;
    }

    /** {@code Material.lava}: still and flowing lava. */
    public static boolean lava(int id) {
        return id == 10 || id == 11;
    }

    /** {@code BlockLiquid.getLiquidHeightPercent}. */
    static float liquidHeight(int level) {
        if (level >= 8) {
            level = 0;
        }
        return (float) (level + 1) / 9.0F;
    }

    /** {@code BlockLiquid.getEffectiveFlowDecay} for water: -1 if not water, 0 for a falling or source block. */
    static int decay(int state) {
        if (state == BlockStates.UNKNOWN || !water(state >>> 4)) {
            return -1;
        }
        int level = state & 15;
        return level >= 8 ? 0 : level;
    }

    /** {@code Material.isSolid}: as {@code blocksMovement}, except that cobweb is solid. */
    public static boolean solidMaterial(int id) {
        return id == 30 || blocksMovement(id);
    }

    /** {@code Material.blocksMovement} of the block's material. */
    static boolean blocksMovement(int id) {
        return BlockShapes.blocksMovement(id);
    }
}
