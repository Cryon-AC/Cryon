package com.rajozost.anticheat.core.check.tower;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.SkipClock;

import java.util.function.Supplier;

/**
 * TowerA: blocks placed under the player, each one level higher, in fewer client ticks than a jump can carry the player
 * up. See {@code docs/checks/tower.md}.
 *
 * <p>A tower placement is a click on the top face of block {@code (x, y, z)} while the player's box (the last sent
 * position, as the client's own {@code canBlockBePlaced} sees it) overlaps that column and its feet are at or above
 * {@code y + 2}, the top of the new block. A run is a chain of such placements, each one level above the last and
 * stacked on a block the run placed: in one column, or in the columns next to it under the same player (a tower two
 * blocks wide, built one column after the other; a block no higher than the run's top there keeps the run). The
 * player must be above every new block, so the run rises only as fast as the 1.8.9 player can:
 * <pre>
 *   jump (0.42F) feet per air tick: 0.42, 0.7532, 1.0013, 1.1661, 1.2492, 1.2522, 1.1767, 1.0247, lands at 1.0
 * </pre>
 * The click of tick {@code t} uses the position sent in tick {@code t - 1}, so a level can be placed from the 3rd air
 * tick's click to the landing tick's click, and the next jump starts the tick after landing: one level per jump, at
 * least {@value #MIN_GAP} ticks between two placements and {@value #PERIOD} more for every further level (8 ticks per
 * block). Jump Boost I peaks below 2 blocks with a longer arc, so the same bound holds; Jump Boost II+ is not judged.
 * Climbing and swimming only rise slower. A run fails when its last 2, 3 or 4 placements, or all since its first, took
 * fewer ticks than that ({@code margin} ticks are taken off the requirement): the first gap is {@value #MIN_GAP} ticks
 * instead of {@value #PERIOD}, so a tower a tick per level too fast only shows over a longer run.
 *
 * <p>PredictionA does not judge ticks while a block the client placed itself is not yet confirmed by the server, which
 * is every tick of a fast tower; TowerA closes that hole with tick counting alone (no timing, lag does not matter).
 * Not judged, and the run restarts: a teleport, a server velocity or explosion until 40 ticks after the client applied
 * it, a rise faster than a jump in one tick (slime bounce: the first boost, the ticks of its throw, and a new boost
 * {@value #BOOST_WINDOW} ticks or more after the last; a clip up between blocks keeps the run), riding, creative/spectator, flight allowed (S39), Jump
 * Boost II+.
 *
 * <p>1.9+ clients ({@code docs/CLIENT-1.9.md}) jump the same arc: the motion cutoff of 0.003 keeps the apex tick's
 * 0.003 rise the 1.8.9 client zeroes, which the arc above already counts, so the bound is theirs too. A client that
 * skips idle ticks ({@link PlayerContext#tickGap}, the apex tick of a jump without turning is one) is counted from each
 * of the run's placements with the most ticks it can have skipped since, each once ({@link SkipClock}). O(1) per
 * packet, no allocation unless it reports.
 */
