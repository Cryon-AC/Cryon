package com.rajozost.anticheat.core.movement;

import com.rajozost.anticheat.core.version.Protocols;

/**
 * What a block does to a player, whatever numbers its state: 1.8's {@code id << 4 | data}, or a modern server's
 * {@link BlockTable}. For the code both share. One state at a time ({@link BlockStates#first}), never
 * {@link BlockStates#UNKNOWN}, but for the ones that say otherwise.
 */
public final class BlockEffects {

    /** {@link #property}. */
    static final int FRICTION = 0;
    static final int SPEED = 1;
    static final int JUMP = 2;
    /** {@link BlockTable#SLIME}, {@link BlockTable#BED} or 0. */
    static final int BOUNCE = 3;

    private static final int WEB = 30;
    private static final int SOUL_SAND = 88;
    private static final int SLIME_BLOCK = 165;
    private static final int BED_BLOCK = 26;

    private BlockEffects() {
    }

    /** Whether {@code state} is one of the world's table. */
    static boolean tabled(BlockStates w, int state) {
        return state >= BlockTable.FIRST && w.table() != null;
    }

    static boolean water(BlockStates w, int state) {
        if (!tabled(w, state)) {
            return Materials.water(state >>> 4);
        }
        int fluid = w.table().fluid(state);
        return fluid != BlockTable.DRY && (fluid & BlockTable.LAVA) == 0;
    }

    static boolean lava(BlockStates w, int state) {
        return tabled(w, state) ? (w.table().fluid(state) & BlockTable.LAVA) != 0 : Materials.lava(state >>> 4);
    }

    static boolean liquid(BlockStates w, int state) {
        return tabled(w, state) ? w.table().fluid(state) != BlockTable.DRY
                : Materials.water(state >>> 4) || Materials.lava(state >>> 4);
    }

    /** One state, known: not {@link BlockStates#UNKNOWN}, not one of two ({@link BlockStates#twoStates}). */
    static boolean one(int state) {
        return state >>> 13 == 0;
    }

    /** It changes a player's vertical motion: a liquid, cobweb, ladder, vine, slime, bed, piston and the like. */
    static boolean moves(BlockStates w, int state) {
        return tabled(w, state) ? w.table().kind(state) != 0 || w.table().is(state, BlockTable.CLIMBABLE)
                || w.table().fluid(state) != BlockTable.DRY : OpenHeight.MOVES[state >>> 4];
    }

    /** It {@link #moves} only a player who falls onto it. */
    static boolean bounces(BlockStates w, int state) {
        if (tabled(w, state)) {
            return property(w, state, BOUNCE) != 0;
        }
        return state >>> 4 == SLIME_BLOCK || state >>> 4 == BED_BLOCK;
    }

    /** Whether a tick that reached the block (a ladder, slime) leaves another motion than one that did not. */
    static boolean lifts(BlockStates w, int state) {
        return tabled(w, state) ? moves(w, state) && w.table().fluid(state) == BlockTable.DRY
                : Materials.ladder(state >>> 4) || state >>> 4 == SLIME_BLOCK;
    }

