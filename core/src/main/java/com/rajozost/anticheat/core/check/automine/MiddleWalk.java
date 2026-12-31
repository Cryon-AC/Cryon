package com.rajozost.anticheat.core.check.automine;

/**
 * AutoMineE: a player who walks and whose every new yaw goes exactly to the middle of a block beside the one it stands
 * in, worked out from where the last tick left it. Software that follows a path turns to its next block that way; a
 * hand's look meets one of the eight middles to a tenth of a degree about once in 200 turns. A look that already went to
 * one before it turned says nothing: a player put down in the middle of a block, facing the next one, has that.
 *
 * <p>Judged in windows of {@value #WINDOW} turns while walking, one after another. No allocation.
 */
final class MiddleWalk {

    /** {@link #tick}: no window ended. */
    static final int NONE = 0;
    static final int FREE = 1;
    static final int LED = 2;

    static final int WINDOW = 10;
    static final int EXACT = 8;
    /** The sine of a tenth of a degree: half a mouse step at the default sensitivity is 0.075. */
    private static final double MOST_SINE = Math.sin(Math.toRadians(0.1D));
    /** Walking: blocks in a tick. Farther is a teleport of the client's own. */
    private static final double LEAST_MOVE = 0.05D;
    private static final double MOST_MOVE = 2.0D;

    private boolean known;
    private double x;
    private double z;
    private float yaw;
    /** The last tick walked too, so its position was sent as it is. */
    private boolean walked;
    private int turns;
    private int exact;
    private int lastExact;

    void lookSet() {
        known = false;
    }

    int tick(double toX, double toZ, float toYaw) {
        double fromX = x;
        double fromZ = z;
        float fromYaw = yaw;
        boolean turned = known && toYaw != yaw;
        double moved = known ? Math.hypot(toX - fromX, toZ - fromZ) : 0.0D;
        boolean walks = moved >= LEAST_MOVE && moved <= MOST_MOVE;
        boolean judged = turned && walks && walked;
        x = toX;
        z = toZ;
        yaw = toYaw;
        known = true;
        walked = walks;
        if (!judged || toMiddle(fromX, fromZ, fromYaw)) {
            return NONE;
        }
        if (toMiddle(fromX, fromZ, toYaw)) {
            exact++;
        }
        if (++turns < WINDOW) {
            return NONE;
        }
        lastExact = exact;
        turns = 0;
        exact = 0;
        return lastExact >= EXACT ? LED : FREE;
    }

    private static boolean toMiddle(double fromX, double fromZ, float yaw) {
        double angle = Math.toRadians(yaw);
        double lookX = -Math.sin(angle);
        double lookZ = Math.cos(angle);
        double middleX = Math.floor(fromX) + 0.5D - fromX;
        double middleZ = Math.floor(fromZ) + 0.5D - fromZ;
        for (int i = -1; i <= 1; i++) {
            for (int k = -1; k <= 1; k++) {
                double dx = middleX + i;
                double dz = middleZ + k;
                double across = lookX * dz - lookZ * dx;
                if ((i != 0 || k != 0) && lookX * dx + lookZ * dz > 0.0D
                        && across * across <= MOST_SINE * MOST_SINE * (dx * dx + dz * dz)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Of the {@value #WINDOW} turns of the last window. */
    int exact() {
        return lastExact;
    }
}
