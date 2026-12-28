package com.rajozost.anticheat.core.combat;

/**
 * Where the client stood and looked when it picked its target: the last reported position with the sneak state, and the
 * rotations of the ticks around the pick. {@link AttackGeometry} makes every eye and look the client may have had of
 * it. Mutable, so one can be filled again for every pick.
 */
public final class PickView {

    double x;
    double y;
    double z;
    /** The last flying packet carried the position. */
    boolean exact;
    boolean sneaking;
    /** The sneak state may have changed since: both eye heights. */
    boolean sneakUncertain;
    /** The rotation reported at the end of the previous tick; vanilla aims with this yaw. */
    float prevYaw;
    float prevPitch;
    /** The rotation reported at the end of the pick's tick. */
    float curYaw;
    float curPitch;
    /**
     * The previous tick-ending rotation when a teleport answer replaced {@link #prevYaw} since (the head yaw the client
     * still aims with, client reference T6); equal to it otherwise.
     */
    float tickYaw;
    float tickPitch;

    /** The position the eye stands on, without its height. */
    public PickView at(double x, double y, double z, boolean exact) {
        this.x = x;
        this.y = y;
        this.z = z;
        this.exact = exact;
        return this;
    }

    /** From the position to a point. */
    public double distanceTo(double x, double y, double z) {
        return Math.sqrt((x - this.x) * (x - this.x) + (y - this.y) * (y - this.y) + (z - this.z) * (z - this.z));
    }

    public PickView sneaking(boolean sneaking, boolean uncertain) {
        this.sneaking = sneaking;
        this.sneakUncertain = uncertain;
        return this;
    }

    public PickView looking(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw,
                            float tickPitch) {
        this.prevYaw = prevYaw;
        this.prevPitch = prevPitch;
        this.curYaw = curYaw;
        this.curPitch = curPitch;
        this.tickYaw = tickYaw;
        this.tickPitch = tickPitch;
        return this;
    }
}
