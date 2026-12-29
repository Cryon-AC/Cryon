package com.rajozost.anticheat.core.tracking;

import java.util.Arrays;

/**
 * The branches of one entity as a 26.3 client shows it ({@code SteppedInterpolationHandler}, docs/CLIENT-1.9.md "Other
 * entities"): updates do not restart the interpolation but queue up as steps, each walked in a straight line over its
 * number of ticks, faster the more work is left. What the entity shows next then depends on the whole queue and on
 * three floats, so a branch of {@link TrackedPlayer} has a row here: the queue, where its first step started, and
 *
 * <pre>
 * getNewPositionAndRotation: while (c &gt;= offset) { c -= offset; start = step; drop step }  shown = lerp(c / offset)
 * advance:                   speed = lerp(1 / n, speed, max(work / n, 1)); t = min(speed, work); c += t; work -= t
 * </pre>
 *
 * with {@code n} the type's update interval. {@code work} is what is left of all steps, and {@code c + work} is always
 * the steps' ticks plus one, so (work, speed) is the whole timing of a queue.
 *
 * <p><b>Timing slack.</b> Which tick handled an update is often not known until a tick later, and since nothing
 * restarts, branches that differ in it never meet exactly, they only come closer. So a row stands for every timing
 * within {@link #SLACK} of its own, in a norm in which no tick takes two timings further apart ({@link #norm}); rows
 * with the same queue merge once one small slack holds both, and the shown ball covers the stretch of path the slack
 * stands for. A row without slack is the client's own float arithmetic, bit for bit.
 *
 * <p><b>Fog.</b> Where even the queue is not known (branches beyond {@link TrackedPlayer#MAX_BRANCHES}, tracking
 * resumed, more ticks without a flying packet than are followed), the first step is a ball: until its work is done the
 * entity is somewhere in it, then exactly at its end, from which the known steps go on.
 */
final class StepRows extends QueueRows {

    /** A ball around everything walked before the oldest of the {@link #PAST} steps; radius below 0: nothing was. */
    private static final int OLD = 4;
    /** currentStepTicks, remainingTicks and interpolationSpeed: float values. */
    private static final int C = 8;
    private static final int WORK = 9;
    private static final int SPEED = 10;
    /** How many steps walked before S are kept, for the slack that reaches back there. */
    private static final int WALKED = 14;
    /** With slack: no timing of the row has more work left or a higher speed than this (nor a speed below 1). */
    private static final int TOP_WORK = 15;
    private static final int TOP_SPEED = 16;
    /** Those steps, the last one first: where each started and its ticks. */
    private static final int PAST = 17;
    private static final int PAST_STEP = 4;
    private static final int MAX_WALKED = (STEPS - PAST) / PAST_STEP;
    /** How far c and work, rounded apart from each other every tick, may drift from their fixed sum. */
    private static final double DRIFT = 2.0e-5D;
    private final double normCross;
    private final double normSpeed;
    /** How much work a slack of 1 stands for at most, in the norm. */
    private final double workPerSlack;
    /** What a tick leaves of the distance between two timings while both have at least n ticks of work. */
    private final double kept;
    /** The speed at which it does. */
    private final double speedPerSlack;

    StepRows(int capacity, boolean mob) {
        super(capacity, mob);
        // Quadratic forms w^2 + 2 * cross * w * v + speed * v^2 that both linear pieces of advance (work above and
        // below n) never increase; StepRowsTest checks it.
        normCross = mob ? -2.0D : -1.0D;
        normSpeed = mob ? 10.0D : 3.0D;
        workPerSlack = Math.sqrt(normSpeed / (normSpeed - normCross * normCross));
        kept = mob ? 0.9354D : 0.8432D;
        speedPerSlack = -normCross / (normSpeed - normCross * normCross) / workPerSlack;
    }

    /** What float rounding in one tick can add between two timings with {@code work} left: a few ulps. */
    private static double rounding(double work) {
        return 2.0e-6D + 5.0e-7D * work;
    }

    double norm(double work, double speed) {
        return Math.sqrt(work * work + 2.0D * normCross * work * speed + normSpeed * speed * speed);
    }

    // ---- rows from other state

    @Override
    void rest(int b, double x, double y, double z) {
        int o = b * ROW;
        Arrays.fill(rows, o, o + STEPS, 0.0D);
        rows[o + SX] = x;
        rows[o + SY] = y;
        rows[o + SZ] = z;
        rows[o + SR] = -1.0D;
        rows[o + OLD + 3] = -1.0D;
        rows[o + C] = 1.0D;
        rows[o + SPEED] = 1.0D;
        rows[o + FLAGS] = FRESH;
    }

