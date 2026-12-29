package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * The branches of one entity as a 26.4 client shows it on a server that states steps
 * ({@code SteppedInterpolationHandler}, docs/CLIENT-1.9.md "Other entities"). Updates queue up as steps with a weight,
 * and whatever is queued, the client is at the end {@link #TICKS} ticks after the last update:
 *
 * <pre>
 * startInterpolating:  add the steps; total += their weights; left = 3
 * advance:             a = total / left; total -= a; left -= 1; walk the steps, a weight of a in all
 * </pre>
 *
 * <p>So (total, left) is the whole timing of a queue, and every update sets {@code left} back: timings that differ come
 * three times closer with each of them. A row stands for the clients that have between {@code total} and {@code total}
 * minus its slack left to walk; its point is where the last of them is, the others are on the path ahead of it. A row
 * whose clients all agree has no slack and is the client's own float arithmetic, bit for bit.
 */
final class WeightRows extends QueueRows {

    /** {@code interpolationSteps} of a living entity. */
    static final int TICKS = 3;

    /** The handler's own position: the last update's end, which the entity may stop a rounding short of. */
    private static final int TARGET = 4;
    /** Ticks until the end is reached: the most and the fewest of any client of the row; 0: no interpolation runs. */
    static final int LEFT = 8;
    static final int LEAST = 10;
    /** The most weight any client of the row has left: a float value without slack. */
    static final int TOTAL = 9;
    /** How far off the path a client of the row may be, until {@link #HOLDS} more steps are walked. */
    static final int ERROR = 14;
    static final int HOLDS = 15;

    /** Rows on one path may be this far off it, per block of the step they are in and at all. */
    private static final double OFF = 1.0e-6D;
    /**
     * How far, by rounding, the weights of a client's steps may add up to another number than its total: what it leaves
     * unwalked at the end, or how much too early it is there.
     */
    private static final double LEFTOVER = 1.2e-5D;

    WeightRows(int capacity, boolean mob) {
        super(capacity, mob);
    }

    /** What float rounding in one tick can add between two clients with {@code weight} left: a few ulps. */
    private static double rounding(double weight) {
        return 2.0e-6D + 5.0e-7D * weight;
    }

    // ---- rows from other state

    @Override
    void rest(int b, double x, double y, double z) {
        inBall(rows, b * ROW, x, y, z, -1.0D);
        rows[b * ROW + FLAGS] = FRESH;
    }

    @Override
    void fog(int b, double x, double y, double z, double r, double tx, double ty, double tz, double work) {
        int o = b * ROW;
        if (work <= 0.0D) {
            inBall(rows, o, tx, ty, tz, -1.0D);
            return;
        }
        inBall(rows, o, x, y, z, r);
        busy(rows, o, work);
        step(rows, o, 0, tx, ty, tz, work);
        targets(rows, o, tx, ty, tz);
        rows[o + COUNT] = 1.0D;
    }

    @Override
    void offPath(int b, double x, double y, double z, double r, double work) {
        int o = b * ROW;
        inBall(rows, o, x, y, z, r);
        busy(rows, o, work);
        rows[o + FLAGS] = OFF_PATH;
    }

    private static void inBall(double[] w, int o, double x, double y, double z, double r) {
        Arrays.fill(w, o, o + STEPS, 0.0D);
        w[o + SX] = x;
        w[o + SY] = y;
        w[o + SZ] = z;
        w[o + SR] = r;
        targets(w, o, x, y, z);
    }

    private static void targets(double[] w, int o, double x, double y, double z) {
        w[o + TARGET] = x;
        w[o + TARGET + 1] = y;
        w[o + TARGET + 2] = z;
    }

    @Override
    double target(double[] w, int o, int axis) {
        return w[o + TARGET + axis];
    }

    /** Any timing with at most {@code weight} left. */
    private static void busy(double[] w, int o, double weight) {
        w[o + TOTAL] = weight;
        w[o + SLACK] = weight;
        w[o + LEFT] = weight > 0.0D ? TICKS : 0.0D;
        w[o + LEAST] = 0.0D;
    }

    @Override
    double workAfter(double work, float ticks) {
        return TICKS;
    }

    @Override
    double mostWork(int b) {
        return rows[b * ROW + LEFT];
    }

    @Override
    boolean idle(double[] w, int o) {
        return w[o + LEFT] == 0.0D;
    }

    /** Whether the row is one client's, to the bit. */
    static boolean exact(double[] w, int o) {
        return w[o + SLACK] == 0.0D && w[o + ERROR] == 0.0D && w[o + LEFT] == w[o + LEAST];
    }

    // ---- a client tick

    @Override
    void step(TrackedPlayer p, Generation next, Scratch s, boolean coarse, int depth, long count,
              double clock, boolean optional) {
        double[] w = s.work;
        int o = depth * ROW;
        int flags = (int) w[o + FLAGS];
        if ((flags & UNSEEN) != 0) {
            anyTiming(w, o); // any number of ticks more
            if (!optional) {
                w[o + FLAGS] = flags & ~UNSEEN;
            }
        }
        double left = w[o + LEFT];
        if (left == 0.0D) {
            // No interpolation: what rounding left unwalked is dropped.
            if (!exact(w, o)) {
                off(w, o, fromEnd(w, o), 1);
            }
            w[o + COUNT] = 0.0D;
            w[o + TOTAL] = 0.0D;
            w[o + SLACK] = 0.0D;
        } else if (exact(w, o)) {
            float total = (float) w[o + TOTAL];
            float ahead = total / (float) left;
            w[o + TOTAL] = total - ahead;
            w[o + LEFT] = left - 1.0D;
            w[o + LEAST] = left - 1.0D;
            if (walk(w, o, ahead)) {
                w[o + TOTAL] = 0.0D;
                w[o + LEFT] = 0.0D;
                w[o + LEAST] = 0.0D;
            }
        } else {
            tick(w, o, (int) left);
        }
        show(s, depth);
        insert(p, next, s, coarse, depth, count, clock);
    }

    /** Each client of the row has walked any part of its steps, up to all of them. */
    static void anyTiming(double[] w, int o) {
        if (w[o + LEFT] > 0.0D) {
            w[o + SLACK] = w[o + TOTAL];
            w[o + LEAST] = 0.0D;
            stopsShort(w, o);
        }
    }

    /** {@code advance} for clients that differ: the last one walks as little as any may, the first as much. */
    private static void tick(double[] w, int o, int left) {
        if (left == 1) {
            // All of them are at the end, but for what each may have left unwalked; that counts until its next tick.
            double rest = 0.0D;
            if (w[o + COUNT] == 1.0D && w[o + SR] >= 0.0D) {
                stopsShort(w, o);
                pop(w, o);
                w[o + HOLDS] = 1.0D;
            } else {
                for (int i = (int) w[o + COUNT] - 1; i >= 0; i--) {
                    rest += w[o + STEPS + i * STEP + 3];
                }
                walkInexact(w, o, Math.max(0.0D, rest - LEFTOVER));
                rest = Math.min(rest, LEFTOVER);
            }
            w[o + TOTAL] = rest;
            w[o + SLACK] = Math.max(rest, rounding(0.0D));
            w[o + LEFT] = 0.0D;
            w[o + LEAST] = 0.0D;
            return;
        }
        double most = w[o + TOTAL];
        int least = (int) w[o + LEAST];
        double first = least <= 1 ? 0.0D
                : Math.max(0.0D, (most - w[o + SLACK] + LEFTOVER) * (1.0D - 1.0D / least) - LEFTOVER);
        // No weight that sets the pace: a step that a client may not have, and what rounding keeps out of its total.
        double loose = LEFTOVER;
        for (int i = (int) w[o + COUNT] - 1; i > 0; i--) {
            loose += w[o + STEPS + i * STEP + 4];
        }
        double last = Math.min(most, (most - loose) * (1.0D - 1.0D / left) + loose);
        if (least == 1) {
            stopsShort(w, o);
        }
        walkInexact(w, o, most - last);
        w[o + TOTAL] = last;
        w[o + SLACK] = last - first;
        w[o + LEFT] = left - 1;
        w[o + LEAST] = Math.max(0, least - 1);
    }

    /** {@code advanceToNextStep}: true once the queue is empty. Doubles, but every weight is a float. */
    private static boolean walk(double[] w, int o, double ahead) {
        float by = (float) ahead;
        while (w[o + COUNT] > 0.0D) {
            int so = o + STEPS;
            float weight = (float) w[so + 3];
            if (by < weight) {
                float a = by / weight;
                if (a > 0.0F) {
                    towards(w, o, (double) a);
                }
                w[so + 3] = weight - by;
                return false;
            }
            by -= weight;
            pop(w, o);
        }
        return true;
    }

    /** As {@link #walk} for the last client of a row with slack, whose weights are not rounded. */
    private static void walkInexact(double[] w, int o, double by) {
        while (w[o + COUNT] > 0.0D) {
            int so = o + STEPS;
            double weight = w[so + 3];
            if (by < weight) {
                towards(w, o, by / weight);
                w[so + 3] = weight - by;
                return;
            }
            by -= weight;
            pop(w, o);
        }
    }

    private static void towards(double[] w, int o, double a) {
        if (w[o + SR] < 0.0D || Restarts.closes(w, o, a)) {
            int so = o + STEPS;
            w[o + SX] = w[o + SX] + a * (w[so] - w[o + SX]);
            w[o + SY] = w[o + SY] + a * (w[so + 1] - w[o + SY]);
            w[o + SZ] = w[o + SZ] + a * (w[so + 2] - w[o + SZ]);
        }
    }

    /** The first step is walked: the next one starts where it ended. */
    private static void pop(double[] w, int o) {
        System.arraycopy(w, o + STEPS, w, o + SX, 3);
        w[o + SR] = -1.0D;
        w[o + FLAGS] = (int) w[o + FLAGS] & ~Restarts.CLOSING;
        int count = (int) w[o + COUNT] - 1;
        System.arraycopy(w, o + STEPS + STEP, w, o + STEPS, count * STEP);
        w[o + COUNT] = count;
        if (w[o + HOLDS] > 0.0D && --w[o + HOLDS] == 0.0D) {
            w[o + ERROR] = 0.0D;
        }
    }

    /** A client of the row may be at rest a rounding before the last end, and start its next step from there. */
    private static void stopsShort(double[] w, int o) {
        int count = (int) w[o + COUNT];
        if (count == 0) {
            return;
        }
        int so = o + STEPS + (count - 1) * STEP;
        double weight = w[so + 3];
        double length = Math.sqrt(squared(w[so] - start(w, o, count - 1, 0), w[so + 1] - start(w, o, count - 1, 1),
                w[so + 2] - start(w, o, count - 1, 2))) + (count == 1 ? Math.max(0.0D, w[o + SR]) : 0.0D);
        off(w, o, weight > LEFTOVER ? length * LEFTOVER / weight : length, count + 1);
    }

    /** How far the row's point is from the end of its last step; 0 without one. */
    private static double fromEnd(double[] w, int o) {
        return Math.sqrt(squared(w[o + SX] - targetX(w, o), w[o + SY] - targetY(w, o), w[o + SZ] - targetZ(w, o)));
    }

    private static void off(double[] w, int o, double error, int holds) {
        w[o + ERROR] = Math.max(w[o + ERROR], error);
        w[o + HOLDS] = Math.max(w[o + HOLDS], holds);
    }

    /** What the row shows now: the path from its last client to its first one. */
    private static void show(Scratch s, int depth) {
        shown(s.work, depth * ROW, s.ball);
        System.arraycopy(s.ball, 0, s.shown, depth * 4, 4);
    }

    static void shown(double[] w, int o, double[] ball) {
        boolean fog = w[o + SR] >= 0.0D;
        boolean closing = Restarts.closing(w, o);
        double x = w[o + SX];
        double y = w[o + SY];
        double z = w[o + SZ];
        ball(ball, x, y, z, fog ? w[o + SR] : 0.0D);
        double ahead = w[o + SLACK];
        int count = (int) w[o + COUNT];
        for (int i = 0; i < count && ahead > 0.0D; i++) {
            int so = o + STEPS + i * STEP;
            double weight = w[so + 3];
            if (ahead < weight) {
                if (i > 0 || !fog || closing) {
                    double a = ahead / weight;
                    grow(ball, x + a * (w[so] - x), y + a * (w[so + 1] - y), z + a * (w[so + 2] - z),
                            i == 0 && fog ? w[o + SR] * (1.0D - a) : 0.0D);
                }
                break;
            }
            ahead -= weight;
            x = w[so];
            y = w[so + 1];
            z = w[so + 2];
            grow(ball, x, y, z, 0.0D);
        }
        ball[3] += w[o + ERROR] + (exact(w, o) ? 0.0D : OFF);
    }

    // ---- steps

    @Override
    void append(Scratch s, int depth, double x, double y, double z, float ticks) {
        double[] w = s.work;
        int o = depth * ROW;
        boolean exact = exact(w, o);
        int flags = (int) w[o + FLAGS];
        if ((flags & OFF_PATH) != 0) {
            // From anywhere in the ball, n ticks if it restates the end it had: fog until this step is walked.
            double weight = w[o + TOTAL] + Math.max(n, ticks);
            w[o + SLACK] += Math.abs(ticks - n);
            w[o + TOTAL] = weight;
            step(w, o, 0, x, y, z, weight);
            w[o + COUNT] = 1.0D;
        } else {
            int count = (int) w[o + COUNT];
            if (count == MAX_STEPS) {
                firstTwoInFog(s, w, o);
                flags &= ~Restarts.CLOSING;
                exact = false;
                count--;
            }
            step(w, o, count, x, y, z, ticks);
            w[o + COUNT] = count + 1;
            w[o + TOTAL] = exact ? (float) w[o + TOTAL] + ticks : w[o + TOTAL] + ticks;
        }
        targets(w, o, x, y, z);
        w[o + LEFT] = TICKS;
        w[o + LEAST] = TICKS;
        w[o + FLAGS] = flags & ~(FRESH | OFF_PATH);
    }

    private static void firstTwoInFog(Scratch s, double[] w, int o) {
        double[] ball = s.ball;
        ball(ball, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]));
        pathInto(ball, w, o, 2);
        System.arraycopy(ball, 0, w, o + SX, 4);
        double first = w[o + STEPS + 3];
        int count = (int) w[o + COUNT] - 1;
        System.arraycopy(w, o + STEPS + STEP, w, o + STEPS, count * STEP);
        w[o + STEPS + 3] += first;
        w[o + STEPS + 4] = 0.0D;
        w[o + COUNT] = count;
        w[o + SLACK] += rounding(w[o + TOTAL]);
    }

    @Override
    void startOver(Scratch s, int depth) {
        Restarts.startOver(s, depth * ROW);
    }

    @Override
    void appendRestated(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce) {
        double[] w = s.work;
        int o = depth * ROW;
        boolean strays = strays(w, o);
        if (atOnce) {
            startOver(s, depth);
        }
        if (!strays) {
            append(s, depth, x, y, z, n);
            return;
        }
        // To a client that turned where it had stopped short of that end, it is a new one.
        append(s, depth, x, y, z, Math.max(n, ticks));
        double more = Math.abs(ticks - n);
        w[o + SLACK] += more;
        w[o + STEPS + ((int) w[o + COUNT] - 1) * STEP + 4] = more;
    }

    @Override
    void appendLoose(Scratch s, int depth, double x, double y, double z, float ticks) {
        double[] w = s.work;
        int o = depth * ROW;
        double least = w[o + LEAST];
        double slack = w[o + SLACK];
        appendRestated(s, depth, x, y, z, ticks, false);
        // Those that ignore it have neither its weight nor its ticks.
        w[o + SLACK] = slack + loose(w, o);
        w[o + LEAST] = least;
    }

    /** Not every client of the row has the last step; its weight. */
    private static double loose(double[] w, int o) {
        int so = o + STEPS + ((int) w[o + COUNT] - 1) * STEP;
        w[so + 4] = w[so + 3];
        return w[so + 3];
    }

    @Override
    boolean strays(double[] w, int o) {
        // Those that turned where they had stopped short of it.
        return w[o + ERROR] > 0.0D;
    }

    @Override
    void appendRound(TrackedPlayer p, Scratch s, int depth, long u, long last) {
        double[] w = s.work;
        int o = depth * ROW;
        if (p.queue.startsAtOnce(u)) {
            Restarts.inFog(p.queue, s, o, u, last, n);
            return;
        }
        double least = w[o + LEFT] == 0.0D ? TICKS : w[o + LEAST];
        float total = 0.0F;
        for (long v = u; v <= last; v++) {
            float ticks = ticks(p, v);
            total += ticks;
            append(s, depth, p.queue.updateX(v), p.queue.updateY(v), p.queue.updateZ(v),
                    v == last ? ticks + Math.max(0.0F, n - total) : ticks);
            loose(w, o);
        }
        w[o + SLACK] = w[o + TOTAL];
        w[o + LEAST] = least;
    }

    @Override
    void turn(Scratch s, int depth) {
        double[] w = s.work;
        int o = depth * ROW;
        if (((int) w[o + FLAGS] & OFF_PATH) != 0) {
            // Wherever in the ball it is.
            w[o + TOTAL] += n;
            w[o + LEFT] = TICKS;
            w[o + LEAST] = TICKS;
            return;
        }
        if (exact(w, o)) {
            if (w[o + LEFT] == 0.0D) {
                targets(w, o, w[o + SX], w[o + SY], w[o + SZ]);
            }
        } else if (w[o + LEAST] == 0.0D) {
            // One that stands stays as far off the end as it stopped, until the step after this one is walked.
            if (w[o + LEFT] == 0.0D) {
                off(w, o, fromEnd(w, o), 1);
            }
            if (w[o + ERROR] > 0.0D) {
                w[o + HOLDS] = Math.max(w[o + HOLDS], w[o + COUNT] + 2.0D);
            }
        }
        append(s, depth, w[o + TARGET], w[o + TARGET + 1], w[o + TARGET + 2], n);
    }

    @Override
    void fromAnywhere(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce) {
        double[] w = s.work;
        int o = depth * ROW;
        boolean walking = w[o + LEFT] > 0.0D;
        double least = w[o + LEAST];
        w[o + SX] = x;
        w[o + SY] = y;
        w[o + SZ] = z;
        w[o + SR] = UpdateQueue.PUT_OFF_RADIUS;
        w[o + COUNT] = 0.0D;
        w[o + ERROR] = 0.0D;
        w[o + HOLDS] = 0.0D;
        w[o + FLAGS] = (int) w[o + FLAGS] | OFF_PATH;
        append(s, depth, x, y, z, ticks);
        if (walking) {
            // A running interpolation ignores the update if it restates its end: then its ticks are not to be walked.
            w[o + SLACK] = atOnce ? w[o + TOTAL] : Math.min(w[o + TOTAL], w[o + SLACK] + Math.max(n, ticks));
            w[o + LEAST] = least;
        }
    }

    // ---- merging

    @Override
    double joined(double[] a, int ao, double[] b, int bo, double most) {
        if (a[ao + FLAGS] != b[bo + FLAGS] || !sameTarget(a, ao, b, bo)) {
            return Double.POSITIVE_INFINITY;
        }
        double slack = holds(a, ao, b, bo) ? a[ao + SLACK] : holds(b, bo, a, ao) ? b[bo + SLACK] : cost(a, ao, b, bo);
        if (slack > most) {
            return Double.POSITIVE_INFINITY;
        }
        return (behind(a, ao, b, bo) ? apart(a, ao, b, bo) : apart(b, bo, a, ao)) >= 0.0D ? slack
                : Double.POSITIVE_INFINITY;
    }

    private static boolean sameTarget(double[] a, int ao, double[] b, int bo) {
        return a[ao + TARGET] == b[bo + TARGET] && a[ao + TARGET + 1] == b[bo + TARGET + 1]
                && a[ao + TARGET + 2] == b[bo + TARGET + 2];
    }

    /** Whether every timing of row {@code b} is one of row {@code a}. */
    private static boolean holds(double[] a, int ao, double[] b, int bo) {
        return a[ao + TOTAL] >= b[bo + TOTAL] && a[ao + TOTAL] - a[ao + SLACK] <= b[bo + TOTAL] - b[bo + SLACK]
                && a[ao + LEFT] >= b[bo + LEFT] && a[ao + LEAST] <= b[bo + LEAST];
    }

    /** The slack the row that holds both has, now or after a tick: more if they differ in the ticks they have left. */
    private static double cost(double[] a, int ao, double[] b, int bo) {
        double most = Math.max(a[ao + TOTAL], b[bo + TOTAL]);
        double first = Math.min(a[ao + TOTAL] - a[ao + SLACK], b[bo + TOTAL] - b[bo + SLACK]);
        double left = Math.max(a[ao + LEFT], b[bo + LEFT]);
        double least = Math.min(a[ao + LEAST], b[bo + LEAST]);
        double later = left <= 1.0D ? 0.0D
                : most * (1.0D - 1.0D / left) - (least <= 1.0D ? 0.0D : first * (1.0D - 1.0D / least));
        return Math.max(most - first, later);
    }

    /** Whether row {@code a}'s point is before row {@code b}'s, if they are on one path. */
    private static boolean behind(double[] a, int ao, double[] b, int bo) {
        return a[ao + COUNT] > b[bo + COUNT]
                || a[ao + COUNT] == b[bo + COUNT] && (a[ao + COUNT] == 0.0D || a[ao + STEPS + 3] >= b[bo + STEPS + 3]);
    }

    /** How far row {@code b}'s point is off row {@code a}'s path, which starts before it; -1: not on that path. */
    private static double apart(double[] a, int ao, double[] b, int bo) {
        int count = (int) b[bo + COUNT];
        int more = (int) a[ao + COUNT] - count;
        for (int i = count - 1; i > 0; i--) {
            if (!sameStep(a, ao, more + i, b, bo, i)) {
                return -1.0D;
            }
        }
        double x = b[bo + SX];
        double y = b[bo + SY];
        double z = b[bo + SZ];
        if (b[bo + SR] >= 0.0D && (more > 0 || a[ao + SR] != b[bo + SR] || x != a[ao + SX] || y != a[ao + SY]
                || z != a[ao + SZ])) {
            return -1.0D;
        }
        if (count == 0) {
            double off = more == 0 && b[bo + SR] >= 0.0D ? 0.0D
                    : Math.sqrt(squared(x - targetX(a, ao), y - targetY(a, ao), z - targetZ(a, ao)));
            return off <= OFF ? off : -1.0D;
        }
        int at = ao + STEPS + more * STEP;
        int bt = bo + STEPS;
        if (a[at] != b[bt] || a[at + 1] != b[bt + 1] || a[at + 2] != b[bt + 2] || a[at + 4] != b[bt + 4]) {
            return -1.0D;
        }
        if (more == 0 && a[ao + SR] >= 0.0D) {
            // In the fog: anywhere in the ball.
            return b[bo + SR] >= 0.0D
                    || squared(x - a[ao + SX], y - a[ao + SY], z - a[ao + SZ]) <= a[ao + SR] * a[ao + SR] ? 0.0D : -1.0D;
        }
        double whole = a[at + 3];
        double left = b[bt + 3];
        if (left > whole + OFF) {
            return -1.0D;
        }
        double sx = start(a, ao, more, 0);
        double sy = start(a, ao, more, 1);
        double sz = start(a, ao, more, 2);
        double f = whole <= 0.0D ? 1.0D : Math.max(0.0D, 1.0D - left / whole);
        double off = squared(sx + f * (a[at] - sx) - x, sy + f * (a[at + 1] - sy) - y, sz + f * (a[at + 2] - sz) - z);
        double length = squared(a[at] - sx, a[at + 1] - sy, a[at + 2] - sz);
        return off <= OFF * OFF * (1.0D + length) ? Math.sqrt(off) : -1.0D;
    }

    @Override
    void join(Scratch s, int ao, double[] b, int bo) {
        double[] a = s.next;
        boolean behind = behind(a, ao, b, bo);
        double off = behind ? apart(a, ao, b, bo) : apart(b, bo, a, ao);
        double astray = off < 1.0e-12D ? 0.0D : off;
        double most = Math.max(a[ao + TOTAL], b[bo + TOTAL]);
        double first = Math.min(a[ao + TOTAL] - a[ao + SLACK], b[bo + TOTAL] - b[bo + SLACK]);
        double left = Math.max(a[ao + LEFT], b[bo + LEFT]);
        double least = Math.min(a[ao + LEAST], b[bo + LEAST]);
        // Each one's error lasts as long as it did, counted in the steps of the one behind.
        int more = Math.abs((int) a[ao + COUNT] - (int) b[bo + COUNT]);
        double errorA = a[ao + ERROR];
        double errorB = b[bo + ERROR];
        double error = Math.max(errorA, errorB);
        double holdsA = errorA == 0.0D ? 0.0D : a[ao + HOLDS] + (behind ? 0 : more);
        double holdsB = errorB == 0.0D ? 0.0D : b[bo + HOLDS] + (behind ? more : 0);
        boolean same = off == 0.0D && more == 0 && first == most && left == least && exact(a, ao) && exact(b, bo)
                && (a[ao + COUNT] == 0.0D || a[ao + STEPS + 3] == b[bo + STEPS + 3]);
        if (!behind) {
            copy(b, bo, a, ao);
        }
        a[ao + TOTAL] = most;
        a[ao + SLACK] = same ? 0.0D : Math.max(most - first, rounding(most));
        a[ao + LEFT] = left;
        a[ao + LEAST] = least;
        a[ao + ERROR] = error + astray;
        a[ao + HOLDS] = Math.max(Math.max(holdsA, holdsB), astray > 0.0D ? more + 1 : 0);
    }

    @Override
    boolean joinInFog(Scratch s, int ao, double[] b, int bo) {
        double[] a = s.next;
        if (!sameTarget(a, ao, b, bo) || (((int) a[ao + FLAGS] | (int) b[bo + FLAGS]) & OFF_PATH) != 0) {
            return false;
        }
        int na = (int) a[ao + COUNT];
        int nb = (int) b[bo + COUNT];
        int most = Math.min(Math.min(na, nb), MAX_STEPS) - 1;
        int same = 0;
        // Of the steps in common the first starts where the fog ends.
        while (same < most && sameStep(a, ao, na - 1 - same, b, bo, nb - 1 - same)) {
            same++;
        }
        while (same > 0 && startsApart(a, ao, na - same, b, bo, nb - same)) {
            same--;
        }
        double common = 0.0D;
        for (int i = 0; i < same; i++) {
            common += a[ao + STEPS + (na - 1 - i) * STEP + 3];
        }
        double[] ball = s.ball;
        ball(ball, a[ao + SX], a[ao + SY], a[ao + SZ], Math.max(0.0D, a[ao + SR]));
        pathInto(ball, a, ao, na - same);
        grow(ball, b[bo + SX], b[bo + SY], b[bo + SZ], Math.max(0.0D, b[bo + SR]));
        pathInto(ball, b, bo, nb - same);
        double fx = start(a, ao, na - same, 0);
        double fy = start(a, ao, na - same, 1);
        double fz = start(a, ao, na - same, 2);
        double total = Math.max(a[ao + TOTAL], b[bo + TOTAL]);
        double first = Math.min(a[ao + TOTAL] - a[ao + SLACK], b[bo + TOTAL] - b[bo + SLACK]);
        System.arraycopy(a, ao + STEPS + (na - same) * STEP, a, ao + STEPS + STEP, same * STEP);
        step(a, ao, 0, fx, fy, fz, Math.max(0.0D, total - common));
        a[ao + COUNT] = same + 1;
        System.arraycopy(ball, 0, a, ao + SX, 4);
        a[ao + TOTAL] = total;
        a[ao + SLACK] = total - first;
        a[ao + LEFT] = Math.max(a[ao + LEFT], b[bo + LEFT]);
        a[ao + LEAST] = Math.min(a[ao + LEAST], b[bo + LEAST]);
        a[ao + ERROR] = Math.max(a[ao + ERROR], b[bo + ERROR]);
        a[ao + HOLDS] = same + 2;
        int flags = ((int) a[ao + FLAGS] | (int) b[bo + FLAGS]) & ~Restarts.CLOSING;
        a[ao + FLAGS] = ((int) a[ao + FLAGS] & (int) b[bo + FLAGS] & FRESH) != 0 ? flags : flags & ~FRESH;
        return true;
    }

    /** Grows {@code ball} over the ends of the row's first {@code steps} steps. */
    static void pathInto(double[] ball, double[] w, int o, int steps) {
        for (int i = 0; i < steps; i++) {
            int so = o + STEPS + i * STEP;
            grow(ball, w[so], w[so + 1], w[so + 2], 0.0D);
        }
    }
}
