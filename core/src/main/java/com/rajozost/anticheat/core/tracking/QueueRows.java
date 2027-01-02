package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * The branches of one entity on a client that queues updates as steps instead of restarting the interpolation
 * (docs/CLIENT-1.9.md "Other entities"): {@link StepRows} as a 26.3 client walks them, {@link WeightRows} as a 26.4
 * one. What the entity shows next depends on the whole queue and on its timing, so a branch of {@link TrackedPlayer}
 * has a row here: the queue, where its first step starts and what the release counts with. Here is what both share: the
 * layout, which updates add a step, and the merging of rows.
 *
 * <p>A row stands for every timing within a <b>slack</b>, and its first step may be <b>fog</b>: a ball, in which the
 * entity is somewhere until that step is walked.
 */
abstract class QueueRows {

    /** Steps a row holds; two more than a burst of a second's updates leaves unwalked. */
    static final int MAX_STEPS = 12;

    // Where the first step started; SR >= 0: the first step is fog, the ball around S.
    static final int SX = 0;
    static final int SY = 1;
    static final int SZ = 2;
    static final int SR = 3;
    static final int SLACK = 11;
    static final int COUNT = 12;
    static final int FLAGS = 13;
    /** The first {@code STEPS} values are the release's own but for those above. */
    static final int STEPS = 33;
    /** Per step: its end, its ticks and by how many ticks more or less it may be there ({@link #appendLoose}). */
    static final int STEP = 5;
    static final int ROW = STEPS + MAX_STEPS * STEP;

    /** Never interpolated: the handler's own position is still the origin, so no first update restates it. */
    static final int FRESH = 1;
    /** Put somewhere off its path: the next step starts there, not at the last target. */
    static final int OFF_PATH = 2;
    /** The client may have run any number of ticks since the last simulated one. */
    static final int UNSEEN = 4;

    /** Rows with one queue merge while the slack stays within this (about 1 mm for a sprinting target). */
    private static final double MERGE_SLACK = 1.0D / 256.0D;
    /** Rows a tick leaves: more are merged, the nearest in timing first ({@link #thin}). */
    private static final int ENOUGH = 16;
    /** Updates that may or may not have added a step, followed both ways while there are few rows. */
    private static final int DEPTH = 8;
    private static final int FEW = 24;
    /** In one tick. More come only when a client handles the updates of a second or more at once. */
    private static final int SPLITS = 1_024;
    private static final int WORK_ROWS = DEPTH + 2;

    double[] rows;
    /** The type's update interval ({@code updateInterval}): 2 for a player, 3 for a mob. */
    final int n;

    QueueRows(int capacity, boolean mob) {
        rows = new double[capacity * ROW];
        n = mob ? 3 : 2;
    }

    /** Scratch shared by a viewer's entities, held by its {@link Generation}. */
    static final class Scratch {
        final double[] next = new double[TrackedPlayer.MAX_BRANCHES * ROW];
        final double[] work = new double[WORK_ROWS * ROW];
        /** Per work row: what it shows, x, y, z, radius. */
        final double[] shown = new double[WORK_ROWS * 4];
        /** Ball being grown: x, y, z, radius. */
        final double[] ball = new double[4];
    }

    // ---- what a release does

    /** Row {@code b} is an entity at rest at its position since its spawn. */
    abstract void rest(int b, double x, double y, double z);

    /**
     * Row {@code b} is an entity somewhere in a ball, with at most {@code work} ticks of steps left that all end in it,
     * the last at ({@code tx}, {@code ty}, {@code tz}).
     */
    abstract void fog(int b, double x, double y, double z, double r, double tx, double ty, double tz, double work);

    /**
     * As {@link #fog}, but it stays where it was put when no step is left, and the next one starts there.
     */
    abstract void offPath(int b, double x, double y, double z, double r, double work);

    /** How many ticks an update of {@code ticks} (0: one of the update interval) keeps the client busy at most. */
    abstract double workAfter(double work, float ticks);

    /** The most ticks any timing of row {@code b} walks on for. */
    abstract double mostWork(int b);

    /** Whether no client of the row runs an interpolation. */
    abstract boolean idle(double[] w, int o);

    /** Adds a step to work row {@code depth}. */
    abstract void append(Scratch s, int depth, double x, double y, double z, float ticks);

    /**
     * The next step starts at once ({@link UpdateQueue#startsAtOnce}; only for a release that knows it): what is left
     * to walk is dropped.
     */
    void startOver(Scratch s, int depth) {
        throw new IllegalStateException();
    }

    /**
     * Adds a step at the last end: one of the update interval, whatever the update says ({@code ticks}).
     * {@code atOnce}: after {@link #startOver}.
     */
    abstract void appendRestated(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce);

