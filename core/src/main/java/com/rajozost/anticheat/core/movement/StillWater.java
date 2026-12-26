package com.rajozost.anticheat.core.movement;

/** Whether water could push something the client moves itself (a boat: {@code Entity.handleWaterMovement}). */
public final class StillWater {

    /** Cells {@link #still} looks at most. */
    private static final int MAX_STILL = 256;

    private StillWater() {
    }

    /** No water that flows ({@code BlockLiquid.getFlowVector} is not 0) in the box, and nothing there is unknown. */
    public static boolean still(BlockStates w, double minX, double minY, double minZ, double maxX, double maxY,
                                double maxZ) {
        if (!((maxX - minX) * (maxY - minY) * (maxZ - minZ) < MAX_STILL)) {
            return false;
        }
        int x0 = PlayerPhysics.floor(minX);
        int x1 = PlayerPhysics.floor(maxX);
        int y0 = PlayerPhysics.floor(minY);
        int y1 = PlayerPhysics.floor(maxY);
        int z0 = PlayerPhysics.floor(minZ);
        int z1 = PlayerPhysics.floor(maxZ);
        if ((long) (x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) > MAX_STILL) {
            return false;
        }
        for (int x = x0; x <= x1; x++) {
            for (int y = y0; y <= y1; y++) {
                for (int z = z0; z <= z1; z++) {
                    int s = w.state(x, y, z);
                    if (s < 0 || BlockStates.twoStates(s) || Materials.water(s >>> 4) && ((s & 15) != 0
                            || flowsTo(w, x + 1, y, z) || flowsTo(w, x - 1, y, z) || flowsTo(w, x, y, z + 1)
                            || flowsTo(w, x, y, z - 1))) {
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /** Water beside still water: it flows there if it is lower there, or over an edge onto water. */
    private static boolean flowsTo(BlockStates w, int x, int y, int z) {
        int s = w.state(x, y, z);
        if (s < 0 || BlockStates.twoStates(s)) {
            return true;
        }
        if (Materials.water(s >>> 4)) {
            return (s & 15) != 0;
        }
        int below = w.state(x, y - 1, z);
        return below < 0 || BlockStates.twoStates(below) || Materials.water(below >>> 4);
    }
}
