package com.rajozost.anticheat.core.movement;

/** A move that is not played to its end: too long to model, or one that cannot end where the caller looks for it. */
final class MoveLimit {

    private final PlayerPhysics p;

    /**
     * Longest move simulated per axis, in blocks: every block it crosses is read, for every input. Only a velocity, fly
     * speed or attribute the server sent asks for more ({@code TickFollower.MAX_FOLLOW} ends the client's).
     */
    static final double MAX_MOVE = 40.0D;

    /**
     * Where the caller looks for the tick's end, and how far from it an end still tells it something (any: the
     * default). A tick that cannot end that near is {@link #cut} before its move, which reads most of its blocks:
     * blocks only shorten a move, so it ends between the start and where its motion leads, or a step higher.
     */
    double aimX;
    double aimY;
    double aimZ;
    double aimReach = Double.MAX_VALUE;
    /** No block can stop the move sideways anywhere near {@link #aimX}: it ends where its motion leads. */
    boolean openSides;
    /** The tick ended before its move ({@link #aimReach}): only {@link PlayerPhysics#freeH} is known of it. */
    boolean cut;

    MoveLimit(PlayerPhysics p) {
        this.p = p;
    }

    /**
     * A move longer than {@link #MAX_MOVE}, or not a number: not modelled. The player stays, and the motion is learned
     * from the client.
     */
    boolean tooFar(double dx, double dy, double dz) {
        if (Math.abs(dx) <= MAX_MOVE && Math.abs(dy) <= MAX_MOVE && Math.abs(dz) <= MAX_MOVE) {
            return false;
        }
        p.uncertain = true;
        p.wantedX = 0.0D;
        p.wantedY = 0.0D;
        p.wantedZ = 0.0D;
        p.collidedHorizontally = false;
        p.clipH = 0.0D;
        p.motionX = 0.0D;
        p.motionY = 0.0D;
        p.motionZ = 0.0D;
        return true;
    }

    boolean outOfReach(double dx, double dy, double dz) {
        if (aimReach == Double.MAX_VALUE || p.uncertain) {
            return false;
        }
        double ox = openSides ? aimX - p.x - dx : outside(aimX - p.x, dx, 0.0D);
        double oy = outside(aimY - p.y, dy, PlayerPhysics.STEP_HEIGHT);
        double oz = openSides ? aimZ - p.z - dz : outside(aimZ - p.z, dz, 0.0D);
        if (ox * ox + oy * oy + oz * oz <= aimReach * aimReach) {
            return false;
        }
        cut = true;
        p.collidedHorizontally = false;
        return true;
    }

    /** How far {@code way} is outside of every part of the move {@code d}, and of {@code more} past its upper end. */
    private static double outside(double way, double d, double more) {
        double low = Math.min(d, 0.0D);
        double high = Math.max(d, 0.0D) + more;
        return way < low ? low - way : way > high ? way - high : 0.0D;
    }
}
