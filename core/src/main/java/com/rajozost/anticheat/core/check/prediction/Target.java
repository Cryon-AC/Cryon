package com.rajozost.anticheat.core.check.prediction;

/** Where a setback puts the client, and with which motion: the one held, and the last one sent. */
final class Target {

    double x;
    double y;
    double z;
    double motionX;
    double motionY;
    double motionZ;
    double sentX;
    double sentY;
    double sentZ;
    boolean sentGround;
    boolean ground;
    /** How far down a legit client falls to it in the failed tick and those it was run on. */
    double fell;
    /** The failed tick that fixed the held target. */
    long tick;
    /** Serial of the first velocity a target that was not run on folds into its S12: every queued one. */
    long foldFrom;
    /** The last tick that answered this check's setback (at {@link #sentX}...). */
    long answeredAt = Long.MIN_VALUE / 2;
}
