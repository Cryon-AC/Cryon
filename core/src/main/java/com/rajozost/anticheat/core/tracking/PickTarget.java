package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.geometry.Aabb;

/**
 * Something the client's mouse-over can pick, as the positions the viewer's client may show it at: one box per branch,
 * each standing for every position within its radius. {@link TrackedPlayer} (players and mobs) and the fireballs of
 * {@link Fireballs}.
 */
public interface PickTarget {

    int branchCount();

    /** The tight box of branch {@code index} (without the pick border) into {@code out}. */
    Aabb branchBox(int index, Aabb out);

    /** Every position within this distance of branch {@code index} is possible. */
    double branchRadius(int index);

    /** Positions known only to the server's 1/32 block steps of a long-range update. */
    boolean lowResolution();
}