    /** As {@link #appendRestated}, but the step may not be there. */
    abstract void appendLoose(Scratch s, int depth, double x, double y, double z, float ticks);

    /**
     * Whether some of the row's clients may have been headed elsewhere than {@link #target}: a packet of several steps
     * that ends there is one step for the others only ({@link #appendRestated}), those walk it.
     */
    abstract boolean strays(double[] w, int o);

    /**
     * The steps {@code u} to {@code last} of such a packet, for all of them; also those of one that restates the end
     * and starts at once, which a client may ignore.
     */
    abstract void appendRound(TrackedPlayer p, Scratch s, int depth, long u, long last);

    /** The entity only turns: a step of the update interval at the last end, or where it is ({@link #OFF_PATH}). */
    abstract void turn(Scratch s, int depth);

    /** Coordinate {@code axis} (0 to 2) of the handler's own position: the end of the last update. */
    abstract double target(double[] w, int o, int axis);

    /**
     * The first position after a vehicle no model follows ({@link TrackedPlayer#onPutOff}): the step starts wherever
     * the entity was put down in view, or it is still on its way through the steps before the ride. All of it is fog
     * until the new end is reached. {@code atOnce}: as in {@link #appendRestated}.
     */
    abstract void fromAnywhere(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce);

    /** One {@code interpolate()} of work row {@code depth}, whose successors go into {@code next}. */
    abstract void step(TrackedPlayer p, Generation next, Scratch s, boolean coarse, int depth, long count,
                       double clock, boolean optional);

    /**
     * The slack of the smallest row that holds both, or +infinity if that is more than {@code most} or they are not on
     * one path.
     */
    abstract double joined(double[] a, int ao, double[] b, int bo, double most);

    /** Row {@code ao} of the next generation takes in {@code b}'s row {@code bo}, which is on one path with it. */
    abstract void join(Scratch s, int ao, double[] b, int bo);

    /**
     * Row {@code ao} of the next generation takes in {@code b}'s row {@code bo} with another queue: the steps both end
     * with stay, the way either has before them becomes fog. False if they have no end in common.
     */
    abstract boolean joinInFog(Scratch s, int ao, double[] b, int bo);

    // ---- rows

    /** The client may have run any number of ticks since the last simulated one ({@link #UNSEEN}). */
    void unseenTicks(int b) {
        rows[b * ROW + FLAGS] = (int) rows[b * ROW + FLAGS] | UNSEEN;
    }

    int stepCount(int b) {
        return (int) rows[b * ROW + COUNT];
    }

    /** Coordinate {@code axis} (0 to 2) of where step {@code i} of row {@code b} ends. */
    double stepEnd(int b, int i, int axis) {
        return rows[b * ROW + STEPS + i * STEP + axis];
    }

    void ensure(int branches) {
        if (rows.length < branches * ROW) {
            rows = Arrays.copyOf(rows, branches * ROW);
        }
    }

    /** The generation built by {@link #tick} becomes the current one. */
    void adopt(Scratch s, int count) {
        for (int b = 0; b < count; b++) {
            copy(s.next, b * ROW, rows, b * ROW);
        }
    }

    /**
     * The successors of branch {@code b}, with updates applied up to {@code count}, into {@code next}.
     */
    void advance(TrackedPlayer p, Generation next, boolean coarse, int b, long applied, long count,
                 double clock, boolean optional) {
        Scratch s = next.steps();
        copy(rows, b * ROW, s.work, 0);
        p.shown(b, s.shown, 0);
        emit(p, next, s, coarse, 0, applied, count, clock, optional);
    }

    /** Branch {@code b} as it is, into {@code next}: the client may not have ended a tick. */
    void keep(TrackedPlayer p, Generation next, boolean coarse, int b, long applied, double clock) {
        Scratch s = next.steps();
        copy(rows, b * ROW, s.work, 0);
        p.shown(b, s.shown, 0);
        insert(p, next, s, coarse, 0, applied, clock);
    }

