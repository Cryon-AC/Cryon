package com.rajozost.anticheat.core.tracking;

/**
 * A generation of branches of a {@link TrackedPlayer} being built by one of its ticks, with the successors chained per
 * merge group (same update count, steps left and target). Holds {@link TrackedPlayer#MAX_BRANCHES} branches; a viewer's
 * trackers ({@link EntityTracker}) share one for all their entities, since only one is ticked at a time.
 */
public final class Generation {

    /** Rounding room of a ball whose centre {@link #enclose} moved. */
    static final double ENCLOSE_SLACK = 1.0e-9D;

    /** Doubles per branch in {@link #state}: x, y, z, target x, y, z, radius, skip clock. */
    static final int STRIDE = 8;
    static final int X = 0;
    static final int Y = 1;
    static final int Z = 2;
    static final int TX = 3;
    static final int TY = 4;
    static final int TZ = 5;
    static final int R = 6;
    /**
     * The branch's skip clock ({@link SkippedTicks}, nanoseconds): the earliest arrival of a flying packet so far, each
     * shifted by the ticks the branch took after it. A skipped tick costs {@link SkippedTicks#TICK_NANOS} and is only
     * taken while the clock stays within the allowance. Merged branches keep the earliest. -infinity: no limit yet.
     */
    static final int CLOCK = 7;
    /**
     * A branch's key: the number of updates it applied, shifted by this, or'd with its steps left. Steps left are 0-3,
     * and on 26.4+ ({@link UpdateRules#stepped}) also {@code EntityInterpolation.STEPPED_B}, C and D.
     */
    static final int INC_BITS = 3;
    static final long INC_MASK = (1L << INC_BITS) - 1L;

    /**
     * The most updates handled and successors built in one tick, for one entity and for all of an {@link EntityTracker},
     * give or take one branch's for each. A viewer among 200 moving players takes 20,000 in a normal tick; only one that
     * handles the updates of many seconds at once comes near.
     */
    static final int ENTITY_WORK = 32_768;
    static final int VIEWER_WORK = 8 * ENTITY_WORK;

    private static final int MAX_BRANCHES = TrackedPlayer.MAX_BRANCHES;
    private static final double MERGE_DISTANCE = TrackedPlayer.MERGE_DISTANCE;

    final double[] state = new double[MAX_BRANCHES * STRIDE];
    final long[] key = new long[MAX_BRANCHES];
    /** Per merge group: its update count and steps left ({@link #key}), its target, first and last member. */
    final long[] groupKey = new long[MAX_BRANCHES];
    final double[] groupTx = new double[MAX_BRANCHES];
    final double[] groupTy = new double[MAX_BRANCHES];
    final double[] groupTz = new double[MAX_BRANCHES];
    final int[] head = new int[MAX_BRANCHES];
    /** Per merge group: the radius covering all its members ({@link #compact}). */
    final double[] groupR = new double[MAX_BRANCHES];
    final int[] tail = new int[MAX_BRANCHES];
    /** Per successor: the next one of its merge group (made later), or -1. */
    final int[] link = new int[MAX_BRANCHES];
    int count;
    int groups;
    /** Full, and every branch has applied another number of updates: nothing in it can be merged any more. */
    boolean packed;
    /** How often {@link QueueRows} followed both successors of an update. */
    int splits;
    /** Updates handled and successors built for this entity in this tick. */
    int work;
    /** What is left of {@link #VIEWER_WORK}; not counted for an entity that is ticked alone. */
    long left = Long.MAX_VALUE;
    /** For a 26.3+ viewer's entities, made with the first. */
    private QueueRows.Scratch steps;
    /** For every other viewer's: what one branch can be after the updates it handles. */
    final UpdateWalk walk = new UpdateWalk();

    QueueRows.Scratch steps() {
        if (steps == null) {
            steps = new QueueRows.Scratch();
        }
        return steps;
    }

    double clock(int b) {
        return state[b * STRIDE + CLOCK];
    }

