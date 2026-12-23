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
    /** {@link InputSearch#NO_JUMP}, {@link InputSearch#JUMP} or {@link InputSearch#HELD}. */
    int jump;
    /** Index into {@link InputSearch#FORWARD} and {@link InputSearch#STRAFE}. */
    int keys;
}