    /**
     * {@code interpolateTo} for each packet: a step of its ticks ({@link UpdateQueue#updateTicks}) towards every end it
     * states, or one of n ticks where the last of them is the handler's own position or the packet only turns the
     * entity. A running interpolation ignores a packet that also has the last one's rotation, which is not known here:
     * both successors.
     */
    private void emit(TrackedPlayer p, Generation next, Scratch s, boolean coarse, int depth, long from,
                      long count, double clock, boolean optional) {
        double[] w = s.work;
        int o = depth * ROW;
        next.work += (int) (count - from) + 1;
        for (long u = from; u < count; u++) {
            if (p.queue.turnsOnly(u)) {
                turn(s, depth);
                continue;
            }
            long last = p.queue.lastOfPacket(u);
            double x = p.queue.updateX(last);
            double y = p.queue.updateY(last);
            double z = p.queue.updateZ(last);
            if (p.queue.placedAgain(u) || x != target(w, o, 0) || y != target(w, o, 1) || z != target(w, o, 2)
                    || ((int) w[o + FLAGS] & FRESH) != 0) {
                appendAll(p, s, depth, u, last);
                u = last;
                continue;
            }
            boolean follow = depth + 1 < DEPTH && follows(next);
            boolean atOnce = p.queue.startsAtOnce(u);
            if (last > u && strays(w, o)) {
                if (!follow) {
                    appendRound(p, s, depth, u, last);
                    u = last;
                    continue;
                }
                split(next, s, depth);
                appendAll(p, s, depth + 1, u, last);
                emit(p, next, s, coarse, depth + 1, last + 1, count, clock, optional);
                follow = follows(next);
            }
            float ticks = last > u ? n : ticks(p, u);
            if (idle(w, o)) {
                // No interpolation runs: the step is added whatever the rotation.
                appendRestated(s, depth, x, y, z, ticks, atOnce);
            } else if (follow) {
                split(next, s, depth);
                emit(p, next, s, coarse, depth + 1, last + 1, count, clock, optional);
                appendRestated(s, depth, x, y, z, ticks, atOnce);
            } else if (atOnce) {
                appendRound(p, s, depth, u, last);
            } else {
                appendLoose(s, depth, x, y, z, ticks);
            }
            u = last;
        }
        step(p, next, s, coarse, depth, count, clock, optional);
    }

    /** The steps {@code u} to {@code last} of a packet, for clients to which its end is a new one. */
    private void appendAll(TrackedPlayer p, Scratch s, int depth, long u, long last) {
        boolean atOnce = p.queue.startsAtOnce(u);
        if (p.queue.placedAgain(u)) {
            fromAnywhere(s, depth, p.queue.updateX(u), p.queue.updateY(u), p.queue.updateZ(u), ticks(p, u), atOnce);
            u++;
        } else if (atOnce) {
            startOver(s, depth);
        }
        for (; u <= last; u++) {
            append(s, depth, p.queue.updateX(u), p.queue.updateY(u), p.queue.updateZ(u), ticks(p, u));
        }
    }

    /** Whether both successors of an update are still followed in this tick: otherwise one stands for both. */
    private static boolean follows(Generation next) {
        return next.count < FEW && next.splits < SPLITS && !next.spent();
    }

    /** Work row {@code depth + 1} becomes one with row {@code depth}. */
    private static void split(Generation next, Scratch s, int depth) {
        next.splits++;
        copy(s.work, depth * ROW, s.work, depth * ROW + ROW);
        System.arraycopy(s.shown, depth * 4, s.shown, depth * 4 + 4, 4);
    }

    /** The ticks update {@code u} is walked in. */
    final float ticks(TrackedPlayer p, long u) {
        float ticks = p.queue.updateTicks(u);
        return ticks == 0.0F ? n : ticks;
    }

    // ---- steps

    static void step(double[] w, int o, int i, double x, double y, double z, double ticks) {
        int so = o + STEPS + i * STEP;
        w[so] = x;
        w[so + 1] = y;
        w[so + 2] = z;
        w[so + 3] = ticks;
        w[so + 4] = 0.0D;
    }

