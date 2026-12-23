package com.rajozost.anticheat.core.movement;

/** What came out of the last tick. */
final class Verdict {

    // Result of the last tick.
    boolean judged;
    /** How far the closest input ends from the client (its score), from the start that explains it. */
    double score;
    /** How far apart the motions of the inputs that end where the chosen one does lie. */
    double spread;
    double offset;
    double tolerance;
    boolean groundMismatch;
    double predictedX;
    double predictedY;
    double predictedZ;
    long judgedTicks;
    long strictTicks;
    boolean strict;
    /** The tick was explained from another start within the slack ({@link ShiftedStart#find}). */
    boolean shifted;
}
