package com.rajozost.anticheat.core.tracking;

/** The server's blocks around a client's last actions, each as it was once the server had handled the action. */
final class ActionResults {

    static final int NOT_KEPT = -3;
    /** How far from the action, in blocks along the axes together. */
    static final int REACH = 2;
    private static final int SIDE = 2 * REACH + 1;
    private static final int KEPT = 16;

    private final int[] action = new int[KEPT];
    private final int[] states = new int[KEPT * SIDE * SIDE * SIDE];

    void keep(ClientBlocks.World world, int number, int x, int y, int z) {
        int slot = number & KEPT - 1;
        action[slot] = number;
        for (int dy = -REACH; dy <= REACH; dy++) {
            for (int dz = -REACH; dz <= REACH; dz++) {
                for (int dx = -REACH; dx <= REACH; dx++) {
                    if (Math.abs(dx) + Math.abs(dy) + Math.abs(dz) <= REACH) {
                        states[index(slot, dx, dy, dz)] = world.state(x + dx, y + dy, z + dz);
                    }
                }
            }
        }
    }

    /** The state so far from the action, {@link #NOT_KEPT} if there were too many since. */
    int at(int number, int dx, int dy, int dz) {
        int slot = number & KEPT - 1;
        return action[slot] == number ? states[index(slot, dx, dy, dz)] : NOT_KEPT;
    }

    private static int index(int slot, int dx, int dy, int dz) {
        return ((slot * SIDE + dy + REACH) * SIDE + dz + REACH) * SIDE + dx + REACH;
    }
}
