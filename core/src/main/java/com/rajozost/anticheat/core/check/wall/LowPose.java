package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.movement.BlockShapes;

/**
 * Whether a 1.13+ client may have picked from the swimming pose (eye 0.4, box 0.6 high), which only the blocks around it
 * allow: it swims while it sprints in water ({@code Entity.updateSwimming}, decompiled 1.14.4 to 1.21.11), and it lies or
 * crouches where it does not fit upright ({@code Player.updatePlayerPose}). An attack's pose was set at the end of the
 * previous tick, from the water at the position that tick started with, so water counts up to a block beyond the player.
 */
final class LowPose {

    /** More than the client moves in the tick between the water test and the reported position. */
    private static final double WATER_MARGIN = 1.0D;
    private static final double HALF_WIDTH = 0.3D;
    /** More than the eye may be from the reported position (the release's movement threshold). */
    private static final double POSITION_SLACK = 0.04D;
    private static final double LYING = 0.6D;
    private static final double STANDING = 1.8D;
    private static final int FLOWING_WATER = 8;
    private static final int WATER = 9;

    private LowPose() {
    }

    /**
     * True unless every block near the feet position {@code x, y, z} is known, none is water and none may be in the way
     * of a standing player.
     */
    static boolean possible(BlockView blocks, double x, double y, double z, long ackedSequence) {
        double side = HALF_WIDTH + WATER_MARGIN;
        int x1 = (int) Math.floor(x + side);
        int y1 = (int) Math.floor(y + STANDING + WATER_MARGIN);
        int z1 = (int) Math.floor(z + side);
        for (int by = (int) Math.floor(y - WATER_MARGIN); by <= y1; by++) {
            boolean body = by + 1 > y + LYING && by < y + STANDING;
            for (int bx = (int) Math.floor(x - side); bx <= x1; bx++) {
                boolean bodyX = body && overlaps(bx, x);
                for (int bz = (int) Math.floor(z - side); bz <= z1; bz++) {
                    int id = blocks.type(bx, by, bz, ackedSequence);
                    if (id < 0 || id == FLOWING_WATER || id == WATER) {
                        return true;
                    }
                    if (id != 0 && bodyX && overlaps(bz, z) && !BlockShapes.passable(id)
                            && !(by <= y + POSITION_SLACK && underfoot(id))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean overlaps(int cell, double at) {
        return cell + 1 > at - HALF_WIDTH - POSITION_SLACK && cell < at + HALF_WIDTH + POSITION_SLACK;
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
