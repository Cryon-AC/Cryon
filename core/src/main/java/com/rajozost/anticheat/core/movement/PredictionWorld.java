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

    /**
     * As {@link #at(long, long)} for a reader that is not PredictionA (PhaseC/D): the tick is not counted as a
     * predicted one ({@code BlockSync.clientTick}).
     */
    default void peek(long ackedSequence, long tickNanos) {
        at(ackedSequence, tickNanos);
    }

    /**
     * The state the server's own world holds at the block ({@code id << 4 | data}, 0 air, {@link #UNKNOWN} not
     * loaded), whatever the client may hold. For the Phase glitch guard; {@link #UNKNOWN} where the platform cannot
     * read it.
     */
    default int serverState(int x, int y, int z) {
        return UNKNOWN;
    }

    /**
     * True if the player rides or sleeps: the prediction does not follow then. Flight is not part of it: the client's
     * {@code isFlying} comes from its own packets ({@link ClientFlight}) and PredictionA predicts and judges it.
     */
    default boolean flying() {
        return false;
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

    /**
     * True if an item on the player's hotbar has Knockback (or it is not known). EntityPlayer.attackTargetEntityWithCurrentItem
     * slows the player (x0.6) for an attack whose knockback {@code i > 0}: the item's Knockback level, +1 while
     * sprinting, and the first such attack stops the sprint. Without Knockback only the first attack of a tick slows.
     * Read once per tick with an attack.
     */
    default boolean knockbackItem() {
        return true;
    }

    /** Depth Strider level of the player's boots (0-3), or -1 if not known (every level is tried in water). */
    default int depthStrider() {
        return -1;
    }
}