    @Override
    void fog(int b, double x, double y, double z, double r, double tx, double ty, double tz, double work) {
        int o = b * ROW;
        inBall(rows, o, x, y, z, r, work);
        rows[o + COUNT] = 1.0D;
        rows[o + C] = 1.0D;
        step(rows, o, 0, tx, ty, tz, rows[o + WORK]);
    }

    @Override
    void offPath(int b, double x, double y, double z, double r, double work) {
        stayInBall(rows, b * ROW, x, y, z, r, work);
    }

    @Override
    void turn(Scratch s, int depth) {
        double[] w = s.work;
        int o = depth * ROW;
        int flags = (int) w[o + FLAGS];
        if ((flags & OFF_PATH) == 0) {
            append(s, depth, targetX(w, o), targetY(w, o), targetZ(w, o), n);
            return;
        }
        // Wherever in the ball it is.
        stayInBall(w, o, w[o + SX], w[o + SY], w[o + SZ], w[o + SR], (w[o + SLACK] == 0.0D ? 0.0D : w[o + TOP_WORK]) + n);
        w[o + FLAGS] = flags;
    }

    private void stayInBall(double[] w, int o, double x, double y, double z, double r, double work) {
        inBall(w, o, x, y, z, r, work);
        w[o + SLACK] = Math.max(norm(work, Math.max(1.0D, work / n) - 1.0D), work) + rounding(work);
        w[o + WORK] = 0.0D;
        w[o + SPEED] = 1.0D;
        w[o + C] = 1.0D;
        w[o + FLAGS] = OFF_PATH;
    }

    private void inBall(double[] w, int o, double x, double y, double z, double r, double work) {
        Arrays.fill(w, o, o + STEPS, 0.0D);
        double top = Math.max(1.0D, work / n);
        double dw = 0.5D * work;
        double ds = 0.5D * (top - 1.0D);
        w[o + SX] = x;
        w[o + SY] = y;
        w[o + SZ] = z;
        w[o + SR] = r;
        w[o + OLD + 3] = -1.0D;
        w[o + WORK] = (float) dw;
        w[o + SPEED] = (float) (1.0D + ds);
        w[o + SLACK] = Math.max(norm(dw, ds), norm(dw, -ds)) + rounding(work);
        w[o + TOP_WORK] = work;
        w[o + TOP_SPEED] = top;
    }

    @Override
    double workAfter(double work, float ticks) {
        return work + Math.max(3.0F, ticks);
    }

    @Override
    double mostWork(int b) {
        int o = b * ROW;
        return rows[o + SLACK] == 0.0D ? rows[o + WORK] : rows[o + TOP_WORK];
    }

    @Override
    boolean idle(double[] w, int o) {
        return w[o + COUNT] == 0.0D && w[o + SLACK] == 0.0D;
    }

    // ---- a client tick

