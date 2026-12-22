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
final class StepRows {

    /** Steps a row holds; two more than a burst of a second's updates leaves unwalked. */
    static final int MAX_STEPS = 12;
    /** Ticks ViaVersion gives a move or a position sync ({@code EntityPacketRewriter26_3}). */
    private static final float MOVE_TICKS = 3.0F;

    // Where the first step started; SR >= 0: the first step is fog, the ball around S.
    private static final int SX = 0;
    private static final int SY = 1;
    private static final int SZ = 2;
    private static final int SR = 3;
    /** A ball around everything walked before the oldest of the {@link #PAST} steps; radius below 0: nothing was. */
    private static final int OLD = 4;
    /** currentStepTicks, remainingTicks and interpolationSpeed: float values. */
    private static final int C = 8;
    private static final int WORK = 9;
    private static final int SPEED = 10;
    private static final int SLACK = 11;
    private static final int COUNT = 12;
    private static final int FLAGS = 13;
    /** How many steps walked before S are kept, for the slack that reaches back there. */
    private static final int WALKED = 14;
    /** With slack: no timing of the row has more work left or a higher speed than this (nor a speed below 1). */
    private static final int TOP_WORK = 15;
    private static final int TOP_SPEED = 16;
    /** Those steps, the last one first: where each started and its ticks. */
    private static final int PAST = 17;
    private static final int PAST_STEP = 4;
    private static final int MAX_WALKED = 4;
    private static final int STEPS = PAST + MAX_WALKED * PAST_STEP;
    /** Per step: its end, its ticks and by how many ticks more or less it may be there ({@link #appendLoose}). */
    private static final int STEP = 5;
    static final int ROW = STEPS + MAX_STEPS * STEP;

    /** Never interpolated: the handler's own position is still the origin, so no first update restates it. */
    private static final int FRESH = 1;
    /** Put somewhere off its path: the next step starts there, not at the last target. */
    private static final int OFF_PATH = 2;
    /** The client may have run any number of ticks since the last simulated one. */
    private static final int UNSEEN = 4;

    /** Rows with one queue merge while the slack stays within this (about 1 mm for a sprinting target). */
    private static final double MERGE_SLACK = 1.0D / 256.0D;
    /** Rows a tick leaves: more are merged, the nearest in timing first ({@link #thin}). */
    private static final int ENOUGH = 16;
    /** How far c and work, rounded apart from each other every tick, may drift from their fixed sum. */
    private static final double DRIFT = 2.0e-5D;
    /** Updates that may or may not have added a step, followed both ways while there are few rows. */
    private static final int DEPTH = 4;
    private static final int FEW = 8;
    private static final int WORK_ROWS = DEPTH + 2;

    private double[] rows;
    /** The type's update interval ({@code interpolationSteps}): 2 for a player, 3 for a mob. */
    private final int n;
    private final double normCross;
    private final double normSpeed;
    /** How much work a slack of 1 stands for at most, in the norm. */
    private final double workPerSlack;
    /** What a tick leaves of the distance between two timings while both have at least n ticks of work. */
    private final double kept;
    /** The speed at which it does. */
    private final double speedPerSlack;

