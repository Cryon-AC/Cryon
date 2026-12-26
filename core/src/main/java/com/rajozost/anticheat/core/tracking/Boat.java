package com.rajozost.anticheat.core.tracking;

/**
 * One boat of {@link Boats}: a branch per order in which its packets may have met the client's ticks.
 */
final class Boat {

    static final int MAX_BRANCHES = 8;
    static final int MAX_EVENTS = 16;
    private static final double HALF_WIDTH = (double) (1.5F / 2.0F);
    private static final double HEIGHT = (double) 0.6F;

    boolean active;
    int id;
    /** The player has ridden it. */
    boolean own;
    int serverX;
    int serverY;
    int serverZ;

    // Pending packets in write order; index 0 is the oldest not yet applied by every branch.
    final int[] kind = new int[MAX_EVENTS];
    final int[] a = new int[MAX_EVENTS];
    final int[] b = new int[MAX_EVENTS];
    final int[] c = new int[MAX_EVENTS];
    final boolean[] ground = new boolean[MAX_EVENTS];
    final long[] seq = new long[MAX_EVENTS];
    int events;

    final BoatState[] states = new BoatState[MAX_BRANCHES];
    int branches;
    /** Only one branch is left, the one that got its packets last ({@link #collapse}). */
    boolean behind;
    /** {@code acked} of the last {@link #packets}: a later packet cannot have reached the client before. */
    long seen;

    void start(int entityId, int fixedX, int fixedY, int fixedZ, long after) {
        active = true;
        id = entityId;
        own = false;
        serverX = fixedX;
        serverY = fixedY;
        serverZ = fixedZ;
        events = 0;
        branches = 1;
        behind = false;
        state(0).reset();
        event(BoatState.SPAWN, fixedX, fixedY, fixedZ, false, after);
    }

    BoatState state(int i) {
        return states[i] != null ? states[i] : (states[i] = new BoatState());
    }

    void event(int what, int x, int y, int z, boolean onGround, long after) {
        if (events == MAX_EVENTS) {
            // The client answers nothing for long: apply the oldest everywhere, and its place is not known.
            for (int i = 0; i < branches; i++) {
                applyUpTo(states[i], 1);
            }
            collapse();
            compact();
        }
        kind[events] = what;
        a[events] = x;
        b[events] = y;
        c[events] = z;
        ground[events] = onGround;
        seq[events++] = after;
    }

    /**
     * More orders than are kept: the one with the packets latest stays, for whatever else they are, all end up
     * where it does ({@link BoatState#late}).
     */
    void collapse() {
        int last = 0;
        for (int i = 1; i < branches; i++) {
            BoatState s = states[i];
            BoatState l = states[last];
            if (s.applied < l.applied || s.applied == l.applied && s.steps > l.steps) {
                last = i;
            }
        }
        BoatState keep = states[last];
        states[last] = states[0];
        states[0] = keep;
        for (int i = 1; i < branches; i++) {
            keep.orWhere(states[i]);
        }
        keep.unsure();
        branches = 1;
        behind = true;
    }

    void packets(long acked) {
        int forced = 0;
        while (forced < events && acked > seq[forced]) {
            forced++;
        }
        int possible = forced;
        while (possible < events && acked >= seq[possible]) {
            possible++;
        }
        for (int i = 0; i < branches; i++) {
            applyUpTo(states[i], forced);
        }
        // What came after the last look has not been handled earlier than now: its orders count again.
        behind &= forced < possible && seq[forced] <= seen;
        seen = acked;
        if (!behind) {
            branch(possible);
        }
        if (behind) {
            for (int e = forced; e < possible; e++) {
                states[0].orAfter(kind[e], a[e], b[e], c[e]);
            }
        }
        dedupe();
        compact();
        boolean left = events > 0;
        for (int i = 0; i < branches; i++) {
            left |= states[i].shown;
        }
        active = left;
    }

    /** Each branch also with every number of the packets that may have come too. */
    private void branch(int possible) {
        int count = branches;
        for (int i = 0; i < count; i++) {
            BoatState from = states[i];
            while (from.applied < possible) {
                if (branches == MAX_BRANCHES) {
                    collapse();
                    return;
                }
                BoatState next = state(branches++);
                next.copyFrom(from);
                applyUpTo(next, from.applied + 1);
                from = next;
            }
        }
    }