    @Override
    void step(TrackedPlayer p, Generation next, Scratch s, boolean coarse, int depth, long count,
                      double clock, boolean optional) {
        double[] w = s.work;
        int o = depth * ROW;
        if (((int) w[o + FLAGS] & UNSEEN) != 0) {
            // Any number of ticks more: every timing from this one to all steps walked.
            widen(w, o, 0.0D, 1.0D, 0.0D, 0.0D, 1.0D);
            if (!optional) {
                w[o + FLAGS] = (int) w[o + FLAGS] & ~UNSEEN;
            }
        }
        while (w[o + COUNT] > 0.0D && w[o + C] >= w[o + STEPS + 3]) {
            pop(s, o);
        }
        show(s, depth);
        float work = (float) w[o + WORK];
        float speed = (float) w[o + SPEED];
        double slack = w[o + SLACK];
        if (w[o + COUNT] == 0.0D && slack <= DRIFT && work == 0.0F && speed == 1.0F) {
            // At rest: nothing of the timing matters any more.
            w[o + C] = 1.0D;
            w[o + SLACK] = 0.0D;
            insert(p, next, s, coarse, depth, count, clock);
            return;
        }
        float ticks = nextSpeed(speed, work);
        if (slack == 0.0D) {
            if (ticks < work) {
                w[o + SPEED] = ticks;
            } else {
                ticks = work;
                w[o + SPEED] = 1.0D;
            }
            w[o + C] = (float) w[o + C] + ticks;
            w[o + WORK] = work - ticks;
            insert(p, next, s, coarse, depth, count, clock);
            return;
        }
        // The last step's work ends for the timings with no more left than they walk now: those start afresh (work 0,
        // speed 1), the others go on, so a slack on both sides of that becomes two rows.
        double topWork = w[o + TOP_WORK];
        double most = topWork - nextSpeed(1.0D, topWork) + rounding(work);
        double left = (double) work - (double) ticks;
        double band = workPerSlack * slack + rounding(work);
        if (left <= band) {
            int copy = depth + 1;
            copy(w, o, w, o + ROW);
            System.arraycopy(s.shown, depth * 4, s.shown, copy * 4, 4);
            finish(w, o + ROW);
            insert(p, next, s, coarse, copy, count, clock);
            if (left < -band || most <= 2.0D * rounding(work)) {
                return;
            }
        }
        // Work left below 0 is not there: of the timing ball only the part above it goes on, which the ball around its
        // cut holds (centre on the cut, nearest to the old one).
        double cut = Math.max(0.0D, -left) / workPerSlack;
        // As far as the way to another timing has at least n ticks of work, the two come closer.
        double near = Math.min(slack, Math.max(0.0D, ((double) work - n) / workPerSlack));
        slack = kept * near + (slack - near);
        float after = (float) Math.max(0.0D, left);
        w[o + C] = (float) (w[o + C] + (double) (work - after));
        w[o + WORK] = after;
        w[o + SPEED] = (float) (ticks + cut * speedPerSlack);
        w[o + SLACK] = Math.sqrt(Math.max(0.0D, slack * slack - cut * cut)) + rounding(work);
        w[o + TOP_WORK] = Math.max(0.0D, most);
        w[o + TOP_SPEED] = nextSpeed(w[o + TOP_SPEED], topWork) + rounding(work);
        tighten(w, o);
        insert(p, next, s, coarse, depth, count, clock);
    }

    /** The timing ball becomes the one around the most work and speed there can be, if that is smaller. */
    private void tighten(double[] w, int o) {
        double dw = 0.5D * w[o + TOP_WORK];
        double ds = 0.5D * (w[o + TOP_SPEED] - 1.0D);
        double slack = Math.max(norm(dw, ds), norm(dw, -ds)) + rounding(dw);
        if (slack < w[o + SLACK]) {
            float work = (float) dw;
            w[o + C] = (float) (w[o + C] + (w[o + WORK] - work));
            w[o + WORK] = work;
            w[o + SPEED] = (float) (1.0D + ds);
            w[o + SLACK] = slack;
        }
    }

    private double nextSpeed(double speed, double work) {
        return speed + (Math.max(work / n, 1.0D) - speed) / n;
    }

    /** {@code advance}: the speed of a tick that starts at {@code speed} with {@code work} ticks of steps left. */
    float nextSpeed(float speed, float work) {
        float target = Math.max(work / (float) n, 1.0F);
        return speed + 1.0F / (float) n * (target - speed);
    }

    /** How much work, at most, a timing of the row is behind the row's own on its path ({@code ahead}: ahead of it). */
    private double reach(double[] w, int o, boolean ahead) {
        double reach = Math.min(workPerSlack * w[o + SLACK], ahead ? w[o + WORK] : w[o + TOP_WORK] - w[o + WORK])
                + DRIFT;
        for (int i = (int) w[o + COUNT] - 1; i >= 0; i--) {
            reach += w[o + STEPS + i * STEP + 4];
        }
        return reach;
    }

    /** All of the row's steps are walked (they are dropped in the next tick). */
    private static void finish(double[] w, int o) {
        float ticks = 1.0F;
        int count = (int) w[o + COUNT];
        for (int i = 0; i < count; i++) {
            ticks += (float) w[o + STEPS + i * STEP + 3];
        }
        w[o + C] = ticks;
        w[o + WORK] = 0.0D;
        w[o + SPEED] = 1.0D;
        w[o + SLACK] = rounding(0.0D);
        w[o + TOP_WORK] = rounding(0.0D);
        w[o + TOP_SPEED] = 1.0D + rounding(0.0D);
    }