    StepRows(int capacity, boolean mob) {
        rows = new double[capacity * ROW];
        n = mob ? 3 : 2;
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

    /** Scratch shared by a viewer's entities, held by its {@link TrackedPlayer.Generation}. */
    static final class Scratch {
        final double[] next = new double[TrackedPlayer.MAX_BRANCHES * ROW];
        final double[] work = new double[WORK_ROWS * ROW];
        final double[] spare = new double[ROW];
        /** Per work row: what it shows, x, y, z, radius. */
        final double[] shown = new double[WORK_ROWS * 4];
        /** Ball being grown: x, y, z, radius. */
        final double[] ball = new double[4];
    }

    // ---- rows from other state

    /** Row {@code b} is an entity at rest at its position since its spawn. */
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

    /**
     * Row {@code b} is an entity somewhere in a ball, with at most {@code work} ticks of steps left that all end in it,
     * the last at ({@code tx}, {@code ty}, {@code tz}).
     */
    void fog(int b, double x, double y, double z, double r, double tx, double ty, double tz, double work) {
        int o = b * ROW;
        inBall(rows, o, x, y, z, r, work);
        rows[o + COUNT] = 1.0D;
        rows[o + C] = 1.0D;
        step(rows, o, 0, tx, ty, tz, rows[o + WORK]);
    }

    /**
     * As {@link #fog}, but it stays where it was put when no step is left, and the next one starts there.
     */
    void offPath(int b, double x, double y, double z, double r, double work) {
        offPath(rows, b * ROW, x, y, z, r, work);
    }

    private void offPath(double[] rows, int o, double x, double y, double z, double r, double work) {
        inBall(rows, o, x, y, z, r, work);
        rows[o + SLACK] = Math.max(norm(work, Math.max(1.0D, work / n) - 1.0D), work) + rounding(work);
        rows[o + WORK] = 0.0D;
        rows[o + SPEED] = 1.0D;
        rows[o + C] = 1.0D;
        rows[o + FLAGS] = OFF_PATH;
    }

    private void inBall(double[] rows, int o, double x, double y, double z, double r, double work) {
        Arrays.fill(rows, o, o + STEPS, 0.0D);
        double top = Math.max(1.0D, work / n);
        double dw = 0.5D * work;
        double ds = 0.5D * (top - 1.0D);
        rows[o + SX] = x;
        rows[o + SY] = y;
        rows[o + SZ] = z;
        rows[o + SR] = r;
        rows[o + OLD + 3] = -1.0D;
        rows[o + WORK] = (float) dw;
        rows[o + SPEED] = (float) (1.0D + ds);
        rows[o + SLACK] = Math.max(norm(dw, ds), norm(dw, -ds)) + rounding(work);
        rows[o + TOP_WORK] = work;
        rows[o + TOP_SPEED] = top;
    }

    /** The most work any timing of row {@code b} has left. */
    double mostWork(int b) {
        int o = b * ROW;
        return left(rows, o);
    }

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

    double slack(int b) {
        return rows[b * ROW + SLACK];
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

    // ---- a client tick

    /**
     * The successors of branch {@code b}, with updates applied up to {@code count}, into {@code next}.
     */
    void advance(TrackedPlayer p, TrackedPlayer.Generation next, boolean coarse, int b, long applied, long count,
                 double clock, boolean optional) {
        Scratch s = next.steps();
        copy(rows, b * ROW, s.work, 0);
        p.shown(b, s.shown, 0);
        emit(p, next, s, coarse, 0, applied, count, clock, optional);
    }

    /** Branch {@code b} as it is, into {@code next}: the client may not have ended a tick. */
    void keep(TrackedPlayer p, TrackedPlayer.Generation next, boolean coarse, int b, long applied, double clock) {
        Scratch s = next.steps();
        copy(rows, b * ROW, s.work, 0);
        p.shown(b, s.shown, 0);
        insert(p, next, s, coarse, 0, applied, clock);
    }

    /**
     * {@code interpolateTo} for each update: a step of 3 ticks towards a move's or position sync's end, one of n ticks
     * where the end is the last step's or the update only turns the entity. A running interpolation ignores an update
     * that also has the last step's rotation, which is not known here: both successors.
     */
    private void emit(TrackedPlayer p, TrackedPlayer.Generation next, Scratch s, boolean coarse, int depth, long from,
                      long count, double clock, boolean optional) {
        double[] w = s.work;
        int o = depth * ROW;
        for (long u = from; u < count; u++) {
            double tx = targetX(w, o);
            double ty = targetY(w, o);
            double tz = targetZ(w, o);
            int flags = (int) w[o + FLAGS];
            if (p.turnsOnly(u)) {
                if ((flags & OFF_PATH) != 0) {
                    // Towards where it stands, anywhere in the ball: n ticks more, and it stays off the path.
                    offPath(w, o, w[o + SX], w[o + SY], w[o + SZ], Math.max(0.0D, w[o + SR]), left(w, o) + n);
                    w[o + FLAGS] = flags;
                } else {
                    append(s, depth, tx, ty, tz, n);
                }
                continue;
            }
            double x = p.updateX(u);
            double y = p.updateY(u);
            double z = p.updateZ(u);
            if (p.placedAgain(u)) {
                fromAnywhere(s, depth, x, y, z);
                continue;
            }
            if (p.snaps(u)) {
                double[] at = s.shown;
                int d = depth * 4;
                double beyond = Math.sqrt(squared(at[d] - x, at[d + 1] - y, at[d + 2] - z)) - TrackedPlayer.SNAP_DISTANCE;
                if (beyond + at[d + 3] > -TrackedPlayer.ENCLOSE_SLACK) {
                    boolean surely = beyond - at[d + 3] > TrackedPlayer.ENCLOSE_SLACK;
                    boolean walks = w[o + COUNT] > 0.0D || w[o + SLACK] > 0.0D;
                    if (surely && !walks) {
                        snapped(s, depth, x, y, z);
                        continue;
                    }
                    if (depth + 1 == DEPTH) {
                        snappedOrNot(s, depth, x, y, z);
                        continue;
                    }
                    copy(w, o, w, o + ROW);
                    System.arraycopy(at, d, at, d + 4, 4);
                    snapped(s, depth + 1, x, y, z);
                    emit(p, next, s, coarse, depth + 1, u + 1, count, clock, optional);
                    if (surely) {
                        // No room there: back on its way in its next tick.
                        TrackedPlayer.ball(at, d, x, y, z);
                        continue;
                    }
                    if (walks) {
                        copy(w, o, w, o + ROW);
                        TrackedPlayer.ball(at, d + 4, x, y, z);
                        emit(p, next, s, coarse, depth + 1, u + 1, count, clock, optional);
                    }
                }
            }
            if (x != tx || y != ty || z != tz || (flags & FRESH) != 0) {
                boolean walking = (flags & OFF_PATH) != 0 && w[o + SLACK] > 0.0D;
                append(s, depth, x, y, z, MOVE_TICKS);
                if (walking) {
                    // Ignored if it restates the end of the way it is on, which is not known.
                    w[o + SLACK] += n;
                }
                continue;
            }
            if (w[o + COUNT] == 0.0D && w[o + SLACK] == 0.0D) {
                // No interpolation runs: the step is added whatever the rotation.
                append(s, depth, x, y, z, n);
            } else if (depth + 1 < DEPTH && next.count < FEW) {
                copy(w, o, w, o + ROW);
                System.arraycopy(s.shown, depth * 4, s.shown, depth * 4 + 4, 4);
                emit(p, next, s, coarse, depth + 1, u + 1, count, clock, optional);
                append(s, depth, x, y, z, n);
            } else {
                appendLoose(s, depth, x, y, z);
            }
        }
        step(p, next, s, coarse, depth, count, clock, optional);
    }

    /** One {@code interpolate()} of work row {@code depth}, whose successors go into {@code next}. */
    private void step(TrackedPlayer p, TrackedPlayer.Generation next, Scratch s, boolean coarse, int depth, long count,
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
        out[d + 3] = Math.max(out[d + 3], Math.sqrt(far)) + TrackedPlayer.ENCLOSE_SLACK;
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

    /**
     * A teleport from more than 64 blocks away puts the entity at ({@code x}, {@code y}, {@code z}) at once ({@code
     * Entity.snapTo}). What is left of its way goes along if it has room there ({@code
     * AbstractInterpolationHandler.adjustInterpolationTargetFromDeltas}), else it is back on it in its next tick.
     */
    private void snapped(Scratch s, int depth, double x, double y, double z) {
        double[] w = s.work;
        int o = depth * ROW;
        double[] at = s.shown;
        int d = depth * 4;
        if (w[o + COUNT] == 0.0D && w[o + SLACK] == 0.0D) {
            // No way left: the next step starts here, and only the handler knows where the last one ended.
            ball(s.ball, x, y, z, 0.0D);
            startInFog(w, o, s.ball);
            w[o + FLAGS] = (int) w[o + FLAGS] | OFF_PATH;
        } else {
            double dx = x - at[d];
            double dy = y - at[d + 1];
            double dz = z - at[d + 2];
            if (w[o + SLACK] == 0.0D && at[d + 3] == 0.0D) {
                along(w, o + SX, dx, dy, dz);
                along(w, o + OLD, dx, dy, dz);
                for (int i = 0; i < (int) w[o + WALKED]; i++) {
                    along(w, o + PAST + i * PAST_STEP, dx, dy, dz);
                }
                for (int i = 0; i < (int) w[o + COUNT]; i++) {
                    along(w, o + STEPS + i * STEP, dx, dy, dz);
                }
            } else {
                // From where on its way it was put there is only known within the radius.
                double[] ball = s.ball;
                ball(ball, at[d], at[d + 1], at[d + 2], at[d + 3]);
                pathInto(ball, w, o, (int) w[o + COUNT]);
                offPath(w, o, ball[0] + dx, ball[1] + dy, ball[2] + dz, ball[3] + at[d + 3], left(w, o));
            }
        }
        TrackedPlayer.ball(at, d, x, y, z);
    }

    /** As {@link #snapped}, for one row that also stands for the entity on its way, and on its way there. */
    private void snappedOrNot(Scratch s, int depth, double x, double y, double z) {
        double[] w = s.work;
        int o = depth * ROW;
        double[] at = s.shown;
        int d = depth * 4;
        double[] ball = s.ball;
        ball(ball, at[d], at[d + 1], at[d + 2], at[d + 3]);
        pathInto(ball, w, o, (int) w[o + COUNT]);
        grow(ball, ball[0] + x - at[d], ball[1] + y - at[d + 1], ball[2] + z - at[d + 2], ball[3] + at[d + 3]);
        grow(ball, x, y, z, 0.0D);
        offPath(w, o, ball[0], ball[1], ball[2], ball[3], left(w, o) + MOVE_TICKS);
        System.arraycopy(ball, 0, at, d, 4);
    }

    private static double left(double[] w, int o) {
        return w[o + SLACK] == 0.0D ? w[o + WORK] : w[o + TOP_WORK];
    }

    private static void along(double[] w, int at, double dx, double dy, double dz) {
        w[at] += dx;
        w[at + 1] += dy;
        w[at + 2] += dz;
    }

    private void append(Scratch s, int depth, double x, double y, double z, float ticks) {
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
            w[o + SLACK] += MOVE_TICKS - n;
        }
    }

    /**
     * The first position after a vehicle no model follows ({@link TrackedPlayer#onPutOff}): the step starts wherever
     * the entity was put down in view, or it is still on its way through the steps before the ride. All of it is fog
     * until the new end is reached.
     */
    private void fromAnywhere(Scratch s, int depth, double x, double y, double z) {
        double[] w = s.work;
        int o = depth * ROW;
        boolean walking = w[o + COUNT] > 0.0D || w[o + SLACK] > 0.0D;
        ball(s.ball, x, y, z, TrackedPlayer.PUT_OFF_RADIUS);
        startInFog(w, o, s.ball);
        w[o + FLAGS] = (int) w[o + FLAGS] | OFF_PATH;
        append(s, depth, x, y, z, MOVE_TICKS);
        if (walking) {
            // A running interpolation ignores the update if it restates its end: then there are 3 ticks less to walk.
            w[o + SLACK] += n;
        }
    }

    /**
     * A step of n ticks at the last end that may not be there: one of n/2 ticks, give or take as much. On the way to
     * that end the row's timings then are up to n/2 further apart than their work says ({@link #reach}).
     */
    private void appendLoose(Scratch s, int depth, double x, double y, double z) {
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

    private static void step(double[] w, int o, int i, double x, double y, double z, double ticks) {
        int so = o + STEPS + i * STEP;
        w[so] = x;
        w[so + 1] = y;
        w[so + 2] = z;
        w[so + 3] = ticks;
        w[so + 4] = 0.0D;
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

    private static double targetX(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SX] : w[o + STEPS + (count - 1) * STEP];
    }

    private static double targetY(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SY] : w[o + STEPS + (count - 1) * STEP + 1];
    }

    private static double targetZ(double[] w, int o) {
        int count = (int) w[o + COUNT];
        return count == 0 ? w[o + SZ] : w[o + STEPS + (count - 1) * STEP + 2];
    }

    // ---- merging

    /**
     * Adds work row {@code depth} to {@code next}, or merges it into one on the same path ({@link #onePath}): while the
     * slack stays within {@link #MERGE_SLACK}, always with {@code coarse}.
     */
    private void insert(TrackedPlayer p, TrackedPlayer.Generation next, Scratch s, boolean coarse, int depth,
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
            if (within(s.next, io, w, o, most)) {
                double slack = joined(s.next, io, w, o);
                if (slack <= most && slack < bestSlack && onePath(s.next, io, w, o)) {
                    bestSlack = slack;
                    best = i;
                }
            }
        }
        if (best >= 0) {
            join(s, best * ROW, w, o);
            next.include(best, s.shown, depth * 4, clock);
            return;
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES) {
            thin(next);
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES) {
            // Little on one path: rows that have applied the same updates become one with fog where they differ.
            thinInFog(next);
        }
        if (next.count == TrackedPlayer.MAX_BRANCHES) {
            p.lose();
            return;
        }
        int into = next.count++;
        copy(w, o, s.next, into * ROW);
        next.set(into, count, s.shown, depth * 4, targetX(w, o), targetY(w, o), targetZ(w, o), clock);
    }

    /**
     * Merges rows on one path, the nearest in timing first, until {@link #ENOUGH} are left or none can be. The slack
     * that adds shrinks with every tick that more work is left than the type's update interval.
     */
    void thin(TrackedPlayer.Generation next) {
        Scratch s = next.steps();
        double[] rows = s.next;
        double most = 4.0D * MERGE_SLACK;
        while (next.count > ENOUGH) {
            double nearest = Double.POSITIVE_INFINITY;
            for (int i = 0; i < next.count; i++) {
                for (int j = next.count - 1; j > i; j--) {
                    if (next.applied(i) != next.applied(j) || !within(rows, i * ROW, rows, j * ROW, nearest)) {
                        continue;
                    }
                    double slack = joined(rows, i * ROW, rows, j * ROW);
                    if (slack >= nearest || !onePath(rows, i * ROW, rows, j * ROW)) {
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

    private void thinInFog(TrackedPlayer.Generation next) {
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
    private static void drop(TrackedPlayer.Generation next, int i, int j) {
        next.include(i, j);
        int last = --next.count;
        if (j != last) {
            double[] rows = next.steps().next;
            copy(rows, last * ROW, rows, j * ROW);
            next.move(last, j);
        }
    }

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

    /** The slack of the smallest timing ball that holds both rows' ones. */
    private double joined(double[] a, int ao, double[] b, int bo) {
        double d = norm(a[ao + WORK] - b[bo + WORK], a[ao + SPEED] - b[bo + SPEED]);
        double own = a[ao + SLACK];
        double other = b[bo + SLACK];
        return d + other <= own ? own : d + own <= other ? other : 0.5D * (d + own + other) + rounding(b[bo + WORK]);
    }

    /** Row {@code ao} of the next generation takes in {@code b}'s row {@code bo}, which is on one path with it. */
    private void join(Scratch s, int ao, double[] b, int bo) {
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

    /**
     * Row {@code ao} of the next generation takes in {@code b}'s row {@code bo} with another queue: the steps both end
     * with stay, the way either has before them becomes fog. False if they have no end in common.
     */
    private boolean joinInFog(Scratch s, int ao, double[] b, int bo) {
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

    private static boolean sameStep(double[] a, int ao, int i, double[] b, int bo, int j) {
        int x = ao + STEPS + i * STEP;
        int y = bo + STEPS + j * STEP;
        return a[x] == b[y] && a[x + 1] == b[y + 1] && a[x + 2] == b[y + 2] && a[x + 3] == b[y + 3]
                && a[x + 4] == b[y + 4];
    }

    private static boolean sameStart(double[] a, int ao, int i, double[] b, int bo, int j) {
        return (i > 0 || a[ao + SR] < 0.0D) && (j > 0 || b[bo + SR] < 0.0D) && !startsApart(a, ao, i, b, bo, j);
    }

    private static boolean startsApart(double[] a, int ao, int i, double[] b, int bo, int j) {
        return start(a, ao, i, 0) != start(b, bo, j, 0) || start(a, ao, i, 1) != start(b, bo, j, 1)
                || start(a, ao, i, 2) != start(b, bo, j, 2);
    }

    /** Coordinate {@code axis} of where step {@code i} starts: the end of the one before it. */
    private static double start(double[] w, int o, int i, int axis) {
        return i == 0 ? w[o + SX + axis] : w[o + STEPS + (i - 1) * STEP + axis];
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

    private static void ball(double[] ball, double x, double y, double z, double r) {
        ball[0] = x;
        ball[1] = y;
        ball[2] = z;
        ball[3] = r;
    }

    /** Grows {@code ball} to the smallest one that also holds the ball of radius {@code r} around the point. */
    private static void grow(double[] ball, double x, double y, double z, double r) {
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
                radius + TrackedPlayer.ENCLOSE_SLACK);
    }

    private static double squared(double x, double y, double z) {
        return x * x + y * y + z * z;
    }

    private static void copy(double[] from, int fo, double[] to, int o) {
        System.arraycopy(from, fo, to, o, STEPS + (int) from[fo + COUNT] * STEP);
    }
}