    void applyUpTo(BoatState s, int upTo) {
        while (s.applied < upTo) {
            int e = s.applied++;
            s.apply(kind[e], a[e], b[e], c[e], ground[e]);
            if (behind && seq[e] <= seen) {
                s.unsure();
            }
        }
    }

    void dedupe() {
        for (int i = branches - 1; i > 0; i--) {
            for (int j = 0; j < i; j++) {
                if (states[i].same(states[j])) {
                    BoatState gone = states[i];
                    states[i] = states[--branches];
                    states[branches] = gone;
                    break;
                }
            }
        }
    }

    /** Drops the packets every branch has applied. */
    void compact() {
        int done = events;
        for (int i = 0; i < branches; i++) {
            done = Math.min(done, states[i].applied);
        }
        if (done == 0) {
            return;
        }
        int n = events - done;
        System.arraycopy(kind, done, kind, 0, n);
        System.arraycopy(a, done, a, 0, n);
        System.arraycopy(b, done, b, 0, n);
        System.arraycopy(c, done, c, 0, n);
        System.arraycopy(ground, done, ground, 0, n);
        System.arraycopy(seq, done, seq, 0, n);
        events = n;
        for (int i = 0; i < branches; i++) {
            states[i].applied -= done;
        }
    }

    void tick(boolean maybe) {
        int count = branches;
        if (maybe && 2 * count > MAX_BRANCHES) {
            collapse();
            return;
        } else if (maybe) {
            for (int i = 0; i < count; i++) {
                state(branches++).copyFrom(states[i]);
            }
        }
        for (int i = 0; i < count; i++) {
            states[i].tick(!behind);
        }
    }

    boolean near(double px, double py, double pz, double reach) {
        boolean shown = false;
        for (int i = 0; i < branches; i++) {
            BoatState s = states[i];
            shown |= s.shown;
            if (s.shown && !s.lost && s.near(px, py, pz, reach)) {
                return true;
            }
        }
        return shown && Math.abs(serverX / 32.0D - px) < reach && Math.abs(serverY / 32.0D - py) < reach
                && Math.abs(serverZ / 32.0D - pz) < reach;
    }

    boolean kept() {
        for (int i = 0; i < branches; i++) {
            if (states[i].shown && states[i].lost) {
                return false;
            }
        }
        return !own;
    }

    boolean moves() {
        for (int i = 0; i < branches; i++) {
            if (states[i].shown && states[i].moves()) {
                return true;
            }
        }
        return false;
    }

    boolean exact() {
        BoatState first = states[0];
        for (int i = 0; i < branches; i++) {
            BoatState s = states[i];
            if (!s.shown || !s.placed || Math.abs(s.x - first.x) > BoatState.SAME || Math.abs(s.y - first.y) > BoatState.SAME
                    || Math.abs(s.z - first.z) > BoatState.SAME) {
                return false;
            }
        }
        return !own;
    }

    void bounds(double[] out, int at, boolean path) {
        for (int k = 0; k < 3; k++) {
            out[at + k] = Double.POSITIVE_INFINITY;
            out[at + 3 + k] = Double.NEGATIVE_INFINITY;
        }
        boolean any = false;
        for (int i = 0; i < branches; i++) {
            BoatState s = states[i];
            if (s.shown && !s.lost) {
                any = true;
                Extent e = path ? s.cause : s.area;
                if (path || !s.placed) {
                    widen(out, at, e.minX, e.minY, e.minZ);
                    widen(out, at, e.maxX, e.maxY, e.maxZ);
                } else {
                    widen(out, at, s.x, s.y, s.z);
                }
            }
        }
        if (!any) {
            widen(out, at, serverX / 32.0D, serverY / 32.0D, serverZ / 32.0D);
        }
    }

    private static void widen(double[] out, int at, double x, double y, double z) {
        out[at] = Math.min(out[at], x - HALF_WIDTH);
        out[at + 1] = Math.min(out[at + 1], y);
        out[at + 2] = Math.min(out[at + 2], z - HALF_WIDTH);
        out[at + 3] = Math.max(out[at + 3], x + HALF_WIDTH);
        out[at + 4] = Math.max(out[at + 4], y + HEIGHT);
        out[at + 5] = Math.max(out[at + 5], z + HALF_WIDTH);
    }
}