    /** The first step is walked: the next one starts where it ended. */
    private void pop(Scratch s, int o) {
        double[] w = s.work;
        double c = (float) w[o + C] - (float) w[o + STEPS + 3];
        if (w[o + SR] >= 0.0D) {
            System.arraycopy(w, o + SX, w, o + OLD, 4);
            w[o + WALKED] = 0.0D;
        } else {
            int walked = (int) w[o + WALKED];
            if (walked == MAX_WALKED) {
                walked--;
                old(s, w, o, walked);
            }
            System.arraycopy(w, o + PAST, w, o + PAST + PAST_STEP, walked * PAST_STEP);
            System.arraycopy(w, o + SX, w, o + PAST, 3);
            w[o + PAST + 3] = walkedTicks(w, o, 0);
            w[o + WALKED] = walked + 1;
        }
        System.arraycopy(w, o + STEPS, w, o + SX, 3);
        w[o + SR] = -1.0D;
        w[o + C] = c;
        int count = (int) w[o + COUNT] - 1;
        System.arraycopy(w, o + STEPS + STEP, w, o + STEPS, count * STEP);
        w[o + COUNT] = count;
        if (w[o + OLD + 3] >= 0.0D && (w[o + SLACK] == 0.0D || reach(w, o, false) <= c + pastTicks(w, o))) {
            // No timing is that far behind any more.
            w[o + OLD + 3] = -1.0D;
        }
    }

    /** The ticks every timing of the row walks step {@code i} for: none of a loose one's. */
    private static double walkedTicks(double[] w, int o, int i) {
        int so = o + STEPS + i * STEP;
        return w[so + 4] > 0.0D ? 0.0D : w[so + 3];
    }

    private static double pastTicks(double[] w, int o) {
        double ticks = 0.0D;
        for (int i = (int) w[o + WALKED] - 1; i >= 0; i--) {
            ticks += w[o + PAST + i * PAST_STEP + 3];
        }
        return ticks;
    }

    /** Everything walked before step {@code from} of the past goes into the ball of what is older. */
    private static void old(Scratch s, double[] w, int o, int from) {
        double[] ball = s.ball;
        int first = o + PAST + (from - 1) * PAST_STEP;
        if (from == 0) {
            ball(ball, w[o + SX], w[o + SY], w[o + SZ], 0.0D);
        } else {
            ball(ball, w[first], w[first + 1], w[first + 2], 0.0D);
        }
        pastInto(ball, w, o, from);
        System.arraycopy(ball, 0, w, o + OLD, 4);
        w[o + WALKED] = from;
    }

    /** Grows {@code ball} over what the row walked before step {@code from} of its past. */
    private static void pastInto(double[] ball, double[] w, int o, int from) {
        for (int i = from; i < (int) w[o + WALKED]; i++) {
            int po = o + PAST + i * PAST_STEP;
            grow(ball, w[po], w[po + 1], w[po + 2], 0.0D);
        }
        if (w[o + OLD + 3] >= 0.0D) {
            grow(ball, w[o + OLD], w[o + OLD + 1], w[o + OLD + 2], w[o + OLD + 3]);
        }
    }

