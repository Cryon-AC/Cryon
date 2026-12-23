package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.version.Protocols;

/** Main thread: the player's box in the client's version, and how that version moves it. */
final class PlayerBox {
    /** {@code EntityPlayer} width 0.6F: the box reaches this far from the position on x and z. */
    static final double HALF_WIDTH = (double) 0.6F / 2.0D;
    /** {@code EntityPlayer} height 1.8F. */
    static final double HEIGHT = (double) 1.8F;
    /** {@code Entity.stepHeight} of a player. */
    static final double STEP_HEIGHT = (double) 0.6F;

    /** The height swept and moved into ({@link Protocols#lowestBox}). */
    double height = HEIGHT;
    double half = HALF_WIDTH;
    /** The standing height, which decides what the box already touches. */
    double standing = HEIGHT;
    double maxStep = STEP_HEIGHT;
    /** 1.14+ also tries z before x. */
    boolean zFirst;
    /** Up to 1.12.2: walks into a box it is a rounding error inside ({@link Reference#opens}). */
    boolean walksIn;
    /** 1.14-1.20.6: a step may end lower than it began, or higher than it lifted ({@link Protocols#stepFalls}). */
    private boolean stepFalls;
    private int version;
    private float scale = 1.0F;

    void version(int protocol) {
        version = protocol;
        zFirst = Protocols.collisionAxesByMagnitude(protocol);
        stepFalls = Protocols.stepFalls(protocol);
        walksIn = protocol < Protocols.V1_13;
        scale = Float.NaN;
        size(1.0F, 0.6F);
    }

    /** The boxes {@code EntityDimensions.scale} makes of the player's: in float, as the client. */
    void size(float s, float step) {
        maxStep = step;
        if (s == scale) {
            return;
        }
        scale = s;
        height = s == 1.0F ? Protocols.lowestBox(version) : (float) Protocols.lowestBox(version) * s;
        half = s == 1.0F ? HALF_WIDTH : 0.6F * s / 2.0F;
        standing = s == 1.0F ? HEIGHT : 1.8F * s;
    }

    /**
     * Whether a step may have led to {@code dy}: from or to the ground, up to 0.6 higher; 1.14-1.20.6 also lower, and
     * as high as a jump or a knockback rises ({@link Protocols#stepFalls}).
     */
    boolean mayStep(boolean step, double dy, double slack) {
        return stepFalls ? step || dy < 0.0D : step && dy >= -slack && dy <= maxStep + slack;
    }

    /** A step ends where it lifted to or lower; 1.14-1.20.6 it goes on by the move's own rise from any lift. */
    double lowestLift(double dy) {
        return stepFalls ? 0.0D : Math.max(0.0D, dy);
    }
}
