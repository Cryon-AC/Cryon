package com.rajozost.anticheat.core.movement;

/** The world one player's movement is predicted in, as the platform knows it. Main thread (or the replay thread). */
public interface PredictionWorld extends BlockStates {

    /**
     * The next {@link #state} calls are for a client tick whose last answered transaction was {@code ackedSequence}:
     * a block the client may not have the server's state of (changed, sent or dug since) is {@link #UNKNOWN}.
     */
    void at(long ackedSequence);

    /**
     * As {@link #at(long)} for a tick whose flying packet arrived at {@code tickNanos}: a block only the client's own
     * digging changed may then be known before the dig, air after it, or {@link #OR_AIR}.
     */
    default void at(long ackedSequence, long tickNanos) {
        at(ackedSequence);
    }

    /** True if the player may fly, ride or sleep now, or could recently: the prediction does not follow then. */
    boolean mayFly();

    /**
     * True if the player flies, rides or sleeps now, or did recently. Flight that is only allowed (an admin's
     * {@code /fly}, creative) is not flying: the client walks and jumps exactly as in survival then. Only JumpA follows
     * those ticks; PredictionA keeps judging nothing while {@link #mayFly}.
     */
    default boolean flying() {
        return mayFly();
    }

    /** True if no entity other than a player can push a player in this box (mobs, boats, minecarts). */
    boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);

    /**
     * The highest Haste amplifier (-1 none) the client may still have in the next tick: one the server removed or
     * lowered stays on the client until the transaction after the removal is answered, and a dug block breaks at the
     * start by the client's Haste.
     */
    default void clientHaste(int amplifier) {
    }

    /** Depth Strider level of the player's boots (0-3), or -1 if not known (every level is tried in water). */
    default int depthStrider() {
        return -1;
    }
}
