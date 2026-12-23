package com.rajozost.anticheat.core.movement;

/**
 * What a block does to a player, whatever numbers its state: 1.8's {@code id << 4 | data}, or a modern server's
 * {@link BlockTable}. For the code both share; one state at a time ({@link BlockStates#first}), never
 * {@link BlockStates#UNKNOWN}.
 */
public final class BlockEffects {

    /** {@link #stuck}: nothing, or what {@code makeStuckInBlock} multiplies the next move by. */
    static final int FREE = 0;
    static final int COBWEB = 1;
    static final int BERRY_BUSH = 2;
    /** {@link #bounce}. */
    static final int SLIME = 1;
    static final int BED = 2;

    private BlockEffects() {
    }

    /** Whether {@code state} is one of the world's table; in 1.8's numbers one of two states is as large. */
    static boolean tabled(BlockStates w, int state) {
        return state >= BlockTable.FIRST && w.table() != null;
    }

    static boolean water(BlockStates w, int state) {
        return tabled(w, state) ? isWater(w.table().fluid(state)) : PlayerPhysics.water(state >>> 4);
    }

    static boolean lava(BlockStates w, int state) {
        return tabled(w, state) ? (w.table().fluid(state) & BlockTable.LAVA) != 0 : PlayerPhysics.lava(state >>> 4);
    }

    private static boolean isWater(int fluid) {
        return fluid != BlockTable.DRY && (fluid & BlockTable.LAVA) == 0;
    }

    static boolean liquid(BlockStates w, int state) {
        return tabled(w, state) ? w.table().fluid(state) != BlockTable.DRY
                : PlayerPhysics.water(state >>> 4) || PlayerPhysics.lava(state >>> 4);
    }

    /** Any state, two or none known as well: a liquid that may be there (1.8's, not when it is one of two). */
    public static boolean mayBeLiquid(BlockStates w, int state) {
        int id = state >>> 4;
        return state == BlockStates.UNKNOWN || id >= 8 && id <= 11 || id >= 256 && w.table() != null
                && (wet(w.table(), BlockStates.first(state)) || wet(w.table(), BlockStates.second(state)));
    }

    private static boolean wet(BlockTable table, int state) {
        return BlockTable.holds(state) && table.fluid(state) != BlockTable.DRY;
    }

    /** The liquid's level in 1.8's data: 0 a source, 1-7 flowing, 8 and up falling. */
    static int level(BlockStates w, int state) {
        if (!tabled(w, state)) {
            return state & 15;
        }
        int fluid = w.table().fluid(state);
        return (fluid & BlockTable.FALLING) != 0 ? 8 : 8 - (fluid & BlockTable.AMOUNT);
    }

    /** Material that a flow does not run over and down ({@code blocksMotion}). */
    static boolean blocksMotion(BlockStates w, int state) {
        return tabled(w, state) ? w.table().is(state, BlockTable.MOTION) : BlockShapes.blocksMovement(state >>> 4);
    }

    static int stuck(BlockStates w, int state) {
        if (!tabled(w, state)) {
            return state >>> 4 == 30 ? COBWEB : FREE;
        }
        int traits = w.table().traits(state);
        return (traits & BlockTable.COBWEB) != 0 ? COBWEB : (traits & BlockTable.BERRY_BUSH) != 0 ? BERRY_BUSH : FREE;
    }

    /** Any state, two or none known as well: one that holds a player ({@link #stuck}), as far as it is known. */
    static boolean mayStick(BlockStates w, int state) {
        if (w.table() == null) {
            return state != BlockStates.UNKNOWN && (state & ~BlockStates.OR_AIR) >>> 4 == 30;
        }
        return state != BlockStates.UNKNOWN && (sticks(w.table(), BlockStates.first(state))
                || sticks(w.table(), BlockStates.second(state)));
    }

    private static boolean sticks(BlockTable table, int state) {
        return BlockTable.holds(state) && table.is(state, BlockTable.COBWEB | BlockTable.BERRY_BUSH);
    }

    static int bounce(BlockStates w, int state) {
        if (!tabled(w, state)) {
            return state >>> 4 == 165 ? SLIME : FREE;
        }
        int traits = w.table().traits(state);
        return (traits & BlockTable.SLIME) != 0 ? SLIME : (traits & BlockTable.BED) != 0 ? BED : FREE;
    }

    static float friction(BlockStates w, int state) {
        return tabled(w, state) ? w.table().friction(state) : PlayerPhysics.slipperiness(state >>> 4);
    }

    /**
     * {@code LivingEntity.onClimbable} for {@code state} at the feet, {@code x, y, z}: a ladder or vine, or an open
     * trapdoor over a ladder that faces its way (a table's only). A ladder not known below: not one, asked by
     * {@link #climbsUnsure}.
     */
    public static boolean climbs(BlockStates w, int state, int x, int y, int z) {
        if (!tabled(w, state)) {
            return PlayerPhysics.ladder(state >>> 4);
        }
        BlockTable table = w.table();
        int traits = table.traits(state);
        if ((traits & BlockTable.CLIMBABLE) != 0) {
            return true;
        }
        if ((traits & BlockTable.TRAPDOOR_OPEN) == 0) {
            return false;
        }
        int below = w.state(x, y - 1, z);
        return ladderFor(table, state, BlockStates.first(below));
    }

    /** Whether {@link #climbs} depends on a block below that is not known. */
    public static boolean climbsUnsure(BlockStates w, int state, int x, int y, int z) {
        if (!tabled(w, state) || !w.table().is(state, BlockTable.TRAPDOOR_OPEN)) {
            return false;
        }
        int below = w.state(x, y - 1, z);
        return below == BlockStates.UNKNOWN || BlockStates.twoStates(below)
                && ladderFor(w.table(), state, BlockStates.first(below))
                != ladderFor(w.table(), state, BlockStates.second(below));
    }

    private static boolean ladderFor(BlockTable table, int trapdoor, int below) {
        return BlockTable.holds(below) && table.is(below, BlockTable.LADDER)
                && table.facing(below) == table.facing(trapdoor);
    }

    /** Might be climbed with some block below: what a search near the player must not leave out. */
    static boolean mayClimb(BlockStates w, int state) {
        return tabled(w, state) ? (w.table().traits(state) & (BlockTable.CLIMBABLE | BlockTable.TRAPDOOR_OPEN)) != 0
                : PlayerPhysics.ladder(state >>> 4);
    }

    /** A full cube to stand on. */
    static boolean fullCube(BlockStates w, int state) {
        return tabled(w, state) ? w.table().fullCube(state) : BlockShapes.fullCube(state >>> 4, w.protocol());
    }
}
