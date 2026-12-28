package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;

/**
 * The entities a trace or replay segment starts with. A spawn written with the start (same time as its
 * {@code traceSelfState}) is the server position; the client may still be interpolating towards it or not have the
 * latest moves. Traces from 2026-12-22 on follow it with the box the live tracker knew ({@code traceEntityView}, which
 * replaces this one); older ones get {@link #HORIZONTAL} / {@link #VERTICAL} around it.
 */
final class SnapshotView {

    /**
     * How far the client may show such an entity from its server position, in blocks (half the box). About the lag of a
     * moving player's view: 3 interpolation ticks and a few in flight at a sprint-jump.
     */
    private static final double HORIZONTAL = 1.5D;
    private static final double VERTICAL = 1.0D;

    /** Time of the last {@code traceSelfState}. */
    private long start = Long.MIN_VALUE;

    /** The spawns written with this time start a trace or replay segment. */
    void startsAt(long nanos) {
        start = nanos;
    }

    /** {@code p} (null: not tracked) was spawned at {@code nanos}. */
    void spawned(TrackedPlayer p, long nanos) {
        if (nanos != start || p == null) {
            return;
        }
        double x = p.serverX();
        double y = p.serverY();
        double z = p.serverZ();
        p.viewWithin(x - HORIZONTAL, y - VERTICAL, z - HORIZONTAL, x + HORIZONTAL, y + VERTICAL, z + HORIZONTAL);
    }
}
