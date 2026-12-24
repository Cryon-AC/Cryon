package com.rajozost.anticheat.core.check;

/** What a confirmed violation of a rule does to the player while mitigation is on. */
public enum Mitigation {
    /** The player's attacks are dropped for {@code mitigation.cancel-hits-ms}. */
    HITS,
    /** The player is set back to the last position no movement check failed at. */
    SETBACK,
    /**
     * The fall damage a NoFall hid is dealt at the landing the prediction proves (GroundSpoofA), by the server itself
     * through the player's fall distance.
     */
    FALL_DAMAGE,
    /** Nothing after the fact: the advantage cannot be undone, or the check drops the packet itself (Scaffold). */
    NONE
}