    static double targetX(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SX] : w[o + STEPS + (count - 1) * STEP];
    }

    static double targetY(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SY] : w[o + STEPS + (count - 1) * STEP + 1];
    }

    static double targetZ(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SZ] : w[o + STEPS + (count - 1) * STEP + 2];
    }

    static boolean sameStep(double[] a, int ao, int i, double[] b, int bo, int j) {
        int x = ao + STEPS + i * STEP;
        int y = bo + STEPS + j * STEP;
        return a[x] == b[y] && a[x + 1] == b[y + 1] && a[x + 2] == b[y + 2] && a[x + 3] == b[y + 3]
                && a[x + 4] == b[y + 4];
    }

    static boolean startsApart(double[] a, int ao, int i, double[] b, int bo, int j) {
        return start(a, ao, i, 0) != start(b, bo, j, 0) || start(a, ao, i, 1) != start(b, bo, j, 1)
                || start(a, ao, i, 2) != start(b, bo, j, 2);
    }

    /** Coordinate {@code axis} of where step {@code i} starts: the end of the one before it. */
    static double start(double[] w, int o, int i, int axis) {
        return i == 0 ? w[o + SX + axis] : w[o + STEPS + (i - 1) * STEP + axis];
    }

    // ---- merging

    /**
     * Adds work row {@code depth} to {@code next}, or merges it into one on the same path ({@link #joined}): while the
     * slack stays within {@link #MERGE_SLACK}, always with {@code coarse}.
     */
    final void insert(TrackedPlayer p, Generation next, Scratch s, boolean coarse, int depth,
                        long count, double clock) {
        double[] w = s.work;
        int o = depth * ROW;
        int best = -1;
        double bestSlack = Double.POSITIVE_INFINITY;
        for (int i = 0; i < next.count; i++) {
            if (next.applied(i) != count) {
                continue;
            }
            int io = i * ROW;
            double most = coarse && next.clock(i) == clock ? bestSlack
                    : Math.min(bestSlack, Math.max(MERGE_SLACK, Math.max(s.next[io + SLACK], w[o + SLACK])));
            double slack = joined(s.next, io, w, o, most);
            if (slack < bestSlack) {
                bestSlack = slack;
                best = i;
            }
        }
        if (best >= 0) {
            join(s, best * ROW, w, o);
            next.include(best, s.shown, depth * 4, clock);
            return;
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES && !next.packed) {
            thin(next);
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES && !next.packed) {
            // Little on one path: rows that have applied the same updates become one with fog where they differ.
            thinInFog(next);
            next.packed = next.count == TrackedPlayer.MAX_BRANCHES;
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES) {
            p.lose();
            return;
        }
        int into = next.count++;
        copy(w, o, s.next, into * ROW);
        next.set(into, count, s.shown, depth * 4, target(w, o, 0), target(w, o, 1), target(w, o, 2), clock);
    }

    /**
     * Merges rows on one path, the nearest in timing first, until {@link #ENOUGH} are left or none can be. The slack
     * that adds shrinks with every tick that more work is left than the type's update interval.
     */
    void thin(Generation next) {
        Scratch s = next.steps();
        double[] rows = s.next;
        double most = 4.0D * MERGE_SLACK;
        while (next.count > ENOUGH) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int i = 0; i < next.count; i++) {
                for (int j = next.count - 1; j > i; j--) {
                    if (next.applied(i) != next.applied(j)) {
                        continue;
                    }
                    double slack = joined(rows, i * ROW, rows, j * ROW, nearest);
                    if (slack >= nearest) {
                        continue;
                    }
                    if (slack <= most) {
                        join(s, i * ROW, rows, j * ROW);
                        drop(next, i, j);
                    } else {
                        nearest = slack;
                    }
                }
            }
            if (nearest == Double.POSITIVE_INFINITY) {
                return;
            }
            most = Math.max(4.0D * most, nearest);
        }
    }

    private void thinInFog(Generation next) {
        double[] rows = next.steps().next;
        for (int i = 0; i < next.count; i++) {
            for (int j = next.count - 1; j > i; j--) {
                if (next.applied(i) == next.applied(j) && joinInFog(next.steps(), i * ROW, rows, j * ROW)) {
                    drop(next, i, j);
                }
            }
        }
    }

    /** Row {@code j} is in row {@code i} now; the last one takes its place. */
    private static void drop(Generation next, int i, int j) {
        next.include(i, j);
        int last = --next.count;
        if (j != last) {
            double[] rows = next.steps().next;
            copy(rows, last * ROW, rows, j * ROW);
            next.move(last, j);
        }
    }

    static void ball(double[] ball, double x, double y, double z, double r) {
        ball[0] = x;
        ball[1] = y;
        ball[2] = z;
        ball[3] = r;
    }

    /** Grows {@code ball} to the smallest one that also holds the ball of radius {@code r} around the point. */
    static void grow(double[] ball, double x, double y, double z, double r) {
        double d = Math.sqrt(squared(x - ball[0], y - ball[1], z - ball[2]));
        double own = ball[3];
        if (d + r <= own) {
            return;
        }
        if (d + own <= r) {
            ball(ball, x, y, z, r);
            return;
        }
        double radius = 0.5D * (d + own + r);
        double f = (radius - own) / d;
        ball(ball, ball[0] + (x - ball[0]) * f, ball[1] + (y - ball[1]) * f, ball[2] + (z - ball[2]) * f,
                radius + Generation.ENCLOSE_SLACK);
    }

    static double squared(double x, double y, double z) {
        return x * x + y * y + z * z;
    }

    static void copy(double[] from, int fo, double[] to, int o) {
        System.arraycopy(from, fo, to, o, STEPS + (int) from[fo + COUNT] * STEP);
    }
}
