package com.rajozost.anticheat.core.check.prediction;

import com.rajozost.anticheat.core.WindowState;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.PlayerPhysics;

/**
 * Main thread: whether a nether portal closed the client's screen. {@code EntityPlayerSP.onLivingUpdate} does it in the
 * tick after a move that ended in one, without a packet, so a proven window stays open for the server.
 */
final class PortalScreens {

    private static final int NETHER_PORTAL = 90;
    /** A left-out position's 0.03 and rounding. */
    private static final double REACH = PlayerPhysics.HALF_WIDTH + 0.05D;

    /** The last window proof whose screen a portal closed. */
    private long closed;

    /** The window proven by {@code proof}, in a tick that starts at x, y, z (the last position the client sent). */
    boolean closed(BlockStates world, WindowState window, long proof, double x, double y, double z) {
        if (proof <= closed) {
            return true;
        }
        if (!inPortal(world, x, y, z)) {
            return false;
        }
        closed = proof;
        if (window != null) {
            window.closedByPortal(proof);
        }
        return true;
    }

    private static boolean inPortal(BlockStates world, double x, double y, double z) {
        int maxX = floor(x + REACH);
        int maxY = floor(y + PlayerPhysics.HEIGHT);
        int maxZ = floor(z + REACH);
        for (int bx = floor(x - REACH); bx <= maxX; bx++) {
            for (int bz = floor(z - REACH); bz <= maxZ; bz++) {
                for (int by = floor(y); by <= maxY; by++) {
                    int state = world.state(bx, by, bz);
                    if (state != BlockStates.UNKNOWN && (BlockStates.first(state) >> 4 == NETHER_PORTAL
                            || BlockStates.twoStates(state) && BlockStates.second(state) >> 4 == NETHER_PORTAL)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int floor(double v) {
        return (int) Math.floor(v);
    }
}
