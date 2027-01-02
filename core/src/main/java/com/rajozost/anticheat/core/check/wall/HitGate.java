package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.sight.BlockCache;
import com.rajozost.anticheat.core.sight.BlockView;

import java.util.Arrays;

/**
 * Whether a hit the server applies now came through a wall. The network thread writes the attacks, the main thread
 * judges them.
 */
public final class HitGate {

    /**
     * Attacks it remembers (a ring); more than the server receives in {@link #WINDOW_NANOS} (16 attacks per client
     * tick at most, 128 a second for 64). One overwritten within the window opens the gate (see {@link #refuse}).
     */
    static final int SIZE = 64;
    /** Attacks of one client tick, at most. */
    private static final int TICK = 16;
    /**
     * It judges a hit with every attack on its target that arrived this recently: the server processes an attack on
     * its main thread a tick or so after the network thread released it, and cannot tell which one it is.
     */
    public static final long WINDOW_NANOS = 500_000_000L;
    /** {@link #refuse}: the hit may land. */
    public static final int ALLOW = 0;
    /** {@link #refuse}: a wall hides the whole target from every eye point (WallA's proof). */
    public static final int WALL = 1;
    /** {@link #refuse}: every ray along the client's look that reaches the target hits a wall first (WallC). */
    public static final int AIM = 2;

    // The network thread writes, the main thread reads, both under lock.
    private final Object lock = new Object();
    private final boolean[] used = new boolean[SIZE];
    private final int[] targets = new int[SIZE];
    private final long[] serials = new long[SIZE];
    private final long[] nanos = new long[SIZE];
    private final WallQuery[] queries = new WallQuery[SIZE];
    private int next;
    /** Arrival time of the latest attack overwritten in the ring ({@link WallChecks#NEVER} if none). */
    private long lostNanos = WallChecks.NEVER;
    /** Main thread scratch for {@link #refuse}. */
    private final WallQuery[] scratch = new WallQuery[SIZE];
    private final WallProofs proofs;
    private final BlockCache cache;

    HitGate(WallProofs proofs, BlockCache cache) {
        this.proofs = proofs;
        this.cache = cache;
    }

    /**
     * Network thread: attack {@code serial} on {@code targetId} may reach the server now ({@code q} null: not
     * judgeable). Once more for the same attack when its tick is over, if it went to the server before.
     */
    void remember(long serial, int targetId, long arrival, WallQuery q) {
        synchronized (lock) {
            int i = find(serial);
            if (i < 0) {
                i = next;
                next = (i + 1) & (SIZE - 1);
                if (used[i] && (lostNanos == WallChecks.NEVER || nanos[i] - lostNanos > 0)) {
                    lostNanos = nanos[i];
                }
            }
            used[i] = true;
            serials[i] = serial;
            targets[i] = targetId;
            nanos[i] = arrival;
            queries[i] = q;
        }
    }

    /** Where attack {@code serial} is among the last ones, as many as one client tick has, or -1. */
    private int find(long serial) {
        for (int back = 1; back <= TICK; back++) {
            int i = (next - back) & (SIZE - 1);
            if (used[i] && serials[i] == serial) {
                return i;
            }
        }
        return -1;
    }

    /** {@link WallChecks#refuseHit}; {@code lines} and {@code aimed}: WallA's and WallC's proof refuse a hit. */
    int refuse(int targetId, BlockView blocks, long now, long newWorldNanos, boolean lines, boolean aimed) {
        int n = 0;
        synchronized (lock) {
            if (lostNanos != WallChecks.NEVER && now - lostNanos <= WINDOW_NANOS) {
                return ALLOW;
            }
            for (int i = 0; i < SIZE; i++) {
                if (!used[i] || targets[i] != targetId || now - nanos[i] > WINDOW_NANOS) {
                    continue;
                }
                WallQuery q = queries[i];
                if (q == null) {
                    return ALLOW;
                }
                scratch[n++] = q;
            }
        }
        if (n == 0) {
            return ALLOW;
        }
        int verdict = WALL;
        try {
            for (int i = 0; i < n; i++) {
                WallQuery q = scratch[i].lowered();
                if (WallChecks.near(q.nanos, newWorldNanos)) {
                    return ALLOW;
                }
                BlockView view = cache.reset(blocks);
                if (lines && proofs.prove(q, view, false) == WallProofs.PROVEN) {
                    continue;
                }
                if (!aimed || q.looks.length == 0 || proofs.prove(q, view, true) != WallProofs.PROVEN) {
                    return ALLOW;
                }
                verdict = AIM;
            }
        } finally {
            Arrays.fill(scratch, 0, n, null);
            proofs.drop();
        }
        return verdict;
    }
}
