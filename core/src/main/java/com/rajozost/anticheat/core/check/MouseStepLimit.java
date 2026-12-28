package com.rajozost.anticheat.core.check;

/**
 * An upper bound for a player's mouse step (degrees per count) and how often a hand with that step lands on the same
 * look by chance: a hand changes the look by whole steps, so a coarse step has few looks to land on. One per check
 * instance, fed once per client tick; O(1), no allocation, netty thread only.
 */
public final class MouseStepLimit {

    /** The largest 1.8.9 mouse step (sensitivity 200 %: {@code 0.15 * 8}), the bound while none is seen. */
    public static final double MAX = 0.15D * 8.0D;
    /** The smallest look changes are kept over two windows of this many ticks. */
    private static final int WINDOW = 600;

    /**
     * An exact return this rare or rarer is evidence by itself. Legit hands were seen to make returns of 5e-5 and up
     * (steps of 0.2 to 0.44 degrees, about one in 300 fuzzed sessions); a finer step or a longer way is rarer.
     */
    static final double RETURN_CHANCE = 2.0e-5D;
    /** A commoner exact return counts only with another one at most this many ticks before or after it. */
    static final int RETURN_PAIR = 1200;

    /** The smallest single-axis look change (degrees) of the current and the last window. */
    private double current = Double.MAX_VALUE;
    private double last = Double.MAX_VALUE;
    private long windowStart;
    /** The tick of the last exact return, and whether it is held (no failure has counted it yet). */
    private long lastReturn = Long.MIN_VALUE / 2;
    private boolean returnHeld;

    /**
     * Notes the look change per axis into tick {@code now}, whose look is the client's own.
     *
     * @param prevKnown whether the previous tick's look is the client's own too
     */
    public void sample(long now, float prevYaw, float prevPitch, boolean prevKnown, float yaw, float pitch) {
        if (now - windowStart >= WINDOW) {
            last = current;
            current = Double.MAX_VALUE;
            windowStart = now;
        }
        if (!prevKnown) {
            return;
        }
        // At the +-90 clamp the change is cut, not a whole number of steps.
        if (Math.abs(pitch) < 90.0F && Math.abs(prevPitch) < 90.0F) {
            note(Math.abs(pitch - prevPitch));
        }
        // Far from 0 a float yaw rounds each frame's addition: no bound from there.
        if (Math.abs(yaw) < 3600.0F && Math.abs(prevYaw) < 3600.0F) {
            note(Math.abs(yaw - prevYaw));
        }
    }

    private void note(double change) {
        if (change > 0.0D && change < current) {
            current = change;
        }
    }

    /**
     * An upper bound for the mouse step: the smallest single-axis look change seen in the last one to two windows, else
     * {@link #MAX}. A look that only ever changes by computed amounts too large to be one step keeps {@link #MAX}, so
     * only big turns are judged.
     */
    public double bound() {
        return Math.min(Math.min(current, last), MAX);
    }

    /**
     * About how often a hand repeats a turn of {@code turn} degrees on one axis at a mouse step of at most
     * {@code step}: once in {@code steps / 2} ticks (its turn varies by some 15 %, so over about
     * {@code 0.2 * steps * sqrt(2 pi)} counts), 1 for an axis that did not turn.
     */
    public static double repeatChance(double turn, double step) {
        double steps = Math.abs(turn) / step;
        return steps <= 2.0D ? 1.0D : 2.0D / steps;
    }

    /**
     * How often a hand that turned this far (degrees per axis) and back lands on exactly the look it left, in a tick
     * it stops there.
     */
    public double returnChance(double yaw, double pitch) {
        double step = bound();
        return repeatChance(yaw, step) * repeatChance(pitch, step);
    }

    /**
     * The weight of an exact return at tick {@code now} that a hand makes with {@code chance}: 1 when it is too rare for
     * a hand. A commoner one is held (0): a coarse mouse makes it once in a long while, silent rotations after every
     * click, so the next one within {@link #RETURN_PAIR} ticks counts for both (2) and those after it for themselves.
     */
    public double returnWeight(long now, double chance) {
        boolean paired = now - lastReturn <= RETURN_PAIR;
        double weight = paired ? returnHeld ? 2.0D : 1.0D : chance <= RETURN_CHANCE ? 1.0D : 0.0D;
        lastReturn = now;
        returnHeld = weight == 0.0D;
        return weight;
    }
}
