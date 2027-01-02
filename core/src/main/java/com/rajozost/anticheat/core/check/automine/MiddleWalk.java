package com.rajozost.anticheat.core.check.automine;

import com.rajozost.anticheat.geometry.VanillaMath;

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
    /**
     * By the client's sine table a look is off by less than 0.01 degrees: a step of the table, and the rounding of a yaw of
     * up to {@link #MOST_ROUGH}. One that is not within this by the table needs no better sine.
     */
    private static final double ROUGH_SINE = Math.sin(Math.toRadians(0.12D));
    private static final float MOST_ROUGH = 10_000.0F;
    private static final float RADIANS = (float) Math.PI / 180.0F;
    /** Walking: blocks in a tick, squared. Farther than two is a teleport of the client's own. */
    private static final double LEAST_MOVE_SQ = 0.05D * 0.05D;
    private static final double MOST_MOVE_SQ = 2.0D * 2.0D;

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
        double movedSq = (toX - fromX) * (toX - fromX) + (toZ - fromZ) * (toZ - fromZ);
        boolean walks = known && movedSq >= LEAST_MOVE_SQ && movedSq <= MOST_MOVE_SQ;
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
        float rough = yaw * RADIANS;
        if (Math.abs(yaw) <= MOST_ROUGH
                && !toMiddle(fromX, fromZ, -VanillaMath.sin(rough), VanillaMath.cos(rough), ROUGH_SINE)) {
            return false;
        }
        double angle = Math.toRadians(yaw);
        return toMiddle(fromX, fromZ, -Math.sin(angle), Math.cos(angle), MOST_SINE);
    }

    private static boolean toMiddle(double fromX, double fromZ, double lookX, double lookZ, double mostSine) {
        double middleX = Math.floor(fromX) + 0.5D - fromX;
        double middleZ = Math.floor(fromZ) + 0.5D - fromZ;
        for (int i = -1; i <= 1; i++) {
            for (int k = -1; k <= 1; k++) {
                double dx = middleX + i;
                double dz = middleZ + k;
                double across = lookX * dz - lookZ * dx;
                if ((i != 0 || k != 0) && lookX * dx + lookZ * dz > 0.0D
                        && across * across <= mostSine * mostSine * (dx * dx + dz * dz)) {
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