    /** Any state, two or none known as well: a liquid that may be there (1.8's, not when it is one of two). */
    public static boolean mayBeLiquid(BlockStates w, int state) {
        if (w.table() == null) {
            int id = state >>> 4;
            return state == BlockStates.UNKNOWN || id >= 8 && id <= 11;
        }
        return state == BlockStates.UNKNOWN || liquid(w, BlockStates.first(state))
                || BlockStates.twoStates(state) && liquid(w, BlockStates.second(state));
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

    /** {@link BlockTable#kind}: of 1.8's blocks only the cobweb and slime have one. */
    static int kind(BlockStates w, int state) {
        if (tabled(w, state)) {
            return w.table().kind(state);
        }
        int id = state >>> 4;
        return id == WEB ? BlockTable.COBWEB : id == SLIME_BLOCK ? BlockTable.SLIME : 0;
    }

    /** Whether a player inside is held or carried ({@link InsideWalk}). */
    static boolean actsInside(BlockStates w, int state) {
        int kind = kind(w, state);
        return kind == BlockTable.COBWEB || kind == BlockTable.BERRY_BUSH || kind == BlockTable.POWDER_SNOW
                || kind == BlockTable.HONEY || kind == BlockTable.BUBBLES_UP || kind == BlockTable.BUBBLES_DOWN;
    }

    /** Any state, two or none known as well: one that holds a player, as far as it is known. */
    static boolean mayStick(BlockStates w, int state) {
        return state != BlockStates.UNKNOWN && (sticks(w, BlockStates.first(state))
                || (state & BlockStates.OR_STATE) != 0 && w.table() != null && sticks(w, BlockStates.second(state)));
    }

    private static boolean sticks(BlockStates w, int state) {
        int kind = kind(w, state);
        return kind == BlockTable.COBWEB || kind == BlockTable.BERRY_BUSH || kind == BlockTable.POWDER_SNOW;
    }

    /** What the block a player stands on gives: how it slides, slows its walk and its jump, and throws it back. */
    static float property(BlockStates w, int state, int property) {
        if (tabled(w, state)) {
            BlockTable table = w.table();
            switch (property) {
                case FRICTION:
                    return table.friction(state);
                case SPEED:
                    return table.speed(state);
                case JUMP:
                    return table.jump(state);
                default:
                    int kind = table.kind(state);
                    return kind == BlockTable.SLIME || kind == BlockTable.BED ? kind : 0;
            }
        }
        int id = state >>> 4;
        switch (property) {
            case FRICTION:
                return Materials.slipperiness(id);
            case SPEED:
                return id == SOUL_SAND && w.protocol() >= Protocols.V1_15 ? 0.4F : 1.0F;
            case JUMP:
                return 1.0F;
            default:
                return id == SLIME_BLOCK ? BlockTable.SLIME : 0;
        }
    }

    /** {@code BlockTags.CLIMBABLE}. */
    static boolean climbable(BlockStates w, int state) {
        return tabled(w, state) ? w.table().is(state, BlockTable.CLIMBABLE) : Materials.ladder(state >>> 4);
    }

    /**
     * {@code LivingEntity.onClimbable} for {@code state} at the feet, {@code x, y, z}: a ladder or vine, or an open
     * trapdoor over a ladder that faces its way (a table's only). With a block below that is not known: not one, asked
     * by {@link #climbsUnsure}.
     */
    static boolean climbs(BlockStates w, int state, int x, int y, int z) {
        if (!tabled(w, state)) {
            return Materials.ladder(state >>> 4);
        }
        BlockTable table = w.table();
        if (table.is(state, BlockTable.CLIMBABLE)) {
            return true;
        }
        if (table.kind(state) != BlockTable.TRAPDOOR_OPEN) {
            return false;
        }
        int below = w.state(x, y - 1, z);
        return below != BlockStates.UNKNOWN && ladderFor(table, state, BlockStates.first(below));
    }

    /** {@code BlockTags.CAN_GLIDE_THROUGH}: all that is climbed but ladders and scaffolding. */
    static boolean vine(BlockStates w, int state) {
        return tabled(w, state) && w.table().is(state, BlockTable.CLIMBABLE) && w.table().kind(state) == 0;
    }

    /** Whether {@link #climbs} depends on a block below that is not known. */
    static boolean climbsUnsure(BlockStates w, int state, int x, int y, int z) {
        if (!tabled(w, state) || w.table().kind(state) != BlockTable.TRAPDOOR_OPEN) {
            return false;
        }
        int below = w.state(x, y - 1, z);
        return below == BlockStates.UNKNOWN || BlockStates.twoStates(below)
                && ladderFor(w.table(), state, BlockStates.first(below))
                != ladderFor(w.table(), state, BlockStates.second(below));
    }

    private static boolean ladderFor(BlockTable table, int trapdoor, int below) {
        return BlockTable.holds(below) && table.kind(below) == BlockTable.LADDER
                && table.facing(below) == table.facing(trapdoor);
    }

    /** Might be climbed, with some block below it or in some boots: what a search near the player must not leave out. */
    static boolean mayClimb(BlockStates w, int state) {
        if (!tabled(w, state)) {
            return Materials.ladder(state >>> 4);
        }
        int kind = w.table().kind(state);
        return w.table().is(state, BlockTable.CLIMBABLE) || kind == BlockTable.TRAPDOOR_OPEN
                || kind == BlockTable.POWDER_SNOW;
    }

    /** A full cube to stand on. */
    static boolean fullCube(BlockStates w, int state) {
        return tabled(w, state) ? w.table().fullCube(state) : BlockShapes.fullCube(state >>> 4, w.protocol());
    }

    /** A full cube with the default friction (0.6) and no other effect: any mix of them is the same floor. */
    static boolean plainFloor(BlockStates w, int state) {
        return tabled(w, state) ? w.table().is(state, BlockTable.PLAIN)
                : Surroundings.PLAIN_FLOOR[state >>> 4] && BlockShapes.fullCube(state >>> 4, w.protocol());
    }

    /** Nothing to a player that passes through it. */
    static boolean open(BlockStates w, int state) {
        return tabled(w, state) ? w.table().is(state, BlockTable.OPEN) : Surroundings.OPEN[state >>> 4];
    }
}