    /** Branch {@code b}: applied updates, the ball it shows ({@code shown} from {@code at}), target, skip clock. */
    void set(int b, long applied, double[] shown, int at, double tx, double ty, double tz, double clock) {
        int o = b * STRIDE;
        key[b] = applied << INC_BITS;
        state[o + X] = shown[at];
        state[o + Y] = shown[at + 1];
        state[o + Z] = shown[at + 2];
        state[o + TX] = tx;
        state[o + TY] = ty;
        state[o + TZ] = tz;
        state[o + R] = shown[at + 3];
        state[o + CLOCK] = clock;
    }

    long applied(int b) {
        return key[b] >> INC_BITS;
    }

    /** A tracker's entities are ticked from now on: together they get {@link #VIEWER_WORK}. */
    void newTick() {
        work = 0;
        left = VIEWER_WORK;
    }

    /** The next entity. */
    void clear() {
        left -= work;
        work = 0;
        count = 0;
        groups = 0;
        packed = false;
        splits = 0;
    }

    /** Whether the tick has had the work it gets; there is always one branch. */
    boolean spent() {
        return count > 0 && (work > ENTITY_WORK || work > left);
    }

    /**
     * Whether no branch that has applied {@code updates} is taken any more: the work is {@link #spent}, or there is no
     * room for it. The view is then the box of every place the client can show ({@link TrackedPlayer#lose}).
     */
    boolean refuses(long updates) {
        for (int b = 0; packed && b < count; b++) {
            if (applied(b) == updates) {
                return spent();
            }
        }
        return packed || spent();
    }

    /** Branch {@code b} also stands for another ball and skip clock. */
    void include(int b, double[] shown, int at, double clock) {
        int o = b * STRIDE;
        double dx = shown[at] - state[o + X];
        double dy = shown[at + 1] - state[o + Y];
        double dz = shown[at + 2] - state[o + Z];
        enclose(state, o, shown[at], shown[at + 1], shown[at + 2], shown[at + 3],
                Math.sqrt(dx * dx + dy * dy + dz * dz));
        state[o + CLOCK] = Math.min(state[o + CLOCK], clock);
    }

    /** Branch {@code b} also stands for branch {@code other}. */
    void include(int b, int other) {
        int o = other * STRIDE;
        double x = state[o + X] - state[b * STRIDE + X];
        double y = state[o + Y] - state[b * STRIDE + Y];
        double z = state[o + Z] - state[b * STRIDE + Z];
        enclose(state, b * STRIDE, state[o + X], state[o + Y], state[o + Z], state[o + R],
                Math.sqrt(x * x + y * y + z * z));
        state[b * STRIDE + CLOCK] = Math.min(state[b * STRIDE + CLOCK], state[o + CLOCK]);
    }

    void move(int from, int to) {
        System.arraycopy(state, from * STRIDE, state, to * STRIDE, STRIDE);
        key[to] = key[from];
    }