    /** What the row shows now: the point its timing is at, and the path its slack reaches back and ahead of it. */
    private void show(Scratch s, int depth) {
        double[] w = s.work;
        int o = depth * ROW;
        double[] out = s.shown;
        int d = depth * 4;
        int count = (int) w[o + COUNT];
        double c = w[o + C];
        boolean exact = w[o + SLACK] == 0.0D;
        boolean ball = w[o + SR] >= 0.0D;
        if (count == 0 || ball) {
            out[d] = w[o + SX];
            out[d + 1] = w[o + SY];
            out[d + 2] = w[o + SZ];
            out[d + 3] = ball ? w[o + SR] : 0.0D;
        } else {
            double a = (double) ((float) c / (float) w[o + STEPS + 3]);
            out[d] = w[o + SX] + a * (w[o + STEPS] - w[o + SX]);
            out[d + 1] = w[o + SY] + a * (w[o + STEPS + 1] - w[o + SY]);
            out[d + 2] = w[o + SZ] + a * (w[o + STEPS + 2] - w[o + SZ]);
            out[d + 3] = 0.0D;
        }
        if (exact) {
            return;
        }
        double x = out[d];
        double y = out[d + 1];
        double z = out[d + 2];
        double far = 0.0D;
        // Ahead: the steps the slack covers, the last one in part (inside the fog: the ball).
        double left = reach(w, o, true);
        double at = c;
        double fromX = x;
        double fromY = y;
        double fromZ = z;
        for (int i = 0; i < count && left > 0.0D; i++) {
            int so = o + STEPS + i * STEP;
            double here = Math.max(0.0D, w[so + 3] - at);
            if (left >= here || i > 0 || !ball) {
                far = Math.max(far, along(x, y, z, fromX, fromY, fromZ, w, so, left, here));
            }
            left -= here;
            at = 0.0D;
            fromX = w[so];
            fromY = w[so + 1];
            fromZ = w[so + 2];
        }
        // Back: to the start of this step, then the past.
        if (!ball) {
            left = reach(w, o, false);
            far = Math.max(far, along(x, y, z, x, y, z, w, o + SX, left, c));
            left -= c;
            fromX = w[o + SX];
            fromY = w[o + SY];
            fromZ = w[o + SZ];
            int walked = (int) w[o + WALKED];
            for (int i = 0; i < walked && left > 0.0D; i++) {
                int po = o + PAST + i * PAST_STEP;
                far = Math.max(far, along(x, y, z, fromX, fromY, fromZ, w, po, left, w[po + 3]));
                left -= w[po + 3];
                fromX = w[po];
                fromY = w[po + 1];
                fromZ = w[po + 2];
            }
            if (left > 0.0D && w[o + OLD + 3] >= 0.0D) {
                double old = Math.sqrt(squared(w[o + OLD] - x, w[o + OLD + 1] - y, w[o + OLD + 2] - z))
                        + w[o + OLD + 3];
                far = Math.max(far, old * old);
            }
        }
        out[d + 3] = Math.max(out[d + 3], Math.sqrt(far)) + Generation.ENCLOSE_SLACK;
    }

    /**
     * The square of how far from (x, y, z) the way from {@code from} to the point at {@code to} gets in {@code left}
     * of its {@code ticks} (its start is counted already, and a line is farthest at an end).
     */
    private static double along(double x, double y, double z, double fromX, double fromY, double fromZ, double[] w,
                                int to, double left, double ticks) {
        double f = left >= ticks ? 1.0D : left / ticks;
        return squared(fromX + (w[to] - fromX) * f - x, fromY + (w[to + 1] - fromY) * f - y,
                fromZ + (w[to + 2] - fromZ) * f - z);
    }

    // ---- steps

