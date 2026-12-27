package com.rajozost.anticheat.core.check.killaura;

/** What one hit on the copy of a guard was (KillAuraL). */
public enum LastHitVerdict {
    /** The guard, or another player, takes every line of sight to the copy: no client picks it. A failure. */
    HIDDEN,
    /** Every look of the tick that reaches the copy enters another player first. A failure. */
    AIMED,
    /** No look of the tick reaches the copy. A failure. */
    MISSED,
    /** The copy stuck out and a vanilla client may have picked it. The guard gets the hit. */
    OPEN,
    /** Something about the hit is not known (a teleport, a ride, the eye inside the guard). The guard gets the hit. */
    UNJUDGED,
    /** The copy was beyond reach wherever the client may show it. Dropped, no failure: the real players' Reach judges. */
    TOO_FAR;

    /** No vanilla client makes it. */
    public boolean proven() {
        return this == HIDDEN || this == AIMED || this == MISSED;
    }
}
