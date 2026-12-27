package com.rajozost.anticheat.core.movement;

/** The cells a client's piston moves changed, over the world it had. Fixed capacity, no allocation. */
final class MovedCells {

    /** Cells the moves changed at once. */
    private static final int MAX_CELLS = 64;

    private final int[] cx = new int[MAX_CELLS];
    private final int[] cy = new int[MAX_CELLS];
    private final int[] cz = new int[MAX_CELLS];
    final int[] state = new int[MAX_CELLS];
    int count;
    private int minX;
    private int minY;
    private int minZ;
    private int maxX;
    private int maxY;
    private int maxZ;

    void copyFrom(MovedCells o) {
        count = o.count;
        System.arraycopy(o.cx, 0, cx, 0, count);
        System.arraycopy(o.cy, 0, cy, 0, count);
        System.arraycopy(o.cz, 0, cz, 0, count);
        System.arraycopy(o.state, 0, state, 0, count);
        minX = o.minX;
        minY = o.minY;
        minZ = o.minZ;
        maxX = o.maxX;
        maxY = o.maxY;
        maxZ = o.maxZ;
    }

    /** The same cells with the same states, in the same order. */
    boolean sameAs(MovedCells o) {
        if (count != o.count) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (cx[i] != o.cx[i] || cy[i] != o.cy[i] || cz[i] != o.cz[i] || state[i] != o.state[i]) {
                return false;
            }
        }
        return true;
    }

    /** The index of this cell, -1 if no move changed it. */
    int find(int x, int y, int z) {
        if (count > 0 && x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ) {
            for (int i = count - 1; i >= 0; i--) {
                if (cx[i] == x && cy[i] == y && cz[i] == z) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** Makes the cell hold {@code state}. False if there is no room. */
    boolean set(int x, int y, int z, int state) {
        for (int i = 0; i < count; i++) {
            if (cx[i] == x && cy[i] == y && cz[i] == z) {
                this.state[i] = state;
                return true;
            }
        }
        if (count == MAX_CELLS) {
            return false;
        }
        if (count == 0) {
            minX = maxX = x;
            minY = maxY = y;
            minZ = maxZ = z;
        } else {
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        cx[count] = x;
        cy[count] = y;
        cz[count] = z;
        this.state[count] = state;
        count++;
        return true;
    }
}
