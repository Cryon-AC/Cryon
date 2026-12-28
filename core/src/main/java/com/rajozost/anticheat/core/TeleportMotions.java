package com.rajozost.anticheat.core;

/**
 * What the teleports of a modern server do to the client's motion ({@code PositionMoveRotation.calculateAbsolute}):
 * each axis is kept, or set to what the teleport says (0 before 1.21.2). One entry per pending teleport of
 * {@link TeleportQueue}, and what those answered since the last tick left.
 */
public final class TeleportMotions {

    /** The bits of a 1.21.2+ teleport's flags that keep the motion of x, y and z, and turn it with the rotation. */
    private static final int KEEPS = 5;
    private static final int TURNS = 1 << 8;
    private static final int RELATIVE_ROTATION = PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH;

    private final double[] set;
    private final int[] keeps;
    private final boolean[] changed;

    private double x;
    private double y;
    private double z;
    private boolean unsure;

    TeleportMotions(int capacity) {
        set = new double[3 * capacity];
        keeps = new int[capacity];
        changed = new boolean[capacity];
    }

    /** {@code own}: a 1.21.2+ server, which says apart from the position's axes what becomes of the motion. */
    void put(int entry, boolean own, int flags, float yaw, float pitch, double vx, double vy, double vz) {
        set[3 * entry] = own ? vx : 0.0D;
        set[3 * entry + 1] = own ? vy : 0.0D;
        set[3 * entry + 2] = own ? vz : 0.0D;
        int kept = (own ? flags >> KEEPS : flags) & PlayerContext.RELATIVE_POSITION;
        keeps[entry] = kept;
        // What it keeps, it can add to, and turn by as much as the client turns: seldom, so not followed.
        boolean adds = (kept & 1) != 0 && set[3 * entry] != 0.0D || (kept & 2) != 0 && set[3 * entry + 1] != 0.0D
                || (kept & 4) != 0 && set[3 * entry + 2] != 0.0D;
        boolean turns = own && (flags & TURNS) != 0 && kept != 0
                && !((flags & RELATIVE_ROTATION) == RELATIVE_ROTATION && yaw == 0.0F && pitch == 0.0F);
        changed[entry] = adds || turns;
    }

    void removeFirst(int count) {
        System.arraycopy(set, 3, set, 0, 3 * (count - 1));
        System.arraycopy(keeps, 1, keeps, 0, count - 1);
        System.arraycopy(changed, 1, changed, 0, count - 1);
    }

    /** The first pending teleport was answered: the axes it kept. */
    int answered() {
        int kept = keeps[0];
        x = (kept & 1) != 0 ? x : set[0];
        y = (kept & 2) != 0 ? y : set[1];
        z = (kept & 4) != 0 ? z : set[2];
        unsure = changed[0] || unsure && kept != 0;
        return kept;
    }

    void endTick() {
        x = 0.0D;
        y = 0.0D;
        z = 0.0D;
        unsure = false;
    }

    /** What the last teleport that did not keep the motion along x set it to. */
    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    /** What they did to the motion they kept is not known. */
    public boolean unsure() {
        return unsure;
    }
}
