package com.rajozost.anticheat.live;

import java.util.ArrayList;
import java.util.List;

/** What an X-ray module makes of the blocks a client has: every diamond ore, or only those with an open side. */
final class XrayView {

    private static final int[][] SIDES = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};

    private final ModernWorld world;

    XrayView(ModernWorld world) {
        this.world = world;
    }

    /** {x, y, z} of each within {@code around} blocks. */
    List<int[]> ores(int x, int y, int z, int around, boolean exposedOnly) {
        List<int[]> found = new ArrayList<>();
        for (int bx = x - around; bx <= x + around; bx++) {
            for (int bz = z - around; bz <= z + around; bz++) {
                for (int by = y - around; by <= y + around; by++) {
                    if (diamond(bx, by, bz) && (!exposedOnly || exposed(bx, by, bz))) {
                        found.add(new int[] {bx, by, bz});
                    }
                }
            }
        }
        return found;
    }

    boolean diamond(int x, int y, int z) {
        return world.loaded(x, z) && world.name(world.state(x, y, z)).endsWith("diamond_ore");
    }

    private boolean exposed(int x, int y, int z) {
        for (int[] side : SIDES) {
            if (world.open(world.state(x + side[0], y + side[1], z + side[2]))) {
                return true;
            }
        }
        return false;
    }
}
