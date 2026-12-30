package com.rajozost.anticheat.core.tracking;

/**
 * Whether a 1.9+ client that skips idle ticks can have run a tick without a flying packet right before one that moved
 * it this far. Such a client ({@code LocalPlayer.sendPosition}) leaves a tick's packet out only when the tick neither
 * turned it nor moved it more than the movement threshold (0.03; 0.0002 from 1.18.2) from the position it sent last,
 * nor changed its ground state. So every tick it left out ended within that threshold of the last sent position, and
 * the tick after it starts nearly at rest: its horizontal move is at most
 * <ul>
 *   <li>the threshold (where in that ball the skipped tick ended),</li>
 *   <li>{@link #CARRIED}: the speed the skipped ticks carried in (each moved at most twice the threshold, kept by at
 *       most ice's friction; a sneak back-off at an edge keeps less),</li>
 *   <li>one tick of input: the movement-speed attribute (base, modifiers and potions from the server's last
 *       {@code S20}s) sprinting, times the input's 0.98 and the ground factor (1 on normal blocks, less on ice, slime,
 *       in water and in the air),</li>
 *   <li>{@link #SPRINT_JUMP} if the tick may have been a sprint jump: it went up, or it stayed level with a block bottom
 *       exactly at head height ({@link #ceilingAtHead}: a jump into such a ceiling does not lift the player),</li>
 *   <li>{@link #FLOW} for flowing water, and {@link #PUSH} for every entity close enough to push the player.</li>
 * </ul>
 * A larger horizontal move proves that no tick was left out before this packet, unless the server moved the player
 * (velocity, explosion, teleport, death, respawn) since it sent the last position, or it may ride or fly. A client
 * that leaves packets out while it moves does what no vanilla client does, so the entity view follows its ticks as
 * if it had sent them all: its hits are judged against the entities a vanilla client sending these packets shows.
 * Not covered: a piston moving an idle player in the tick after a skipped one (the client moves it on its own).
 */
public final class IdleSkips {

    /** Speed carried into the tick after skipped ones: twice the 0.03 threshold kept by ice (0.98 * 0.91), rounded up. */
    static final double CARRIED = 0.06D;
    /** {@code LivingEntity.jumpFromGround} while sprinting. */
    static final double SPRINT_JUMP = 0.2D;
    /** Flowing water ({@code Entity.updateFluidHeightAndDoFluidPushing}: 0.014 per tick), with margin. */
    static final double FLOW = 0.02D;
    /** One pushing entity ({@code Entity.push}: at most 0.05 on each horizontal axis). */
    static final double PUSH = 0.0708D;
    /** {@link #maxMoveAfterSkip} is at least this for any client: a cheap first look at a move. */
    public static final double LEAST = CARRIED + FLOW;
    /** {@code LivingEntity.aiStep}: the input is scaled by 0.98. */
    private static final double INPUT = 0.98D;
    /** Sprinting adds 30 % to the attribute (counted again if the server's modifiers already hold it). */
    private static final double SPRINT = 1.3D;
    /**
     * Heights of collision-box bottoms above a block's base in 1.8 worlds (full blocks, top slabs and upside-down
     * stairs, top trapdoors, wall skulls and a piston extended downwards, cocoa).
     */
    private static final double[] BOTTOMS = {0.0D, 0.1875D, 0.25D, 0.3125D, 0.4375D, 0.5D, 0.8125D, 1.0D};
    private static final double LEVEL = 1.0E-7D;
    /** {@code Entity.maxUpStep}, as a float. */
    private static final double STEP = 0.6000001D;

    private IdleSkips() {
    }

    /**
     * The largest horizontal move from the last sent position of a tick that follows a skipped one, for a client with
     * movement threshold {@code thresholdSquared}, movement-speed attribute at most {@code attribute} (without the
     * sprint modifier, or with it: it is counted once more), that may have sprinted (its sprint action tells) and
     * jumped, with {@code pushers} entities close enough to push it.
     */
    public static double maxMoveAfterSkip(double thresholdSquared, double attribute, boolean maySprint, boolean mayJump,
                                          int pushers) {
        return Math.sqrt(thresholdSquared) + CARRIED + attribute * (maySprint ? INPUT * SPRINT : INPUT)
                + (maySprint && mayJump ? SPRINT_JUMP : 0.0D) + FLOW + pushers * PUSH;
    }

    /**
     * Whether a tick that moved the player by {@code dy} from {@code y} may have been a sprint jump: it went up, it
     * stayed level while the top of one of its boxes ({@code heights}, the first {@code count}) touched a block bottom,
     * or it ended on a floor no higher than it began without being {@code onGround}: the step up a block beside a jump
     * takes all of its rise back ({@code Entity.move}), and the client keeps the boost.
     */
    public static boolean mayHaveJumped(double y, double dy, boolean onGround, double[] heights, int count) {
        if (dy > LEVEL || !onGround && dy >= -STEP && floorAtFeet(y + dy)) {
            return true;
        }
        if (dy < -LEVEL) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            if (ceilingAtHead(y + heights[i])) {
                return true;
            }
        }
        return false;
    }

    /** Whether a block's collision box can end exactly at height {@code feet}: all do at a sixteenth. */
    public static boolean floorAtFeet(double feet) {
        double sixteenths = feet * 16.0D;
        return Math.abs(sixteenths - Math.rint(sixteenths)) < 1.0E-5D;
    }

    /** Whether a block's collision box can begin exactly at height {@code top}. */
    static boolean ceilingAtHead(double top) {
        double fraction = top - Math.floor(top);
        for (double bottom : BOTTOMS) {
            if (Math.abs(fraction - bottom) < 1.0E-4D) {
                return true;
            }
        }
        return false;
    }

    /** {@code AttributeInstance.calculateValue} over every modifier of an {@code S20} (op 0 add, 1 base, 2 total). */
    public static double attributeValue(double base, double[] amounts, int[] operations) {
        double value = base;
        for (int i = 0; i < amounts.length; i++) {
            if (operations[i] == 0) {
                value += amounts[i];
            }
        }
        double total = value;
        for (int i = 0; i < amounts.length; i++) {
            if (operations[i] == 1) {
                total += value * amounts[i];
            }
        }
        for (int i = 0; i < amounts.length; i++) {
            if (operations[i] == 2) {
                total *= 1.0D + amounts[i];
            }
        }
        return Math.max(0.0D, total);
    }
}
