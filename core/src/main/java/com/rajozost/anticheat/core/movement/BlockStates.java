package com.rajozost.anticheat.core.movement;

/** The block states a client sees, as 1.8 sends them: {@code id << 4 | data}, 0 for air. */
public interface BlockStates {

    /** Not known (chunk not loaded or not sent): the movement engine does not judge a tick that touches it. */
    int UNKNOWN = -1;

    /**
     * Set on a state the client may hold or may have broken (air instead): its own dig, maybe refused by the server.
     * The movement engine tries both. Never set on {@link #UNKNOWN}.
     */
    int OR_AIR = 1 << 30;

    /** {@code id << 4 | data} at the block, 0 for air, or {@link #UNKNOWN}; maybe with {@link #OR_AIR}. */
    int state(int x, int y, int z);

    /**
     * True if the client is 1.7 (ViaRewind, {@link LegacyBlocks}): the states are the 1.7 blocks it was sent, and the
     * shapes and the movement are 1.7.10's.
     */
    default boolean legacy() {
        return false;
    }
}
