package com.rajozost.anticheat.core.movement;

/** The world one player's movement is predicted in, as the platform knows it. Main thread (or the replay thread). */
public interface PredictionWorld extends BlockStates {

    /**
     * The next {@link #state} calls are for a client tick whose last answered transaction was {@code ackedSequence}:
     * a block the client may not have the server's state of (changed, sent or dug since) is {@link #UNKNOWN}.
     */
    void at(long ackedSequence);

    /** True if the player may fly, ride or sleep now, or could recently: the prediction does not follow then. */
    boolean mayFly();

    /** True if no entity other than a player can push a player in this box (mobs, boats, minecarts). */
    boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ);

    /** Depth Strider level of the player's boots (0-3), or -1 if not known (every level is tried in water). */
    default int depthStrider() {
        return -1;
    }
}
