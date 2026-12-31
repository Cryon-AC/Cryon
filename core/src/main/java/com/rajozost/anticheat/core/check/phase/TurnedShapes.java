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

    /** True if one of the same kind with another shape is near enough to have been the last one looked at. */
    static boolean anotherNear(BlockStates states, int bx, int by, int bz) {
        int id = states.state(bx, by, bz) >>> 4;
        int own = variant(states, bx, by, bz);
        for (int y = by - UP; y <= by + UP; y++) {
            for (int z = bz - SIDE; z <= bz + SIDE; z++) {
                for (int x = bx - SIDE; x <= bx + SIDE; x++) {
                    int state = states.state(x, y, z);
                    if (state > 0 && state >>> 4 == id && variant(states, x, y, z) != own) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** True if a teleport put the client into the shape the block has when it is looked at itself. */
    static boolean putInto(Reference from, BlockStates states, int bx, int by, int bz, double height) {
        int v = variant(states, bx, by, bz);
        if (height == 1.0D) {
            double x = v == 1 ? 0.0D : 0.125D;
            double z = 0.125D - x;
            return from.putInto(bx + x, by, bz + z, bx + 1.0D - x, by + height, bz + 1.0D - z);
        }
        return from.putInto(bx + (v == 3 ? 0.0D : 0.0625D), by, bz + (v == 1 ? 0.0D : 0.0625D),
                bx + (v == 4 ? 1.0D : 0.9375D), by + height, bz + (v == 2 ? 1.0D : 0.9375D));
    }

    /** An anvil's axis, or the side a chest joins another on (as {@code BlockChest.setBlockBoundsBasedOnState}). */
    private static int variant(BlockStates states, int x, int y, int z) {
        int state = states.state(x, y, z);
        int id = state >>> 4;
        if (id == ANVIL) {
            return state & 1;
        }
        return is(states.state(x, y, z - 1), id) ? 1 : is(states.state(x, y, z + 1), id) ? 2
                : is(states.state(x - 1, y, z), id) ? 3 : is(states.state(x + 1, y, z), id) ? 4 : 0;
    }

    private static boolean is(int state, int id) {
        return state > 0 && state >>> 4 == id;
    }
}