    /**
     * Adds a successor with key {@code k}, merging it into a compatible one where possible: one within
     * {@link TrackedPlayer#MERGE_DISTANCE} (the earlier skip clock is kept: the same view reached with fewer ticks may take more),
     * else with {@code coarse} the nearest with the same skip clock (a merged ball of views that took different
     * numbers of skipped ticks would let the ones that took more take more again), else, when full, the nearest.
     * False when it is full and nothing in it is compatible: the reconstruction is no longer complete.
     */
    boolean insert(boolean coarse, double px, double py, double pz, double tx, double ty, double tz, double r,
                   double clock, long k) {
        // Only successors with the same update count, steps left and target can merge: they are chained per such
        // group in the order they were made, so the scan visits exactly the compatible ones, in index order.
        double[] ns = state;
        int group = -1;
        for (int g = 0; g < groups; g++) {
            if (groupKey[g] == k && groupTx[g] == tx && groupTy[g] == ty && groupTz[g] == tz) {
                group = g;
                break;
            }
        }
        int nearest = -1;
        double nearestDistance = Double.POSITIVE_INFINITY;
        int same = -1;
        double sameDistance = Double.POSITIVE_INFINITY;
        if (group >= 0) {
            double nearestSquared = Double.POSITIVE_INFINITY;
            double sameSquared = Double.POSITIVE_INFINITY;
            for (int m = head[group]; m >= 0; m = link[m]) {
                int no = m * STRIDE;
                double dx = ns[no + X] - px;
                double dy = ns[no + Y] - py;
                double dz = ns[no + Z] - pz;
                double squared = dx * dx + dy * dy + dz * dz;
                // sqrt is monotonic: a candidate no closer in squares cannot be strictly nearer, so the root (the
                // costly part of this scan) is only taken when the square improves; the winner is the same as with
                // a root each.
                if (squared < nearestSquared) {
                    nearestSquared = squared;
                    double d = Math.sqrt(squared);
                    if (d < nearestDistance) {
                        nearestDistance = d;
                        nearest = m;
                    }
                }
                // The nearest with the same skip clock is used only by the coarse merge.
                if (coarse && squared < sameSquared && ns[no + CLOCK] == clock) {
                    sameSquared = squared;
                    double d = Math.sqrt(squared);
                    if (d < sameDistance) {
                        sameDistance = d;
                        same = m;
                    }
                }
            }
        }
        int count0 = count;
        int into = -1;
        double intoDistance = 0.0D;
        if (nearest >= 0 && (nearestDistance <= MERGE_DISTANCE || count0 == MAX_BRANCHES && !(coarse && same >= 0))) {
            into = nearest;
            intoDistance = nearestDistance;
        } else if (coarse && same >= 0) {
            into = same;
            intoDistance = sameDistance;
        }
        if (into >= 0) {
            int io = into * STRIDE;
            enclose(ns, io, px, py, pz, r, intoDistance);
            ns[io + CLOCK] = Math.min(ns[io + CLOCK], clock);
            return true;
        }
        if (count0 == MAX_BRANCHES && group < 0 && !packed) {
            // Full: each kind becomes one branch, and if that leaves no room, kinds that differ only in steps left
            // become one at rest ({@link #compact}).
            compact();
            count0 = count;
            packed = count0 == MAX_BRANCHES;
        }
        if (count0 == MAX_BRANCHES) {
            return false;
        }
        int no = count0 * STRIDE;
        ns[no + X] = px;
        ns[no + Y] = py;
        ns[no + Z] = pz;
        ns[no + TX] = tx;
        ns[no + TY] = ty;
        ns[no + TZ] = tz;
        ns[no + R] = r;
        ns[no + CLOCK] = clock;
        key[count0] = k;
        if (group < 0) {
            group = groups++;
            groupKey[group] = k;
            groupTx[group] = tx;
            groupTy[group] = ty;
            groupTz[group] = tz;
            head[group] = count0;
        } else {
            link[tail[group]] = count0;
        }
        tail[group] = count0;
        link[count0] = -1;
        count = count0 + 1;
        return true;
    }

    /**
     * Grows the ball of the branch at {@code o} to the smallest ball holding it and the ball of radius {@code r} around
     * ({@code x}, {@code y}, {@code z}), {@code d} from its centre: the centre moves towards the other ball. Both balls
     * share update count, steps left and target, so every point of the new ball steps on alike.
     */
    static void enclose(double[] s, int o, double x, double y, double z, double r, double d) {
        double own = s[o + R];
        if (d + r <= own) {
            return;
        }
        if (d + own <= r) {
            s[o + X] = x;
            s[o + Y] = y;
            s[o + Z] = z;
            s[o + R] = r;
            return;
        }
        double radius = 0.5D * (d + own + r);
        double f = (radius - own) / d;
        s[o + X] += (x - s[o + X]) * f;
        s[o + Y] += (y - s[o + Y]) * f;
        s[o + Z] += (z - s[o + Z]) * f;
        // The moved centre is rounded: the slack keeps both balls inside.
        s[o + R] = radius + ENCLOSE_SLACK;
    }

