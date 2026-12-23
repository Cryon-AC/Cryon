package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;

/** {@link SwimPose} on the blocks of a {@link BlockView}: whether an attack or a click may have been picked from a lower pose. */
public final class LowPose {

    private static final int FLOWING_WATER = 8;
    private static final int WATER = 9;

    private LowPose() {
    }

    /** {@code x, y, z}: the attacker's feet. */
    static boolean possible(BlockView blocks, double x, double y, double z, long ackedSequence) {
        return SwimPose.possible(x, y, z, (bx, by, bz) -> cell(blocks.type(bx, by, bz, ackedSequence), by <= y));
    }

    /** {@link SwimPose#lowest}. {@code x, y, z}: the player's feet. */
    public static int lowest(BlockView blocks, double x, double y, double z, boolean maySwim, double slack,
                             long ackedSequence) {
        return SwimPose.lowest(x, y, z, maySwim, slack,
                (bx, by, bz) -> cell(blocks.type(bx, by, bz, ackedSequence), by <= y));
    }

    private static int cell(int id, boolean feet) {
        if (id < 0) {
            return SwimPose.UNSURE;
        }
        if (id == FLOWING_WATER || id == WATER) {
            return SwimPose.WATER;
        }
        if (BlockShapes.fullCube(id, Protocols.V1_10)) {
            // Farmland is lower on a newer client.
            return SwimPose.FULL;
        }
        return BlockShapes.passable(id) || feet && underfoot(id) ? SwimPose.OPEN : SwimPose.SOLID;
    }

    /**
     * Flat blocks that fill their cell from the bottom: in the cell of the feet the player stands on them (snow layers,
     * repeaters, comparators, lily pads, daylight detectors, carpets).
     */
    private static boolean underfoot(int id) {
        return id == 78 || id == 93 || id == 94 || id == 111 || id == 149 || id == 150 || id == 151 || id == 171
                || id == 178;
    }
}
