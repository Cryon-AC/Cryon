package com.rajozost.anticheat.core.check.phase;

/** Main thread scratch: the block a rule failed at. */
final class BlockHit {
    int x;
    int y;
    int z;
    /** How far into it the box went. */
    double depth;
    /** The top of the collision box that blocked the last sweep. */
    double top;

    void at(int bx, int by, int bz) {
        x = bx;
        y = by;
        z = bz;
    }

    void set(BlockHit other) {
        at(other.x, other.y, other.z);
        depth = other.depth;
        top = other.top;
    }
}
