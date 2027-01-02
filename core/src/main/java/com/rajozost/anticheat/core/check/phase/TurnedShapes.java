package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.version.Protocols;

/**
 * Main thread: chests and anvils that turn around a client of 1.8 or older. All of a kind have the shape of the one it
 * looked at last ({@link BlockStates#sharedBounds}): who stands in the part only another shape has and looks from that
 * one to this is inside it, and walks on.
 */
final class TurnedShapes {
    private static final int CHEST = 54;
    private static final int ANVIL = 145;
    private static final int TRAPPED_CHEST = 146;
    /** As far as the client reaches from where it stands beside the block, and the way it may have gone since. */
    static final int SIDE = 6;
    private static final int UP = 5;

    private TurnedShapes() {
    }

    /** How high the block is if its kind turns, else 0. */
    static double height(BlockStates states, int state) {
        int id = state >>> 4;
        if (state <= 0 || id != ANVIL && id != CHEST && id != TRAPPED_CHEST
                || Protocols.newerThan18(states.protocol())) {
            return 0.0D;
        }
        return id == ANVIL ? 1.0D : 0.875D;
    }

    /**
     * True if one of the same kind with another shape is near enough to have been the last one looked at, also one the
     * client may have ({@link BlockStates#twoStates}): it has the chest it placed before the server answers.
     */
    static boolean anotherNear(BlockStates states, int bx, int by, int bz) {
        int id = states.state(bx, by, bz) >>> 4;
        int own = variants(states, bx, by, bz, id);
        if ((own & own - 1) != 0) {
            return true;
        }
        for (int y = by - UP; y <= by + UP; y++) {
            for (int z = bz - SIDE; z <= bz + SIDE; z++) {
                for (int x = bx - SIDE; x <= bx + SIDE; x++) {
                    if (count(states.state(x, y, z), id) > 0 && variants(states, x, y, z, id) != own) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** True if a teleport put the client into the shape the block has when it is looked at itself. */
    static boolean putInto(Reference from, BlockStates states, int bx, int by, int bz, double height) {
        int v = Integer.numberOfTrailingZeros(variants(states, bx, by, bz, states.state(bx, by, bz) >>> 4));
        if (height == 1.0D) {
            double x = v == 1 ? 0.0D : 0.125D;
            double z = 0.125D - x;
            return from.putInto(bx + x, by, bz + z, bx + 1.0D - x, by + height, bz + 1.0D - z);
        }
        return from.putInto(bx + (v == 3 ? 0.0D : 0.0625D), by, bz + (v == 1 ? 0.0D : 0.0625D),
                bx + (v == 4 ? 1.0D : 0.9375D), by + height, bz + (v == 2 ? 1.0D : 0.9375D));
    }

    /**
     * The shapes the block may have, a bit each: an anvil's axis, or the side a chest joins another on (as {@code
     * BlockChest.setBlockBoundsBasedOnState}), 0 for none.
     */
    private static int variants(BlockStates states, int x, int y, int z, int id) {
        if (id == ANVIL) {
            int state = states.state(x, y, z);
            int second = second(state);
            return (BlockStates.first(state) >>> 4 == id ? 1 << (state & 1) : 0)
                    | (second >>> 4 == id ? 1 << (second & 1) : 0);
        }
        int found = 0;
        for (int side = 1; side <= 4; side++) {
            int beside = count(states.state(side == 3 ? x - 1 : side == 4 ? x + 1 : x, y,
                    side == 1 ? z - 1 : side == 2 ? z + 1 : z), id);
            if (beside > 0) {
                found |= 1 << side;
            }
            if (beside == 2) {
                return found;
            }
        }
        return found | 1;
    }

    /** In how many of the two states the client may have there it is one: 2 if it certainly is. */
    private static int count(int state, int id) {
        return state <= 0 ? 0 : (BlockStates.first(state) >>> 4 == id ? 1 : 0) + (second(state) >>> 4 == id ? 1 : 0);
    }

    private static int second(int state) {
        return BlockStates.twoStates(state) ? BlockStates.second(state) : state;
    }
}
