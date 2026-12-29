package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.version.BlockPick;

import java.util.UUID;

/** One click on a block or one dig (START, FINISH) of a modern client, as {@link BlockClickChecks} judges it. */
final class BlockClick {

    /** In place of the side: a dig whose side was not told. */
    static final int ANY_SIDE = -1;
    /** The most of one tick: a second right click and a dig belong together, a tick of more is a module's. */
    static final int PER_TICK = 8;

    boolean judged;
    boolean dig;
    int x;
    int y;
    int z;
    /** Down, up, north, south, west, east. */
    int side;
    /** The point of a click, from the world's origin. */
    double px;
    double py;
    double pz;
    /** The feet and how far off they may be. */
    double feetX;
    double feetY;
    double feetZ;
    double slack;
    /** The same where the server put it back: it may have left that place by less than it sends. */
    double backSlack;
    double range;
    /** The eye above the feet in each pose. */
    final double[] heights = new double[3];
    final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    int rotations;
    /** The look when it arrived, and that of the last tick. */
    float yaw;
    float pitch;
    float tickYaw;
    float tickPitch;
    /**
     * What the client had answered when it picked, and when: at the first click of its tick. A client that skips ticks
     * may have picked anew before each click since its last packet.
     */
    final long[] acked = new long[PER_TICK];
    final long[] nanos = new long[PER_TICK];
    int picks;
    /** What it had answered in the tick before. */
    long lastAcked;
    UUID player;
    String name;
    long ping;

    /** Down, up, north, south, west, east: y, y, z, z, x, x. */
    static int axis(int side) {
        return side < 2 ? 1 : side < 4 ? 2 : 0;
    }

    /** The part of the way along the side's outward normal: above 0 where the side faces away. */
    static double outwards(int side, double dx, double dy, double dz) {
        double part = side < 2 ? dy : side < 4 ? dz : dx;
        return (side & 1) == 0 ? -part : part;
    }

    String describe() {
        String what = (dig ? "dug " : "clicked ") + x + "," + y + "," + z
                + (side == ANY_SIDE ? "" : " on its " + InteractChecks.FACE_NAMES[side] + " side");
        return dig ? what : what + String.format(" at %.4f,%.4f,%.4f", px - x, py - y, pz - z);
    }
}
