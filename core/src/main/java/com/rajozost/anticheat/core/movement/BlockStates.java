package com.rajozost.anticheat.core.movement;

/** The block states a client sees, as 1.8 sends them: {@code id << 4 | data}, 0 for air. */
public interface BlockStates {

    /** Not known (chunk not loaded or not sent): the movement engine does not judge a tick that touches it. */
    int UNKNOWN = -1;

    /** {@code id << 4 | data} at the block, 0 for air, or {@link #UNKNOWN}. */
    int state(int x, int y, int z);
}
