package com.rajozost.anticheat.core.movement;

/** What a tick tries both ways from one start: the jump key, the on-ground it starts with, the Depth Strider level. */
final class StartOptions {

    /** The jump key may do something from here. */
    boolean mayJump;
    /** {@link InputSearch#HELD} is tried as well. */
    boolean jumpHeld;
    /** The start's on-ground, and whether the other one is tried as well. */
    boolean ground;
    boolean eitherGround;
    /** Depth Strider only matters in water; not knowing the boots, every level is tried there. */
    int striderFrom;
    int striderTo;

    /** The last jump key to try, from {@link InputSearch#NO_JUMP}. */
    int jumpKeys() {
        return !mayJump ? InputSearch.NO_JUMP : jumpHeld ? InputSearch.HELD : InputSearch.JUMP;
    }

    boolean anyStrider() {
        return striderTo > striderFrom;
    }
}
