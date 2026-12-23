package com.rajozost.anticheat.core.version;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * Whether a 1.9+ client can have had a lower pose than its packets say where it attacked or clicked a block, from the
 * blocks around it (docs/CLIENT-1.9.md): the swimming one (1.13+, eye 0.4, box 0.6 high) or the crouching one without the
 * shift key (eye 1.27, box 1.5; up to 1.13.2 1.54 and 1.65). The pose a click is picked with was set in the tick before,
 * in two cases:
 * <ul>
 *   <li>Swimming ({@code Entity.updateSwimming}): sprinting and in water at the start of that tick, so where the client
 *       stood a tick earlier still: water within {@link #TICK_MOVE} of the attack's position.</li>
 *   <li>Crawling: no room for a higher box where it stood at the end of that tick, the attack's position (1.14+
 *       {@code Player.updatePlayerPose}: not even the crouching one, 1.5; 1.13 {@code EntityPlayer.updateSize}: a client
 *       that swam into a gap stays 0.6 high until its 1.8 box fits). The swimming box always has room, so what is in the
 *       way is higher than 0.6 above its feet. Where only the 1.8 box has no room a 1.14+ client crouches, and a
 *       1.9-1.13.2 one that sneaked in keeps that box and its eye after the shift key.</li>
 * </ul>
 */
public final class SwimPose {

    /** What a cell holds on the client. */
    public interface Cells {
        /** One of {@link #OPEN}, {@link #WATER}, {@link #SOLID}, {@link #UNSURE} and {@link #FULL}. */
        int at(int x, int y, int z);
    }

    /** No water, and no part of a collision box that could be over a standing player's feet. */
    public static final int OPEN = 0;
    public static final int WATER = 1;
    /** Has, or may have, a collision box. */
    public static final int SOLID = 2;
    /** The client may show another block than the server has. */
    public static final int UNSURE = 3;
    /** Its collision box fills the whole cell: solid, and no part of a player's box is in there. */
    public static final int FULL = 4;

    /** The lowest pose the client can have had: the one its packets say. */
    public static final int OWN = 0;
    /** Also the crouching one, without the shift key. */
    public static final int CROUCHED = 1;
    /** Also the swimming one. */
    public static final int LYING = 2;

    /** The farthest a client moves on an axis in a tick that starts in water, with currents and knockback. */
    static final double TICK_MOVE = 1.0D;
    private static final double SWIMMING_HEIGHT = 0.6D;
    private static final double CROUCHING_HEIGHT = 1.5D;
    /** A box touching a block's face does not collide with it. */
    private static final double TOUCH = 1.0E-4D;

    private SwimPose() {
    }

    /** {@code x, y, z}: the attacker's feet, as its last position packet before the attack has them. */
    public static boolean possible(double x, double y, double z, Cells cells) {
        return lowest(x, y, z, true, 0.0D, cells) != OWN;
    }

    /**
     * {@link #OWN}, {@link #CROUCHED} or {@link #LYING}. {@code x, y, z}: the feet, as the last position packet before the
     * click has them, at most {@code slack} off; {@code maySwim}: the client may sprint, so water counts too. Where only
     * the slack takes the box into a column that is full beside its feet, that is a wall and nothing above it a ceiling.
     */
    public static int lowest(double x, double y, double z, boolean maySwim, double slack, Cells cells) {
        double half = Aabb.PLAYER_HALF_WIDTH - TOUCH + slack;
        int bodyMinX = floor(x - half);
        int bodyMaxX = floor(x + half);
        int bodyMinZ = floor(z - half);
        int bodyMaxZ = floor(z + half);
        int headMinY = Math.max(0, floor(y + SWIMMING_HEIGHT + TOUCH - slack));
        int headMaxY = Math.min(255, floor(y + Aabb.PLAYER_HEIGHT - TOUCH + slack));
        // Without the slack: it stands on a floor or under a ceiling, so its height is known.
        double crouched = y + CROUCHING_HEIGHT - TOUCH;
        int lowest = OWN;
        for (int bx = bodyMinX; bx <= bodyMaxX; bx++) {
            for (int bz = bodyMinZ; bz <= bodyMaxZ; bz++) {
                if (slack > 0.0D && !(reaches(x, bx) && reaches(z, bz)) && wall(bx, bz, y, slack, cells)) {
                    continue;
                }
                for (int by = headMinY; by <= headMaxY; by++) {
                    int cell = cells.at(bx, by, bz);
                    if (cell == SOLID || cell == UNSURE || cell == FULL) {
                        if (by < crouched) {
                            return LYING;
                        }
                        lowest = CROUCHED;
                        break;
                    }
                }
            }
        }
        return maySwim && water(x, y, z, cells) ? LYING : lowest;
    }

    /** Whether the box around {@code at} reaches into cell {@code cell} on that axis without any slack. */
    private static boolean reaches(double at, int cell) {
        return at + Aabb.PLAYER_HALF_WIDTH - TOUCH > cell && at - Aabb.PLAYER_HALF_WIDTH + TOUCH < cell + 1;
    }

    /** Whether the lowest pose's box, up to {@code slack} higher or lower, is inside a full block of that column. */
    private static boolean wall(int bx, int bz, double y, double slack, Cells cells) {
        int top = Math.min(255, floor(y + SWIMMING_HEIGHT - TOUCH - slack));
        for (int by = Math.max(0, floor(y + TOUCH + slack)); by <= top; by++) {
            if (cells.at(bx, by, bz) == FULL) {
                return true;
            }
        }
        return false;
    }

    /** Whether the client may have been in water a tick before. */
    private static boolean water(double x, double y, double z, Cells cells) {
        double reach = Aabb.PLAYER_HALF_WIDTH + TICK_MOVE;
        int minX = floor(x - reach);
        int maxX = floor(x + reach);
        int minZ = floor(z - reach);
        int maxZ = floor(z + reach);
        int minY = Math.max(0, floor(y - TICK_MOVE));
        int maxY = Math.min(255, floor(y + Aabb.PLAYER_HEIGHT + TICK_MOVE));
        for (int by = minY; by <= maxY; by++) {
            for (int bx = minX; bx <= maxX; bx++) {
                for (int bz = minZ; bz <= maxZ; bz++) {
                    int cell = cells.at(bx, by, bz);
                    if (cell == WATER || cell == UNSURE) {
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