    /**
     * Merges every merge group into its first member, whose ball grows to the smallest one holding it
     * and each other member in turn ({@link #enclose}; they share update count, steps left and target, so it shrinks as
     * they step on together). Leaves one branch per group, in group order. No allocation.
     */
    private void compact() {
        double[] ns = state;
        for (int g = 0; g < groups; g++) {
            int h = head[g] * STRIDE;
            double clock = ns[h + CLOCK];
            for (int m = link[head[g]]; m >= 0; m = link[m]) {
                int mo = m * STRIDE;
                enclose(ns, h, ns[mo + X], ns[mo + Y], ns[mo + Z], ns[mo + R], distance(ns, h, mo));
                clock = Math.min(clock, ns[mo + CLOCK]);
            }
            groupR[g] = ns[h + R];
            ns[h + CLOCK] = clock;
        }
        // A group is made with its first member, so head[g] >= g: moving the heads down in group order overwrites
        // only slots already read.
        for (int g = 0; g < groups; g++) {
            int from = head[g];
            if (from != g) {
                System.arraycopy(ns, from * STRIDE, ns, g * STRIDE, STRIDE);
                key[g] = key[from];
            }
            ns[g * STRIDE + R] = groupR[g];
            head[g] = g;
            tail[g] = g;
            link[g] = -1;
        }
        count = groups;
        if (count < MAX_BRANCHES) {
            return;
        }
        // Still full: branches with the same update count that differ in steps left or target (a near teleport keeps
        // the position as target) become one at rest (no steps left), whose ball holds both balls and both targets.
        // The client stands for one of them and moves only towards its target until its next update, so it stays in
        // the ball; from the next update on both step alike. Then the branches are packed down and regrouped.
        int kept = 0;
        for (int i = 0; i < count; i++) {
            int io = i * STRIDE;
            if (key[i] < 0) {
                continue;
            }
            for (int j = i + 1; j < count; j++) {
                int jo = j * STRIDE;
                if (key[j] < 0 || key[j] >> INC_BITS != key[i] >> INC_BITS) {
                    continue;
                }
                double r = Math.max(ns[io + R], distance(ns, io, jo) + ns[jo + R]);
                r = Math.max(r, targetDistance(ns, io, io));
                r = Math.max(r, targetDistance(ns, io, jo));
                ns[io + R] = r;
                ns[io + CLOCK] = Math.min(ns[io + CLOCK], ns[jo + CLOCK]);
                key[i] = key[i] & ~INC_MASK;
                key[j] = -1L;
            }
            if (kept != i) {
                System.arraycopy(ns, io, ns, kept * STRIDE, STRIDE);
                key[kept] = key[i];
            }
            kept++;
        }
        count = kept;
        groups = 0;
        for (int b = 0; b < kept; b++) {
            int bo = b * STRIDE;
            int g = -1;
            for (int h = 0; h < groups; h++) {
                if (groupKey[h] == key[b] && groupTx[h] == ns[bo + TX] && groupTy[h] == ns[bo + TY]
                        && groupTz[h] == ns[bo + TZ]) {
                    g = h;
                    break;
                }
            }
            if (g < 0) {
                g = groups++;
                groupKey[g] = key[b];
                groupTx[g] = ns[bo + TX];
                groupTy[g] = ns[bo + TY];
                groupTz[g] = ns[bo + TZ];
                head[g] = b;
            } else {
                link[tail[g]] = b;
            }
            tail[g] = b;
            link[b] = -1;
        }
    }

    /** Distance from branch {@code ao}'s position to branch {@code bo}'s target. */
    static double targetDistance(double[] ns, int ao, int bo) {
        double dx = ns[bo + TX] - ns[ao + X];
        double dy = ns[bo + TY] - ns[ao + Y];
        double dz = ns[bo + TZ] - ns[ao + Z];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    private static double distance(double[] ns, int ao, int bo) {
        double dx = ns[ao + X] - ns[bo + X];
        double dy = ns[ao + Y] - ns[bo + Y];
        double dz = ns[ao + Z] - ns[bo + Z];
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