public final class TowerChecks implements PlayerContext.PlaceListener, PlayerContext.TickListener,
        PlayerContext.MotionListener {

    /** Fewest ticks between two placements of a run (late in one jump, early in the next). */
    static final int MIN_GAP = 4;
    /** Ticks per further level: one jump arc including its landing tick. */
    static final int PERIOD = 8;
    static final int MOTION_GRACE_TICKS = 40;
    static final int JUMP_BOOST = 8;
    /** Ticks after a boost in which a new one (not the same throw) does not restart the run. */
    static final int BOOST_WINDOW = 40;
    private static final int FACE_TOP = 1;
    /** The last placements of a run kept; the one it started with follows them in the arrays once it is older. */
    private static final int LAST = 4;
    private static final double HALF_WIDTH = 0.3D;
    private static final double EPS = 1e-6D;
    /** Largest one-tick rise of a jump with Jump Boost I ({@code 0.42F + 0.1F}), plus rounding. */
    private static final double MAX_RISE = (double) 0.42F + (double) 0.1F + 1e-4D;

    /** Feet above the jump's start after each air tick up to the peak: no boost, and Jump Boost I. */
    private static final double[] RISE = arc(0);
    private static final double[] RISE_BOOST = arc(1);

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final SubCheck check = new SubCheck(CheckType.TOWER_A);

    private long tick;
    private int pendingFace = -1;

    // The run: column, level of the last clicked block, and the ticks of its last four placements (newest last), then
    // of its first one.
    private int runLength;
    private int runX;
    private int runZ;
    private int runY;
    private final long[] runTicks = new long[LAST + 1];
    /**
     * The run's columns (the player's box overlaps at most four) and the level of the highest block the run placed in
     * each: a run goes on when the next block stacks on one of them at the run's top level.
     */
    private final int[] colX = new int[4];
    private final int[] colZ = new int[4];
    private final int[] colTop = new int[4];
    private int columns;
    /** Feet (last sent) at each of those placements, minus the top of the new block: how far above it the player was. */
    private final double[] runSlack = new double[LAST + 1];
    /** A client that skips ticks: the most it can have skipped since each of those placements, and their clocks. */
    private final int[] runSkipped = new int[LAST + 1];
    private final SkipClock[] runSkips = {new SkipClock(), new SkipClock(), new SkipClock(), new SkipClock(),
            new SkipClock()};
    /** Placements of the run before the last {@link #LAST}. */
    private int runBefore;

    private long motionSeq = -1;
    private int ticksSinceMotion = MOTION_GRACE_TICKS;
    private int jumpLevel;
    private int jumpLevelBefore;
    private long jumpSeq = -1;
    private long lastTeleportAnswers;
    private boolean hasPrevY;
    private double lastRise;
    private long lastBoostTick = Long.MIN_VALUE / 2;
    private int boostSkipped;
    private final SkipClock boostSkips = new SkipClock();
    private double prevY;
    private long placementsJudged;
    private long placeNanos;

    public TowerChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
        placeNanos = nanos;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cursorX, int cursorY, int cursorZ) {
        int face = pendingFace;
        pendingFace = -1;
        if (face != FACE_TOP) {
            return;
        }
        SelfState self = player.self();
        if (!self.hasPosition()) {
            return;
        }
        double px = self.x();
        double pz = self.z();
        if (px + HALF_WIDTH <= x || px - HALF_WIDTH >= x + 1 || pz + HALF_WIDTH <= z || pz - HALF_WIDTH >= z + 1
                || self.y() < y + 2 - EPS) {
            return;
        }
        int column = column(x, z);
        if (runLength > 0 && column >= 0 && colTop[column] == y && y == runY + 1) {
            // Stacked on a block of the run at its top level: one level higher.
            if (runLength == LAST) {
                shift();
            }
        } else if (runLength > 0 && y <= runY && Math.abs(x - runX) <= 1 && Math.abs(z - runZ) <= 1) {
            // A block no higher than the run's top, next to it under the same player (the same block again, or a
            // second column of the tower): the run goes on and may continue on top of it.
            remember(x, y + 1, z);
            return;
        } else {
            runLength = 0;
            runBefore = 0;
            columns = 0;
        }
        remember(x, y + 1, z);
        runX = x;
        runZ = z;
        runY = y;
        runSlack[runLength] = self.y() - (y + 2);
        runSkipped[runLength] = 0;
        runSkips[runLength].clear();
        runTicks[runLength++] = tick;
        if (runLength >= 2 && !exempt(player)) {
            judge(player);
        }
    }

    /** Makes room for the next placement; the run's first one stays. */
    private void shift() {
        SkipClock oldest = runSkips[0];
        if (runBefore++ == 0) {
            runTicks[LAST] = runTicks[0];
            runSlack[LAST] = runSlack[0];
            runSkipped[LAST] = runSkipped[0];
            runSkips[LAST].copy(oldest);
        }
        for (int i = 1; i < LAST; i++) {
            runTicks[i - 1] = runTicks[i];
            runSlack[i - 1] = runSlack[i];
            runSkipped[i - 1] = runSkipped[i];
            runSkips[i - 1] = runSkips[i];
        }
        runSkips[LAST - 1] = oldest;
        runLength--;
    }

    /** Index of column {@code (x, z)} among the run's columns, or -1. */
    private int column(int x, int z) {
        for (int i = 0; i < columns; i++) {
            if (colX[i] == x && colZ[i] == z) {
                return i;
            }
        }
        return -1;
    }

    /** Block {@code level} of column {@code (x, z)} was placed by the run; the lowest column gives way when full. */
    private void remember(int x, int level, int z) {
        int i = column(x, z);
        if (i < 0) {
            if (columns < colX.length) {
                i = columns++;
            } else {
                i = 0;
                for (int k = 1; k < columns; k++) {
                    if (colTop[k] < colTop[i]) {
                        i = k;
                    }
                }
            }
            colX[i] = x;
            colZ[i] = z;
            colTop[i] = level;
        } else if (level > colTop[i]) {
            colTop[i] = level;
        }
    }

    private boolean exempt(PlayerContext player) {
        long acked = player.latency().ackedSequence();
        return ticksSinceMotion < MOTION_GRACE_TICKS || acked <= motionSeq
                || Math.max(jumpLevel, acked > jumpSeq ? 0 : jumpLevelBefore) >= 2
                || player.possiblyMayFly()
                || player.gameMode().possibly(GameModeTracker.CREATIVE)
                || player.gameMode().possibly(GameModeTracker.SPECTATOR)
                || player.riding().possiblyRiding(player.selfEntityId(), acked);
    }

    private void judge(PlayerContext player) {
        CheckSettings s = config.get().get(CheckType.TOWER_A);
        if (!s.enabled) {
            return;
        }
        placementsJudged++;
        int worst = 0;
        int worstLevels = 0;
        long worstTicks = 0;
        boolean skipping = player.skipsTicks();
        double[] rise = Math.max(jumpLevel, jumpLevelBefore) >= 1 ? RISE_BOOST : RISE;
        for (int k = 2; k <= runLength + (runBefore > 0 ? 1 : 0); k++) {
            boolean first = k > runLength;
            int from = first ? LAST : runLength - k;
            int n = first ? runLength + runBefore : k;
            long took = runTicks[runLength - 1] - runTicks[from];
            if (skipping) {
                // And the ticks skipped since, those of this span before the click too.
                took += runSkipped[from] + runSkips[from].mostAt(player, placeNanos);
            }
            double slack = runSlack[from];
            int levels = n - 1;
            int need;
            if (slack <= rise[rise.length - 1] - 1 + EPS) {
                // No higher than a jump from the top of the block below the new one: the player stands on the tower.
                need = MIN_GAP + PERIOD * (n - 2);
            } else {
                // Higher than any jump from the tower reaches: the player came from a higher block (a staircase it
                // bridges up) and needs only the rest of the rise, at the fastest a jump gives.
                double left = n - 1 - slack;
                if (left <= EPS) {
                    continue;
                }
                levels = (int) Math.ceil(left - EPS);
                need = ticksToRise(left, rise);
            }
            need -= (int) s.margin;
            if (need - took > worst) {
                worst = (int) (need - took);
                worstLevels = levels;
                worstTicks = took;
            }
        }
        if (worst > 0) {
            check.fail(player, s, sink, worst, String.format("rose %d block%s under itself in %d ticks (vanilla: %d+)",
                    worstLevels, worstLevels == 1 ? "" : "s", worstTicks, worstTicks + worst));
        } else {
            check.pass(s);
        }
    }

    private static double[] arc(int boost) {
        double motion = (double) (0.42F + 0.1F * boost);
        double y = 0;
        double[] out = new double[16];
        int n = 0;
        while (motion > 0) {
            y += motion;
            out[n++] = y;
            motion = (motion - 0.08D) * 0.98D;
        }
        return java.util.Arrays.copyOf(out, n);
    }

    /**
     * Fewest ticks to rise {@code r}: the rest of one arc from its start, and a full {@value #PERIOD}-tick jump for
     * every block beyond what one arc reaches.
     */
    static int ticksToRise(double r, double[] rise) {
        double peak = rise[rise.length - 1];
        int jumps = Math.max(0, (int) Math.ceil(r - peak - EPS));
        double left = r - jumps;
        int t = 0;
        while (t < rise.length && rise[t] < left - EPS) {
            t++;
        }
        return PERIOD * jumps + t + 1;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        if (player.skipsTicks()) {
            // Every tick the span may hold: a placement's ticks are never undercounted.
            for (int i = 0; i < runLength; i++) {
                runSkipped[i] += skipped(player, nanos, runSkips[i]);
            }
            if (runLength > 0 && runBefore > 0) {
                runSkipped[LAST] += skipped(player, nanos, runSkips[LAST]);
            }
            if (tick - lastBoostTick <= BOOST_WINDOW) {
                boostSkipped += skipped(player, nanos, boostSkips);
            }
        }
        tick++;
        pendingFace = -1;
        if (ticksSinceMotion < MOTION_GRACE_TICKS && player.latency().ackedSequence() > motionSeq) {
            ticksSinceMotion++;
        }
        SelfState self = player.self();
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        if (!self.hasPosition()) {
            hasPrevY = false;
            return;
        }
        double y = self.y();
        double rise = hasPrevY ? y - prevY : 0.0D;
        boolean boost = rise > MAX_RISE;
        if (teleported) {
            // A teleport: start over.
            runLength = 0;
        } else if (boost) {
            // A rise no jump gives (slime bounce, piston, a boost we did not see): start over, once per boost. The
            // ticks after it rise as a throw does (each at most (rise - 0.08) * 0.98); a new boost within
            // BOOST_WINDOW ticks of the last is a clip, not a bounce, and keeps the run.
            boolean thrown = lastRise > MAX_RISE && rise <= (lastRise - 0.08D) * 0.98D + EPS;
            if (thrown || tick - lastBoostTick + boostSkipped > BOOST_WINDOW) {
                runLength = 0;
            }
            lastBoostTick = tick;
            boostSkipped = 0;
            boostSkips.clear();
        }
        lastRise = rise;
        prevY = y;
        hasPrevY = true;
    }

    /** The most ticks the span just closed can have skipped, all counted on {@code clock}. */
    private static int skipped(PlayerContext player, long nanos, SkipClock clock) {
        int most = clock.most(player, nanos);
        clock.take(most);
        clock.settle(player);
        return most;
    }

    @Override
    public void onServerVelocity(PlayerContext player, double x, double y, double z) {
        motion(player);
    }

    @Override
    public void onServerExplosion(PlayerContext player, double x, double y, double z) {
        motion(player);
    }

    private void motion(PlayerContext player) {
        motionSeq = player.latency().sentSequence();
        ticksSinceMotion = 0;
        runLength = 0;
    }

    @Override
    public void onServerEffect(PlayerContext player, int effectId, int amplifier) {
        if (effectId == JUMP_BOOST) {
            jumpLevelBefore = Math.max(jumpLevelBefore, jumpLevel);
            jumpLevel = Math.max(0, amplifier + 1);
            jumpSeq = player.latency().sentSequence();
        }
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    public static boolean judges(CheckType type) {
        return type == CheckType.TOWER_A;
    }

    /** Tower placements (2nd or later of a run) that were judged. */
    public long placementsJudged() {
        return placementsJudged;
    }

    public long failures() {
        return check.failures();
    }

    public int violations() {
        return check.violations();
    }

    public double buffer() {
        return check.buffer();
    }
}
