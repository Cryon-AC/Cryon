package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * Whether a 1.13+ client can have had its swimming pose (eye 0.4, box 0.6 high) where it attacked, from the blocks
 * around it: its packets do not say (docs/CLIENT-1.9.md). The pose an attack is picked with was set in the tick before,
 * in two cases:
 * <ul>
 *   <li>Swimming ({@code Entity.updateSwimming}): sprinting and in water at the start of that tick, so where the client
 *       stood a tick earlier still: water within {@link #TICK_MOVE} of the attack's position.</li>
 *   <li>Crawling: no room for a higher box where it stood at the end of that tick, the attack's position (1.14+
 *       {@code Player.updatePlayerPose}: not even the crouching one, 1.5; 1.13 {@code EntityPlayer.updateSize}: a client
 *       that swam into a gap stays 0.6 high until its 1.8 box fits). The swimming box always has room, so what is in the
 *       way is higher than 0.6 above its feet.</li>
 * </ul>
 */
public final class SwimPose {

    /** What a cell holds on the client. */
    public interface Cells {
        /** One of {@link #OPEN}, {@link #WATER}, {@link #SOLID} and {@link #UNSURE}. */
        int at(int x, int y, int z);
    }

    /** No water, and no part of a collision box that could be over a standing player's feet. */
    public static final int OPEN = 0;
    public static final int WATER = 1;
    /** Has, or may have, a collision box. */
    public static final int SOLID = 2;
    /** The client may show another block than the server has. */
    public static final int UNSURE = 3;

    /** The farthest a client moves on an axis in a tick that starts in water, with currents and knockback. */
    static final double TICK_MOVE = 1.0D;
    private static final double SWIMMING_HEIGHT = 0.6D;
    /** A box touching a block's face does not collide with it. */
    private static final double TOUCH = 1.0E-4D;

    private SwimPose() {
    }

    /** {@code x, y, z}: the attacker's feet, as its last position packet before the attack has them. */
    public static boolean possible(double x, double y, double z, Cells cells) {
        double reach = Aabb.PLAYER_HALF_WIDTH + TICK_MOVE;
        int minX = floor(x - reach);
        int maxX = floor(x + reach);
        int minZ = floor(z - reach);
        int maxZ = floor(z + reach);
        int minY = Math.max(0, floor(y - TICK_MOVE));
        int maxY = Math.min(255, floor(y + Aabb.PLAYER_HEIGHT + TICK_MOVE));
        double half = Aabb.PLAYER_HALF_WIDTH - TOUCH;
        int bodyMinX = floor(x - half);
        int bodyMaxX = floor(x + half);
        int bodyMinZ = floor(z - half);
        int bodyMaxZ = floor(z + half);
        int headMinY = floor(y + SWIMMING_HEIGHT + TOUCH);
        int headMaxY = floor(y + Aabb.PLAYER_HEIGHT - TOUCH);
        for (int by = minY; by <= maxY; by++) {
            for (int bx = minX; bx <= maxX; bx++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    int cell = cells.at(bx, by, bz);
                    if (cell == WATER || cell == UNSURE) {
                        return true;
                    }
                    if (cell == SOLID && by >= headMinY && by <= headMaxY && bx >= bodyMinX && bx <= bodyMaxX
                            && bz >= bodyMinZ && bz <= bodyMaxZ) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }
}
