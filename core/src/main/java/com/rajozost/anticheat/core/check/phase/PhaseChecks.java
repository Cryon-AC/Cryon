package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;

import java.util.UUID;
import java.util.function.Supplier;

/**
 * PhaseA (moved into a solid block) and PhaseB (moved through one) for one player. See {@code docs/checks/phase.md}.
 *
 * <h2>Why it is exact</h2>
 * {@code Entity.moveEntity} (1.8.9) moves the box along y, then x, then z. Before each axis it clips the offset against
 * every collision box that overlaps the moving box on the two other axes and lies wholly ahead of it
 * ({@code AxisAlignedBB.calculateYOffset/XOffset/ZOffset}). A box the player already overlaps is never clipped (that
 * is how a player stuck in a block walks out), but a box it does not overlap can never be entered: the client's own
 * movement never makes its box overlap a block it did not overlap at the start of the move. Knockback, explosions,
 * entity pushes and {@code pushOutOfBlocks} only change the motion; the move is still clipped. Only a block appearing
 * where the player already is (placed, fallen, pushed by a piston) puts a player inside one, and then the box overlaps
 * it before the move as well.
 *
 * <p>Both checks only count full cubes that the platform's {@link BlockView} proves were on the client
 * (settled, see {@code BlockSync}). Every other collision box can only make the real move shorter, never longer.
 *
 * <h2>PhaseA: into a block</h2>
 * The box at a sent position overlaps a full cube that the box at the last sent position did not overlap. Positions
 * the client leaves out (within 0.03 of the last one sent) do not matter: every tick in between was clipped as well,
 * so the invariant holds from one sent position to the next. After a failure the last clean position is kept as the
 * reference, so every later tick inside the block fails too, until a teleport (setback) resets it.
 *
 * <h2>PhaseB: through a block</h2>
 * A single tick's path is the y, x, z sequence of axis moves from the last position to this one, or, when a wall
 * stopped it on the ground, the step: up by some lift up to 0.6, x, z, then down to the final height (never below the
 * start). PhaseB fails when every such path sweeps a full cube that neither end overlaps (a vclip through a floor, an
 * hclip through a wall). Lifts between the candidates tried only add blocks to the sweep, so the candidates cover
 * them. When the tick before left its position out, the real start is within 0.03 of the last one sent: the sweeps
 * are shrunk by 0.03.
 *
 * <h2>When it does not judge</h2>
 * Until the connection's own entity id is known, while a teleport is unanswered (the answer itself becomes the new
 * reference, and the tick after it is judged from there, so a setback gives no free move), while possibly riding, dead or in spectator mode (no clip), and when the platform says the player is or
 * was just in bed ({@link #drain} with {@code frozen}).
 *
 * <h2>Threads</h2>
 * The network thread queues each sent position into a fixed ring (no allocation per tick); {@link #drain} judges them
 * on the main thread, in order, through the {@link BlockView}.
 */
public final class PhaseChecks implements PlayerContext.TickListener {

    /** {@code EntityPlayer} width 0.6F: the box reaches this far from the position on x and z. */
    static final double HALF_WIDTH = (double) 0.6F / 2.0D;
    /** {@code EntityPlayer} height 1.8F. */
    static final double HEIGHT = (double) 1.8F;
    /** {@code Entity.stepHeight} of a player. */
    static final double STEP_HEIGHT = (double) 0.6F;
    /** Double rounding of the client's box offsets (FlyA measures at most 1.3E-14 on the corpus). */
    static final double EPSILON = 1.0E-7D;
    static final double OMITTED = SelfState.OMITTED_POSITION_RADIUS;
    static final int MAX_QUEUED = 256;
    /** Moves whose sweep covers more block cells than this are not judged by PhaseB (no 1.8 move is that long). */
    static final int MAX_CELLS = 4096;
    /**
     * A claimed position beyond these (CrasherD's bounds: the 30,000,000 world border, y within +-1,000,000) or not
     * finite is not judged and leaves the reference where it was. Block cells there would not fit an int.
     */
    static final double MAX_XZ = 3.0E7D;
    static final double MAX_Y = 1.0E6D;
    /**
     * Buffer added per failure: the default threshold 2.5, so every failure is confirmed (and sets back) at once. A
     * phase needs only one tick inside the wall; a higher threshold in config.yml asks for more failures.
     */
    static final double FAIL_WEIGHT = 2.5D;

    private static final int RESET = 1;
    private static final int START = 2;
    private static final int AFTER_OMITTED = 4;
    private static final int CONSECUTIVE = 8;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    // Network thread.
    private long lastTeleportAnswers;
    private boolean resetSent = true;
    private boolean prevExact;
    private double lastX;
    private double lastY;
    private double lastZ;