    @Override
    void append(Scratch s, int depth, double x, double y, double z, float ticks) {
        double[] w = s.work;
        int o = depth * ROW;
        int count = (int) w[o + COUNT];
        if (count == 0) {
            // setStartingPoint: from where it stands, one tick in.
            w[o + C] = 1.0D - w[o + WORK];
        } else if (count == MAX_STEPS) {
            // The first two steps become fog.
            double[] ball = s.ball;
            ball(ball, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]));
            pathInto(ball, w, o, 2);
            startInFog(w, o, ball);
            double first = w[o + STEPS + 3];
            System.arraycopy(w, o + STEPS + STEP, w, o + STEPS, (count - 1) * STEP);
            w[o + STEPS + 3] += first;
            w[o + STEPS + 4] = 0.0D;
            count--;
        }
        step(w, o, count, x, y, z, ticks);
        w[o + COUNT] = count + 1;
        w[o + WORK] = (float) w[o + WORK] + ticks;
        w[o + TOP_WORK] += ticks;
        int flags = (int) w[o + FLAGS];
        w[o + FLAGS] = flags & ~(FRESH | OFF_PATH);
        if ((flags & OFF_PATH) != 0) {
            // It starts from anywhere in the ball, not from the last end: fog until this step is walked (n ticks if it
            // restates that end).
            fogAll(s, depth);
            if (w[o + SLACK] == 0.0D) {
                w[o + TOP_WORK] = w[o + WORK];
                w[o + TOP_SPEED] = w[o + SPEED];
            }
            w[o + TOP_WORK] += Math.max(0.0D, n - ticks);
            w[o + SLACK] += Math.abs(ticks - n);
        }
    }

    @Override
    void fromAnywhere(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce) {
        double[] w = s.work;
        int o = depth * ROW;
        boolean walking = w[o + COUNT] > 0.0D || w[o + SLACK] > 0.0D;
        ball(s.ball, x, y, z, UpdateQueue.PUT_OFF_RADIUS);
        startInFog(w, o, s.ball);
        w[o + FLAGS] = (int) w[o + FLAGS] | OFF_PATH;
        append(s, depth, x, y, z, ticks);
        if (walking) {
            // A running interpolation ignores the update if it restates its end: then its ticks are not to be walked.
            w[o + SLACK] += n;
        }
    }

    /**
     * A step of n ticks at the last end that may not be there: one of n/2 ticks, give or take as much. On the way to
     * that end the row's timings then are up to n/2 further apart than their work says ({@link #reach}).
     */
    @Override
    void appendRestated(Scratch s, int depth, double x, double y, double z, float ticks, boolean atOnce) {
        append(s, depth, x, y, z, n);
    }

    @Override
    boolean strays(double[] w, int o) {
        return false;
    }

    @Override
    void appendRound(TrackedPlayer p, Scratch s, int depth, long u, long last) {
        throw new IllegalStateException();
    }

    @Override
    double target(double[] w, int o, int axis) {
        int count = (int) w[o + COUNT];
        return w[(count == 0 ? o + SX : o + STEPS + (count - 1) * STEP) + axis];
    }

    @Override
    void appendLoose(Scratch s, int depth, double x, double y, double z, float ticks) {
        double[] w = s.work;
        int o = depth * ROW;
        append(s, depth, x, y, z, 0.5F * n);
        if (w[o + SLACK] == 0.0D) {
            w[o + TOP_WORK] = w[o + WORK];
            w[o + TOP_SPEED] = w[o + SPEED];
        }
        w[o + TOP_WORK] += 0.5D * n;
        w[o + STEPS + ((int) w[o + COUNT] - 1) * STEP + 4] = 0.5D * n;
        w[o + SLACK] += 0.5D * n + rounding(w[o + WORK]);
    }

    /** The first step is fog in {@code ball}, which also holds what was before it. */
    private static void startInFog(double[] w, int o, double[] ball) {
        System.arraycopy(ball, 0, w, o + SX, 4);
        w[o + OLD + 3] = -1.0D;
        w[o + WALKED] = 0.0D;
    }

    /** All steps become one of fog with the same work and end. */
    private void fogAll(Scratch s, int depth) {
        double[] w = s.work;
        int o = depth * ROW;
        int count = (int) w[o + COUNT];
        double[] ball = s.ball;
        ball(ball, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]));
        pathInto(ball, w, o, count);
        double tx = targetX(w, o);
        double ty = targetY(w, o);
        double tz = targetZ(w, o);
        double ticks = 0.0D;
        for (int i = 0; i < count; i++) {
            ticks += w[o + STEPS + i * STEP + 3];
        }
        if (count == 0) {
            ticks = 1.0D;
            w[o + C] = 2.0D - w[o + WORK];
        }
        startInFog(w, o, ball);
        step(w, o, 0, tx, ty, tz, ticks);
        w[o + COUNT] = 1.0D;
    }

    // ---- merging

    /**
     * Whether two rows' timings lie on one path: the same steps, or one has only walked the other's first ones already.
     */
    private boolean onePath(double[] a, int ao, double[] b, int bo) {
        if (a[ao + COUNT] < b[bo + COUNT]) {
            return onePath(b, bo, a, ao);
        }
        if (a[ao + FLAGS] != b[bo + FLAGS]) {
            return false;
        }
        int more = (int) a[ao + COUNT] - (int) b[bo + COUNT];
        if (more == 0) {
            for (int i = SX; i <= SR; i++) {
                if (a[ao + i] != b[bo + i]) {
                    return false;
                }
            }
        } else {
            if (b[bo + SR] >= 0.0D || startsApart(b, bo, 0, a, ao, more)) {
                return false;
            }
            if (!samePast(a, ao, more, b, bo)) {
                return false;
            }
        }
        int skip = more * STEP;
        int end = STEPS + (int) b[bo + COUNT] * STEP;
        for (int i = STEPS; i < end; i++) {
            if (a[ao + skip + i] != b[bo + i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether what row {@code b} walked before its first step, as far back as its slack reaches, is what row {@code a}
     * has before its step {@code more}.
     */
    private boolean samePast(double[] a, int ao, int more, double[] b, int bo) {
        double left = behind(b, bo);
        for (int i = 0; left > 0.0D; i++) {
            if (i == (int) b[bo + WALKED]) {
                return b[bo + OLD + 3] < 0.0D;
            }
            int po = bo + PAST + i * PAST_STEP;
            int step = more - 1 - i;
            if (step >= 0) {
                if (b[po] != start(a, ao, step, 0) || b[po + 1] != start(a, ao, step, 1)
                        || b[po + 2] != start(a, ao, step, 2) || b[po + 3] != walkedTicks(a, ao, step)
                        || step == 0 && a[ao + SR] >= 0.0D) {
                    return false;
                }
            } else {
                int other = -1 - step;
                int qo = ao + PAST + other * PAST_STEP;
                if (other >= (int) a[ao + WALKED] || b[po] != a[qo] || b[po + 1] != a[qo + 1]
                        || b[po + 2] != a[qo + 2] || b[po + 3] != a[qo + 3]) {
                    return false;
                }
            }
            left -= b[po + 3];
        }
        return true;
    }

    /** How much work before its first step the row's slack reaches back. */
    private double behind(double[] w, int o) {
        return w[o + SLACK] == 0.0D ? 0.0D : reach(w, o, false) - w[o + C];
    }

    /** False if {@link #joined} is certainly more than {@code most}. */
    private boolean within(double[] a, int ao, double[] b, int bo, double most) {
        double work = a[ao + WORK] - b[bo + WORK];
        double speed = a[ao + SPEED] - b[bo + SPEED];
        double far = 2.0D * most - a[ao + SLACK] - b[bo + SLACK];
        return far >= 0.0D && work * work + 2.0D * normCross * work * speed + normSpeed * speed * speed <= far * far;
    }

    @Override
    double joined(double[] a, int ao, double[] b, int bo, double most) {
        if (within(a, ao, b, bo, most)) {
            double slack = joined(a, ao, b, bo);
            if (slack <= most && onePath(a, ao, b, bo)) {
                return slack;
            }
        }
        return Double.POSITIVE_INFINITY;
    }

    /** The slack of the smallest timing ball that holds both rows' ones. */
    private double joined(double[] a, int ao, double[] b, int bo) {
        double d = norm(a[ao + WORK] - b[bo + WORK], a[ao + SPEED] - b[bo + SPEED]);
        double own = a[ao + SLACK];
        double other = b[bo + SLACK];
        return d + other <= own ? own : d + own <= other ? other : 0.5D * (d + own + other) + rounding(b[bo + WORK]);
    }

    @Override
    void join(Scratch s, int ao, double[] b, int bo) {
        double[] a = s.next;
        double work = b[bo + WORK];
        double speed = b[bo + SPEED];
        double slack = b[bo + SLACK];
        double topWork = slack == 0.0D ? work : b[bo + TOP_WORK];
        double topSpeed = slack == 0.0D ? speed : b[bo + TOP_SPEED];
        boolean same = b[bo + COUNT] == a[ao + COUNT] && b[bo + C] == a[ao + C];
        if (b[bo + COUNT] > a[ao + COUNT]) {
            // The one with more steps has the whole path.
            work = a[ao + WORK];
            speed = a[ao + SPEED];
            slack = a[ao + SLACK];
            topWork = slack == 0.0D ? work : a[ao + TOP_WORK];
            topSpeed = slack == 0.0D ? speed : a[ao + TOP_SPEED];
            copy(b, bo, a, ao);
        } else if (b[bo + COUNT] == a[ao + COUNT] && behind(b, bo) > 0.0D) {
            // Before the first step each stands for what it walked itself.
            if (behind(a, ao) <= 0.0D) {
                System.arraycopy(b, bo + OLD, a, ao + OLD, 4);
                a[ao + WALKED] = b[bo + WALKED];
                System.arraycopy(b, bo + PAST, a, ao + PAST, STEPS - PAST);
            } else if (!samePast(a, ao, 0, b, bo)) {
                double[] ball = s.ball;
                ball(ball, a[ao + SX], a[ao + SY], a[ao + SZ], 0.0D);
                pastInto(ball, a, ao, 0);
                pastInto(ball, b, bo, 0);
                System.arraycopy(ball, 0, a, ao + OLD, 4);
                a[ao + WALKED] = 0.0D;
            }
        }
        widen(a, ao, work, speed, slack, topWork, topSpeed);
        if (!same && a[ao + SLACK] == 0.0D) {
            a[ao + SLACK] = rounding(work);
            a[ao + TOP_WORK] = work + rounding(work);
            a[ao + TOP_SPEED] = speed + rounding(work);
        }
    }

    /**
     * Grows the row's timing ball to hold the one of {@code slack} around ({@code work}, {@code speed}), none of whose
     * timings has more than {@code topWork} left or walks faster than {@code topSpeed}.
     */
    private void widen(double[] a, int ao, double work, double speed, double slack, double topWork, double topSpeed) {
        if (a[ao + SLACK] == 0.0D) {
            a[ao + TOP_WORK] = a[ao + WORK];
            a[ao + TOP_SPEED] = a[ao + SPEED];
        }
        a[ao + TOP_WORK] = Math.max(a[ao + TOP_WORK], topWork);
        a[ao + TOP_SPEED] = Math.max(a[ao + TOP_SPEED], topSpeed);
        double dw = work - a[ao + WORK];
        double ds = speed - a[ao + SPEED];
        double d = norm(dw, ds);
        double own = a[ao + SLACK];
        if (d + slack <= own) {
            return;
        }
        double f = 1.0D;
        double joined = slack;
        if (d + own > slack) {
            joined = 0.5D * (d + own + slack);
            f = (joined - own) / d;
            joined += rounding(a[ao + WORK]);
        }
        float before = (float) a[ao + WORK];
        float after = (float) (before + f * dw);
        a[ao + WORK] = after;
        a[ao + C] = (float) (a[ao + C] + ((double) before - (double) after));
        a[ao + SPEED] = (float) (a[ao + SPEED] + f * ds);
        a[ao + SLACK] = joined;
    }

    @Override
    boolean joinInFog(Scratch s, int ao, double[] b, int bo) {
        double[] a = s.next;
        if (targetX(a, ao) != targetX(b, bo) || targetY(a, ao) != targetY(b, bo)
                || targetZ(a, ao) != targetZ(b, bo)) {
            return false;
        }
        int na = (int) a[ao + COUNT];
        int nb = (int) b[bo + COUNT];
        int most = Math.min(Math.min(na, nb), MAX_STEPS - 1);
        int same = 0;
        while (same < most && sameStep(a, ao, na - 1 - same, b, bo, nb - 1 - same)) {
            same++;
        }
        // The steps in common must start at one point, and none of them in fog.
        while (same > 0 && !sameStart(a, ao, na - same, b, bo, nb - same)) {
            same--;
        }
        double common = 0.0D;
        for (int i = 0; i < same; i++) {
            common += a[ao + STEPS + (na - 1 - i) * STEP + 3];
        }
        double[] ball = s.ball;
        ball(ball, a[ao + SX], a[ao + SY], a[ao + SZ], Math.max(0.0D, a[ao + SR]));
        pathInto(ball, a, ao, na - same);
        pathInto(ball, b, bo, nb - same);
        double fx = start(a, ao, na - same, 0);
        double fy = start(a, ao, na - same, 1);
        double fz = start(a, ao, na - same, 2);
        grow(ball, fx, fy, fz, 0.0D);
        boolean exact = b[bo + SLACK] == 0.0D;
        widen(a, ao, b[bo + WORK], b[bo + SPEED], b[bo + SLACK], exact ? b[bo + WORK] : b[bo + TOP_WORK],
                exact ? b[bo + SPEED] : b[bo + TOP_SPEED]);
        System.arraycopy(a, ao + STEPS + (na - same) * STEP, a, ao + STEPS + STEP, same * STEP);
        float before = (float) (a[ao + WORK] - common);
        float ticks = Math.max(1.0F, before);
        step(a, ao, 0, fx, fy, fz, ticks);
        a[ao + C] = 1.0F + ticks - before;
        a[ao + COUNT] = same + 1;
        startInFog(a, ao, ball);
        int flags = (int) a[ao + FLAGS] | (int) b[bo + FLAGS];
        a[ao + FLAGS] = ((int) a[ao + FLAGS] & (int) b[bo + FLAGS] & FRESH) != 0 ? flags : flags & ~FRESH;
        return true;
    }

    private static boolean sameStart(double[] a, int ao, int i, double[] b, int bo, int j) {
        return (i > 0 || a[ao + SR] < 0.0D) && (j > 0 || b[bo + SR] < 0.0D) && !startsApart(a, ao, i, b, bo, j);
    }

    /** Grows {@code ball} over the row's way from as far back as its slack reaches to the end of step {@code steps}. */
    private void pathInto(double[] ball, double[] w, int o, int steps) {
        grow(ball, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]));
        for (int i = 0; i < steps; i++) {
            int so = o + STEPS + i * STEP;
            grow(ball, w[so], w[so + 1], w[so + 2], 0.0D);
        }
        if (w[o + SR] < 0.0D && behind(w, o) > 0.0D) {
            pastInto(ball, w, o, 0);
        }
    }
}
