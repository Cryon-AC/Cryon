package com.rajozost.anticheat.core.movement;

/** One input a client may have made in a tick: the keys, and what the server cannot see of it. */
final class Input {

    /** The velocity it took before the move: 0 none, 1 the newest, 2 and on {@link ClientTick#velAlts}. */
    int choice;
    /** {@link #choice} is one. */
    boolean velocity;
    /** Hits that cut the motion. */
    int slowdowns;
    /** The sine table: a {@code PlayerPhysics.TRIG_*} value. */
    int trig;
    boolean sprintSpeed;
    boolean item;
    /** {@link InputRun#NO_JUMP}, {@link InputRun#JUMP} or {@link InputRun#HELD}. */
    int jump;
    /** Index into {@link InputRun#FORWARD} and {@link InputRun#STRAFE}. */
    int keys;
}