    // Ring (guarded by itself): network thread writes, main thread reads.
    private final Object lock = new Object();
    private final double[] qx = new double[MAX_QUEUED];
    private final double[] qy = new double[MAX_QUEUED];
    private final double[] qz = new double[MAX_QUEUED];
    private final long[] qAcked = new long[MAX_QUEUED];
    private final int[] qFlags = new int[MAX_QUEUED];
    private int head;
    private int size;
    private boolean overflowed;

    // Main thread.
    private boolean refValid;
    /** True while the reference is held at the last clean position after a failure. */
    private boolean held;
    private double ax;
    private double ay;
    private double az;
    private volatile UUID uuid;
    private volatile String name;
    private volatile long pingNanos;
    private final SubCheck[] checks = SubCheck.of(CheckType.PHASE_A, CheckType.PHASE_B);
    private long judged;
    private double maxDepth;
    // Last failure's block (main thread scratch, no allocation).
    private int hitX;
    private int hitY;
    private int hitZ;
    private double hitDepth;

    public PhaseChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.PHASE_A || type == CheckType.PHASE_B;
    }

    // ---- network thread ----------------------------------------------------------------------------------------

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        SelfState self = player.self();
        long acked = player.latency().ackedSequence();
        boolean teleported = player.teleportAnswers() != lastTeleportAnswers;
        lastTeleportAnswers = player.teleportAnswers();
        if (uuid == null) {
            uuid = player.uuid();
            name = player.name();
        }
        pingNanos = player.latency().medianRttNanos();
        boolean steady = self.hasPosition() && player.selfEntityId() != -1 && player.pendingTeleports() == 0
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked);
        if (!steady) {
            if (!resetSent) {
                push(0, 0, 0, acked, RESET);
                resetSent = true;
            }
            prevExact = false;
            return;
        }
        if (teleported) {
            // The teleport answer is the server's own position: the new reference, and this tick moved from there.
            lastX = player.teleportAnswerX();
            lastY = player.teleportAnswerY();
            lastZ = player.teleportAnswerZ();
            push(lastX, lastY, lastZ, acked, START);
            resetSent = false;
            prevExact = true;
        }
        boolean exact = self.positionExact();
        if (!exact) {
            prevExact = false;
            return;
        }
        double x = self.x();
        double y = self.y();
        double z = self.z();
        if (resetSent) {
            // No reference (first position, or after riding, death or spectator): this one becomes it.
            push(x, y, z, acked, START);
            resetSent = false;
        } else if (x != lastX || y != lastY || z != lastZ) {
            int flags = prevExact ? CONSECUTIVE : AFTER_OMITTED;
            push(x, y, z, acked, flags);
        }
        lastX = x;
        lastY = y;
        lastZ = z;
        prevExact = true;
    }

    private void push(double x, double y, double z, long acked, int flags) {
        synchronized (lock) {
            if (size == MAX_QUEUED) {
                // The main thread fell behind: start over from the next position.
                overflowed = true;
                size = 0;
            }
            int i = (head + size) % MAX_QUEUED;
            qx[i] = x;
            qy[i] = y;
            qz[i] = z;
            qAcked[i] = acked;
            qFlags[i] = overflowed ? flags | RESET : flags;
            overflowed = false;
            size++;
        }
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        synchronized (lock) {
            return size > 0;
        }
    }

    /**
     * Main thread: judges every queued position against {@code view}. {@code frozen}: the platform cannot judge now
     * (the player is or was just in bed, or is offline); the queue is dropped and the reference forgotten.
     */
    public void drain(BlockView view, boolean frozen) {
        CheckConfig cfg = config.get();
        CheckSettings a = cfg.get(CheckType.PHASE_A);
        CheckSettings b = cfg.get(CheckType.PHASE_B);
        while (true) {
            double x;
            double y;
            double z;
            long acked;
            int flags;
            synchronized (lock) {
                if (size == 0) {
                    return;
                }
                x = qx[head];
                y = qy[head];
                z = qz[head];
                acked = qAcked[head];
                flags = qFlags[head];
                head = (head + 1) % MAX_QUEUED;
                size--;
            }
            if (frozen || (flags & RESET) != 0) {
                refValid = false;
                held = false;
                if (frozen || (flags & START) == 0) {
                    continue;
                }
            }
            if (!(Math.abs(x) <= MAX_XZ && Math.abs(z) <= MAX_XZ && Math.abs(y) <= MAX_Y)) {
                // Outside the world (or NaN): neither judged nor a reference. The next position in the world is
                // judged against the last one, so this cannot skip a wall.
                continue;
            }
            if ((flags & START) != 0 || !refValid) {
                reference(x, y, z);
                continue;
            }
            if (!a.enabled && !b.enabled) {
                reference(x, y, z);
                continue;
            }
            judged++;
            tx = x;
            ty = y;
            tz = z;
            if (a.enabled && into(view, x, y, z, acked, a.margin)) {
                fail(0, a, String.format("moved %.4f into solid block %d,%d,%d", hitDepth, hitX, hitY, hitZ));
                held = true;
                continue;
            }
            pass(0, a);
            if (b.enabled && !held && through(view, x, y, z, acked,
                    (flags & AFTER_OMITTED) != 0 ? OMITTED + EPSILON : EPSILON)) {
                double d = Math.sqrt((x - ax) * (x - ax) + (y - ay) * (y - ay) + (z - az) * (z - az));
                fail(1, b, String.format("moved %.3f through solid block %d,%d,%d", d, hitX, hitY, hitZ));
                held = true;
                continue;
            }
            pass(1, b);
            reference(x, y, z);
        }
    }

    private void reference(double x, double y, double z) {
        refValid = true;
        held = false;
        ax = x;
        ay = y;
        az = z;
    }

    /**
     * PhaseA: a full cube the box at {@code x, y, z} overlaps by more than {@code EPSILON + margin} on every axis,
     * that the reference box does not overlap at all. Only cells outside the reference box are looked up.
     */
    private boolean into(BlockView view, double x, double y, double z, long acked, double margin) {
        double t = EPSILON + Math.max(0.0D, margin);
        double minX = x - HALF_WIDTH;
        double maxX = x + HALF_WIDTH;
        double minY = y;
        double maxY = y + HEIGHT;
        double minZ = z - HALF_WIDTH;
        double maxZ = z + HALF_WIDTH;
        int x0 = first(minX, t);
        int x1 = last(maxX, t);
        int y0 = first(minY, t);
        int y1 = last(maxY, t);
        int z0 = first(minZ, t);
        int z1 = last(maxZ, t);
        boolean found = false;
        double deepest = 0.0D;
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (inReference(bx, by, bz) || !view.solid(bx, by, bz, acked)) {
                        continue;
                    }
                    double depth = Math.min(overlap(minX, maxX, bx), Math.min(overlap(minY, maxY, by),
                            overlap(minZ, maxZ, bz)));
                    if (!found || depth > deepest) {
                        found = true;
                        deepest = depth;
                        hitX = bx;
                        hitY = by;
                        hitZ = bz;
                    }
                }
            }
        }
        if (found) {
            hitDepth = deepest;
            maxDepth = Math.max(maxDepth, deepest);
        }
        return found;
    }

    /**
     * PhaseB: every path one tick can take from the reference to {@code x, y, z} sweeps a full cube neither end
     * overlaps. {@code t}: how far a cell must reach into a sweep to count.
     */
    private boolean through(BlockView view, double x, double y, double z, long acked, double t) {
        double dx = x - ax;
        double dy = y - ay;
        double dz = z - az;
        // y, x, z (no step).
        if (pathClear(view, acked, t, 0.0D, false, dx, dy, dz)) {
            return false;
        }
        int bx = hitX;
        int by = hitY;
        int bz = hitZ;
        if (dy >= -t && dy <= STEP_HEIGHT + t) {
            // The step: up by a lift, x, z, then down to the final height. The fewest cells are swept at the lowest
            // lift and at the lift that just clears the cell layer at the feet.
            double h0 = Math.max(0.0D, dy);
            double h1 = Math.ceil(ay) - ay;
            if (pathClear(view, acked, t, h0, true, dx, dy, dz)
                    || (h1 > h0 && h1 <= STEP_HEIGHT && pathClear(view, acked, t, h1, true, dx, dy, dz))) {
                return false;
            }
        }
        hitX = bx;
        hitY = by;
        hitZ = bz;
        return true;
    }

    /** One path's sweeps, from the reference box; true if none of them holds a full cube outside both ends. */
    private boolean pathClear(BlockView view, long acked, double t, double lift, boolean step, double dx, double dy,
                              double dz) {
        double minX = ax - HALF_WIDTH;
        double minY = ay;
        double minZ = az - HALF_WIDTH;
        double w = 2.0D * HALF_WIDTH;
        if (step) {
            if (!sweepClear(view, acked, t, minX, minY, minZ, w, 1, lift)) {
                return false;
            }
            minY += lift;
        } else {
            if (!sweepClear(view, acked, t, minX, minY, minZ, w, 1, dy)) {
                return false;
            }
            minY += dy;
        }
        if (!sweepClear(view, acked, t, minX, minY, minZ, w, 0, dx)) {
            return false;
        }
        minX += dx;
        if (!sweepClear(view, acked, t, minX, minY, minZ, w, 2, dz)) {
            return false;
        }
        minZ += dz;
        return !step || sweepClear(view, acked, t, minX, minY, minZ, w, 1, (ay + dy) - minY);
    }

    /** The box at {@code min*} moved {@code d} along {@code axis} (0 x, 1 y, 2 z). */
    private boolean sweepClear(BlockView view, long acked, double t, double minX, double minY, double minZ, double w,
                               int axis, double d) {
        if (d == 0.0D) {
            return true;
        }
        double sMinX = minX;
        double sMaxX = minX + w;
        double sMinY = minY;
        double sMaxY = minY + HEIGHT;
        double sMinZ = minZ;
        double sMaxZ = minZ + w;
        if (axis == 0) {
            sMinX += Math.min(0.0D, d);
            sMaxX += Math.max(0.0D, d);
        } else if (axis == 1) {
            sMinY += Math.min(0.0D, d);
            sMaxY += Math.max(0.0D, d);
        } else {
            sMinZ += Math.min(0.0D, d);
            sMaxZ += Math.max(0.0D, d);
        }
        int x0 = first(sMinX, t);
        int x1 = last(sMaxX, t);
        int y0 = first(sMinY, t);
        int y1 = last(sMaxY, t);
        int z0 = first(sMinZ, t);
        int z1 = last(sMaxZ, t);
        if (((long) x1 - x0 + 1L) * ((long) y1 - y0 + 1L) * ((long) z1 - z0 + 1L) > MAX_CELLS) {
            // Not judged: counts as clear.
            return true;
        }
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (inReference(bx, by, bz) || inTarget(bx, by, bz) || !view.solid(bx, by, bz, acked)) {
                        continue;
                    }
                    hitX = bx;
                    hitY = by;
                    hitZ = bz;
                    return false;
                }
            }
        }
        return true;
    }

    /** True if the reference box overlaps cell {@code bx, by, bz} at all. */
    private boolean inReference(int bx, int by, int bz) {
        return overlap(ax - HALF_WIDTH, ax + HALF_WIDTH, bx) > 0.0D && overlap(ay, ay + HEIGHT, by) > 0.0D
                && overlap(az - HALF_WIDTH, az + HALF_WIDTH, bz) > 0.0D;
    }

    private double tx;
    private double ty;
    private double tz;

    /** True if the box at the position being judged overlaps the cell at all (PhaseA's business). */
    private boolean inTarget(int bx, int by, int bz) {
        return overlap(tx - HALF_WIDTH, tx + HALF_WIDTH, bx) > 0.0D && overlap(ty, ty + HEIGHT, by) > 0.0D
                && overlap(tz - HALF_WIDTH, tz + HALF_WIDTH, bz) > 0.0D;
    }

    /** Overlap of {@code [min, max]} with the cell {@code [c, c + 1]} (negative: apart). */
    static double overlap(double min, double max, int c) {
        return Math.min(max, c + 1.0D) - Math.max(min, c);
    }

    /** The lowest cell that {@code [min, ...]} reaches into by more than {@code t}. */
    static int first(double min, double t) {
        return floor(min + t);
    }

    /** The highest cell that {@code [..., max]} reaches into by more than {@code t}. */
    static int last(double max, double t) {
        return ceil(max - t) - 1;
    }

    private static int floor(double v) {
        int i = (int) v;
        return v < i ? i - 1 : i;
    }

    private static int ceil(double v) {
        int i = (int) v;
        return v > i ? i + 1 : i;
    }

    private void pass(int i, CheckSettings s) {
        checks[i].pass(s);
    }

    private void fail(int i, CheckSettings s, String detail) {
        checks[i].failWeighted(uuid, name, pingNanos, s, sink, FAIL_WEIGHT, i == 0 ? hitDepth : 1.0D, detail);
    }

    // ---- diagnostics ---------------------------------------------------------------------------------------------

    public double buffer(CheckType type) {
        return checks[type == CheckType.PHASE_A ? 0 : 1].buffer();
    }

    public int violations(CheckType type) {
        return checks[type == CheckType.PHASE_A ? 0 : 1].violations();
    }

    public long failures(CheckType type) {
        return checks[type == CheckType.PHASE_A ? 0 : 1].failures();
    }

    /** Moves judged (main thread). */
    public long judged() {
        return judged;
    }

    /** Deepest a failed PhaseA move went into a block. */
    public double maxDepth() {
        return maxDepth;
    }
}
