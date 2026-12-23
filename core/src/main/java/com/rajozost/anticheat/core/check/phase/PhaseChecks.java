package com.rajozost.anticheat.core.check.phase;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.movement.BlockStates;
import com.rajozost.anticheat.core.movement.BoxList;
import com.rajozost.anticheat.core.movement.ModernBlocks;
import com.rajozost.anticheat.core.movement.PredictionWorld;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.ModernSelf;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.PutBacks;
import com.rajozost.anticheat.core.util.Cells;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.Arrays;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * PhaseA (moved into a solid block) and PhaseB (moved through one) for one player, and PhaseC/PhaseD, the same two
 * rules over every 1.8.9 collision shape (doors, trapdoors, gates, fences, walls, panes, slabs, stairs, ...). See
 * {@code docs/checks/phase.md}.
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
 * start, nor up again, but for {@link Protocols#stepFalls}). PhaseB fails when every such path sweeps a full cube that
 * neither end overlaps (a vclip through a floor, an hclip through a wall). Lifts between the candidates tried only add blocks to the sweep, so the candidates cover
 * them. When the tick before left its position out, the real start is within 0.03 of the last one sent: the sweeps
 * are shrunk by 0.03.
 *
 * <h2>PhaseC and PhaseD: every collision shape</h2>
 * The same two rules with the 1.8.9 collision boxes of every block ({@link BlockShapes}, the shapes PredictionA moves
 * the client through) from the platform's {@link PredictionWorld}: a block counts only in a state the client certainly
 * has (not {@link BlockStates#UNKNOWN}, not one of two states, a shape that needs no guess). PhaseC: the box at a sent
 * position overlaps a collision box the box at the last one did not (a cell PhaseA's view counts as a wall is left to
 * PhaseA). PhaseD: every path of one tick sweeps a collision box neither end overlaps, when PhaseB did not fail (an
 * hclip through a door, a pane or a fence). Chests and anvils collide with the shape of the last one the client
 * ray-traced (1.8): only the part every variant shares counts.
 *
 * <h2>1.9+ clients (ViaVersion)</h2>
 * The same rules with the release's box and paths ({@link Protocols}): the box swept and moved into is the lowest pose
 * the client may have ({@link Protocols#lowestBox}: 1.65 sneaking 1.9-1.12.2, 0.6 swimming or crawling from 1.13),
 * while a block either end's standing box touches is still left out (a taller pose only reaches more); 1.14+ also
 * tries z before x ({@code collideBoundingBox}), and up to 1.20.6 a step also ends lower than it began (over a corner
 * and off the edge, {@link Protocols#stepFalls}); the left-out radius is the release's move threshold, and a tick after
 * idle ticks the client may have run counts as one after a left-out position. PhaseC/D read only the shapes
 * {@link ModernBlocks} models for the release. Only flags (no glitch guard).
 *
 * <h2>Modern servers</h2>
 * The same through what the client sees of the server's own blocks ({@code ClientWorld}): full cubes and every other
 * shape as the server itself has them, with the client's scale and step height.
 *
 * <h2>When it does not judge</h2>
 * Until the connection's own entity id is known, while a teleport is unanswered (the answer itself becomes the new
 * reference, and the tick after it is judged from there, so a setback gives no free move), while possibly riding, dead or in spectator mode (no clip), and when the platform says the player is or
 * was just in bed ({@link #drain} with {@code frozen}).
 *
 * <h2>1.19+ clients put back ({@link PutBacks})</h2>
 * A move that fails from the reference is judged once more from the place the client may have been put back to, if
 * that place was itself a reference: a position no rule let through never becomes one this way.
 *
 * <h2>When a failure counts</h2>
 * A plugin or a command may set blocks without an event ({@code /fill}, a cage, a rescue platform): the server's world
 * has them at once, but the server writes them to the client in its next world tick, after a drain that already saw
 * them. So a failure counts only on a later drain, once a mark queued on the network thread behind the packets of that
 * world tick has run ({@link Marks}), and only if the same block still explains it. The moves after it wait with it
 * ({@link Tail}): one that turns out clean is the reference of the next. Every look goes through the same rules, so a
 * move that really is into or through a block fails as before, two drains later.
 *
 * <h2>Threads</h2>
 * The network thread queues each sent position into a fixed ring (no allocation per tick); {@link #drain} judges them
 * on the main thread, in order, through the {@link BlockView}.
 */
public final class PhaseChecks extends CheckFamily implements PlayerContext.TickListener, PredictionChecks.MoveOwner {

    /** {@code EntityPlayer} width 0.6F: the box reaches this far from the position on x and z. */
    static final double HALF_WIDTH = (double) 0.6F / 2.0D;
    /** {@code EntityPlayer} height 1.8F. */
    static final double HEIGHT = (double) 1.8F;
    /** {@code Entity.stepHeight} of a player. */
    static final double STEP_HEIGHT = (double) 0.6F;
    /** Double rounding of the client's box offsets (at most 1.3E-14 measured on the corpus). */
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

    /** What the network thread has recorded of the packets written to this player ({@code WallChecks.drain}). */
    public interface Marks {
        /** Queues the next mark (counted from 1) on the network thread, behind every packet written so far. */
        long queue();

        /** The last mark that has run. */
        long done();
    }

    /** Main thread: moves that wait in order, with the rule each failed at its first look, its block and the mark. */
    private static final class Tail {
        static final int SIZE = 64;
        final double[] x = new double[SIZE];
        final double[] y = new double[SIZE];
        final double[] z = new double[SIZE];
        final long[] acked = new long[SIZE];
        final long[] nanos = new long[SIZE];
        final int[] flags = new int[SIZE];
        final int[] rule = new int[SIZE];
        final int[] cellX = new int[SIZE];
        final int[] cellY = new int[SIZE];
        final int[] cellZ = new int[SIZE];
        /** 0 until the drain after the first look. */
        final long[] mark = new long[SIZE];
        /** Where the client may have been put back before the move ({@link #BACK}). */
        final double[] backX = new double[SIZE];
        final double[] backY = new double[SIZE];
        final double[] backZ = new double[SIZE];
        int size;

        void set(int i, double px, double py, double pz, long ack, long at, int f, int failed, int bx, int by, int bz,
                 long m, double bkX, double bkY, double bkZ) {
            backX[i] = bkX;
            backY[i] = bkY;
            backZ[i] = bkZ;
            x[i] = px;
            y[i] = py;
            z[i] = pz;
            acked[i] = ack;
            nanos[i] = at;
            flags[i] = f;
            rule[i] = failed;
            cellX[i] = bx;
            cellY[i] = by;
            cellZ[i] = bz;
            mark[i] = m;
        }
    }

    private static final int RESET = 1;
    private static final int START = 2;
    private static final int AFTER_OMITTED = 4;
    private static final int CONSECUTIVE = 8;
    /**
     * The move may be a step: the client was on the ground before it (the last flying packet said so) or landed in it
     * (this one says so). {@code Entity.moveEntity} steps only then ({@code onGround || d1 != y && d1 < 0}).
     */
    private static final int STEP = 16;
    /** The client may have been put back to {@code backX, backY, backZ} before the move. */
    private static final int BACK = 32;
    /**
     * The client left out a position after the answer to a teleport. It measures the threshold from the last position it
     * sent as a move, not from the answer, so it had gone back there ({@link #qBack}).
     */
    private static final int SENT = 128;
    /** With {@link #START}: the answer to a teleport. */
    private static final int ANSWER = 64;

    /** The client's protocol (network thread writes, main thread reads). */
    private volatile int protocol = Protocols.V1_8;

    // Network thread.
    private long lastTeleportAnswers;
    private boolean resetSent = true;
    private boolean prevExact;
    /** The last flying packet's on-ground, or true when not known (a teleport answer always says false). */
    private boolean groundBefore = true;
    private double lastX;
    private double lastY;
    private double lastZ;
    /** The last position sent as a move (NaN before the first), which a teleport answer does not change. */
    private double sentX = Double.NaN;
    private double sentY;
    private double sentZ;
    /** A teleport answered since then, and a position left out since that. */
    private boolean answered;
    private boolean leftOut;
    /** The client's scale and step height in the last tick. */
    private float scale = 1.0F;
    private float step = 0.6F;

    // Ring (guarded by itself): network thread writes, main thread reads.
    private final Object lock = new Object();
    private final double[] qx = new double[MAX_QUEUED];
    private final double[] qy = new double[MAX_QUEUED];
    private final double[] qz = new double[MAX_QUEUED];
    private final long[] qAcked = new long[MAX_QUEUED];
    private final long[] qNanos = new long[MAX_QUEUED];
    private final int[] qFlags = new int[MAX_QUEUED];
    /** With {@link #BACK}; null for a client that is never put back. */
    private double[] qBack;
    /** A modern server's: the box is scaled, the step another height; null on 1.8.8. */
    private float[] qScale;
    private float[] qStep;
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
    /** The last references of a client that may be put back, and how many there were (main thread); null for others. */
    private static final int STOOD = 64;
    private double[] stood;
    private int stoodCount;
    /** No rule failed. */
    private static final int NONE = -1;
    /** The moves from the first failure that waits for a later drain on; null until a move failed. */
    private Tail tail;
    /** The last failed positions (main thread), for PredictionA's {@link #owns}. */
    private static final int OWNED = 16;
    private final double[] failedX = new double[OWNED];
    private final double[] failedY = new double[OWNED];
    private final double[] failedZ = new double[OWNED];
    private int failedNext;
    private int failedCount;
    /** Main thread: the box height swept and moved into ({@link Protocols#lowestBox}). */
    private double height = HEIGHT;
    /** Main thread: half the width and the standing height of the box, and how far it steps up. */
    private double half = HALF_WIDTH;
    private double standing = HEIGHT;
    private double maxStep = STEP_HEIGHT;
    /** Main thread: 1.14+ also tries z before x. */
    private boolean zFirst;
    /** 1.14-1.20.6: a step may end lower than it began, or higher than it lifted ({@link Protocols#stepFalls}). */
    private boolean stepFalls;
    /** Main thread: the shapes a 1.9+ client's release has, over the platform's world. */
    private final ModernBlocks modernWorld = new ModernBlocks();
    /** Main thread scratch: the places of {@link PredictionWorld#returns}. */
    private final double[] back = new double[3 * 8];
    /** Main thread scratch: one block's collision boxes. */
    private final BoxList boxes = new BoxList();
    /** The top of the box that blocked the last shape sweep (PhaseD's step lifts). */
    private double hitTop;
    private long judged;
    private double maxDepth;
    // Last failure's block (main thread scratch, no allocation).
    private int hitX;
    private int hitY;
    private int hitZ;
    private double hitDepth;

    public PhaseChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C, CheckType.PHASE_D);
    }

    public static boolean judges(CheckType type) {
        return type == CheckType.PHASE_A || type == CheckType.PHASE_B || type == CheckType.PHASE_C
                || type == CheckType.PHASE_D;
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
        protocol = player.protocol();
        boolean steady = self.hasPosition() && player.selfEntityId() != -1 && player.pendingTeleports() == 0
                && !player.gameMode().possibly(GameModeTracker.SPECTATOR)
                && !player.riding().possiblyRiding(player.selfEntityId(), acked)
                && !player.possiblyDead(acked) && sameBody(player.modernSelf());
        boolean step = groundBefore || self.onGround();
        groundBefore = !steady || teleported || self.onGround();
        boolean exact = self.positionExact();
        if (!steady) {
            if (!resetSent) {
                push(0, 0, 0, acked, nanos, RESET);
                resetSent = true;
            }
            prevExact = false;
            sent(self, exact);
            return;
        }
        if (teleported) {
            answered = true;
            leftOut = false;
            // The teleport answer is the server's own position: the new reference, and this tick moved from there.
            lastX = player.teleportAnswerX();
            lastY = player.teleportAnswerY();
            lastZ = player.teleportAnswerZ();
            push(lastX, lastY, lastZ, acked, nanos, START | ANSWER);
            resetSent = false;
            prevExact = true;
        }
        PutBacks back = teleported || resetSent ? null : player.putBack();
        if (!exact) {
            prevExact = false;
            leftOut |= answered;
            return;
        }
        double x = self.x();
        double y = self.y();
        double z = self.z();
        if (resetSent) {
            // No reference (first position, or after riding, death or spectator): this one becomes it.
            push(x, y, z, acked, nanos, START);
            resetSent = false;
        } else if (x != lastX || y != lastY || z != lastZ) {
            // A client that skips idle ticks may have run some since its last packet: each stayed within the move
            // threshold of the last position sent, as a left-out one does.
            int flags = (prevExact && player.maySkipBeforeTick() == 0 ? CONSECUTIVE : AFTER_OMITTED)
                    | (step ? STEP : 0);
            if (back != null) {
                push(x, y, z, acked, nanos, flags | BACK, back.x(), back.y(), back.z());
            } else if (leftOut && !Double.isNaN(sentX)) {
                push(x, y, z, acked, nanos, flags | SENT, sentX, sentY, sentZ);
            } else {
                push(x, y, z, acked, nanos, flags);
            }
        }
        sent(self, true);
        lastX = x;
        lastY = y;
        lastZ = z;
        prevExact = true;
    }

    /** A flying packet of the client's own, with a position if {@code exact}. */
    private void sent(SelfState self, boolean exact) {
        if (exact) {
            sentX = self.x();
            sentY = self.y();
            sentZ = self.z();
            answered = false;
            leftOut = false;
        }
    }

    /**
     * False in the ticks around a new scale or step height, in which the box grows, also into a block, without a move;
     * and in a bed or dead, when it is smaller than any pose's.
     */
    private boolean sameBody(ModernSelf self) {
        if (self == null) {
            return true;
        }
        SyncedValue scales = self.scale();
        SyncedValue steps = self.stepHeight();
        float s = (float) scales.applied();
        float h = (float) steps.applied();
        boolean same = !self.tinyPossible() && s == scale && h == step && s == (float) scales.latest()
                && h == (float) steps.latest();
        scale = s;
        step = h;
        return same;
    }

    private void push(double x, double y, double z, long acked, long nanos, int flags) {
        push(x, y, z, acked, nanos, flags, 0.0D, 0.0D, 0.0D);
    }

    private void push(double x, double y, double z, long acked, long nanos, int flags, double backX, double backY,
                      double backZ) {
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
            qNanos[i] = nanos;
            qFlags[i] = overflowed ? flags | RESET : flags;
            if ((flags & (BACK | SENT)) != 0) {
                if (qBack == null) {
                    qBack = new double[3 * MAX_QUEUED];
                }
                qBack[3 * i] = backX;
                qBack[3 * i + 1] = backY;
                qBack[3 * i + 2] = backZ;
            }
            if (scale != 1.0F || step != 0.6F || qScale != null) {
                if (qScale == null) {
                    qScale = new float[MAX_QUEUED];
                    qStep = new float[MAX_QUEUED];
                    Arrays.fill(qScale, 1.0F);
                    Arrays.fill(qStep, 0.6F);
                }
                qScale[i] = scale;
                qStep[i] = step;
            }
            overflowed = false;
            size++;
        }
    }

    // ---- main thread -------------------------------------------------------------------------------------------

    public boolean hasQueued() {
        if (waiting()) {
            return true;
        }
        synchronized (lock) {
            return size > 0;
        }
    }

    /**
     * Main thread: judges every queued position against {@code view}. {@code frozen}: the platform cannot judge now
     * (the player is or was just in bed, or is offline); the queue is dropped and the reference forgotten.
     */
    public void drain(BlockView view, boolean frozen) {
        drain(view, null, frozen);
    }

    /**
     * As {@link #drain(BlockView, boolean)}, with PhaseC/PhaseD judged through {@code world} (null: not judged). The
     * world must be set up for this player ({@code at} is called per position with its answered transaction).
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen) {
        drain(view, world, frozen, false);
    }

    /**
     * As {@link #drain(BlockView, PredictionWorld, boolean)}; {@code guard}: also look for glitch phases (see
     * {@link #glitchConfirmed}).
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen, boolean guard) {
        drain(view, world, frozen, guard, null);
    }

    /**
     * As {@link #drain(BlockView, PredictionWorld, boolean, boolean)}, once per server tick, and a failure counts only
     * on a later drain (see the class text). {@code marks} null: {@code view} and {@code world} are never ahead of the
     * client (a replay), so a failure counts at once.
     */
    public void drain(BlockView view, PredictionWorld world, boolean frozen, boolean guard, Marks marks) {
        CheckConfig cfg = config.get();
        CheckSettings a = cfg.get(CheckType.PHASE_A);
        CheckSettings b = cfg.get(CheckType.PHASE_B);
        CheckSettings c = cfg.get(CheckType.PHASE_C);
        CheckSettings dd = cfg.get(CheckType.PHASE_D);
        int version = protocol;
        boolean modern = Protocols.newerThan18(version);
        boolean tabled = world != null && world.table() != null;
        zFirst = Protocols.collisionAxesByMagnitude(version);
        stepFalls = Protocols.stepFalls(version);
        walksIn = version < Protocols.V1_13;
        double omitted = modern ? Protocols.movementThreshold(version) : OMITTED;
        PredictionWorld shapeWorld = modern && world != null && !tabled ? modernWorld.of(world, version) : world;
        boolean guarded = guard && !modern;
        boolean shapes = world != null && !world.legacy() && (c.enabled || dd.enabled);
        body(version, 1.0F, 0.6F);
        // The moves that wait first (they are older), then the new ones.
        int waiting = tail == null ? 0 : tail.size;
        long markDone = 0L;
        long mark = 0L;
        if (waiting > 0 && marks != null) {
            markDone = marks.done();
            mark = marks.queue();
        }
        // From the first move that still waits on, the reference is only a likely one: it is put back at the end.
        boolean waits = false;
        boolean keptValid = false;
        boolean keptHeld = false;
        double keptX = 0.0D;
        double keptY = 0.0D;
        double keptZ = 0.0D;
        double keptAnswerX = 0.0D;
        double keptAnswerY = 0.0D;
        double keptAnswerZ = 0.0D;
        int kept = 0;
        for (int next = 0; ; next++) {
            double x;
            double y;
            double z;
            long acked;
            long nanos;
            int flags;
            double backX = 0.0D;
            double backY = 0.0D;
            double backZ = 0.0D;
            int looked = NONE;
            int lookedX = 0;
            int lookedY = 0;
            int lookedZ = 0;
            long lookedMark = 0L;
            if (next < waiting) {
                Tail w = tail;
                x = w.x[next];
                y = w.y[next];
                z = w.z[next];
                acked = w.acked[next];
                nanos = w.nanos[next];
                flags = w.flags[next];
                looked = w.rule[next];
                lookedX = w.cellX[next];
                lookedY = w.cellY[next];
                lookedZ = w.cellZ[next];
                lookedMark = w.mark[next];
                backX = w.backX[next];
                backY = w.backY[next];
                backZ = w.backZ[next];
            } else {
                if (waits && kept == Tail.SIZE) {
                    // The rest stays queued behind the ones that wait.
                    break;
                }
                synchronized (lock) {
                    if (size == 0) {
                        break;
                    }
                    x = qx[head];
                    y = qy[head];
                    z = qz[head];
                    acked = qAcked[head];
                    nanos = qNanos[head];
                    flags = qFlags[head];
                    if ((flags & (BACK | SENT)) != 0) {
                        backX = qBack[3 * head];
                        backY = qBack[3 * head + 1];
                        backZ = qBack[3 * head + 2];
                    }
                    if (qScale != null) {
                        body(version, qScale[head], qStep[head]);
                    }
                    head = (head + 1) % MAX_QUEUED;
                    size--;
                }
            }
            if (frozen) {
                refValid = false;
                held = false;
                continue;
            }
            int failed = NONE;
            // Outside the world (or NaN): neither judged nor a reference. The next position in the world is judged
            // against the last one, so this cannot skip a wall.
            boolean inWorld = Math.abs(x) <= MAX_XZ && Math.abs(z) <= MAX_XZ && Math.abs(y) <= MAX_Y;
            boolean judge = false;
            if ((flags & RESET) != 0) {
                refValid = false;
                held = false;
            }
            if ((flags & RESET) == 0 || (flags & START) != 0) {
                judge = inWorld && (flags & START) == 0 && refValid && (a.enabled || b.enabled || shapes);
                if (judge) {
                    tx = x;
                    ty = y;
                    tz = z;
                    failed = judge(view, world, shapeWorld, shapes, a, b, c, dd, x, y, z, acked, nanos, flags,
                            omitted);
                    if (failed != NONE && (flags & BACK) != 0 && stoodAt(backX, backY, backZ)
                            && fromBack(view, world, shapeWorld, shapes, a, b, c, dd, x, y, z, acked, nanos, flags,
                            omitted, backX, backY, backZ)) {
                        failed = NONE;
                    }
                    if (failed != NONE && (flags & SENT) != 0 && fromSent(view, world, shapeWorld, shapes, a, b, c, dd, x,
                            y, z, acked, nanos, flags, omitted, backX, backY, backZ)) {
                        failed = NONE;
                    }
                }
            } else {
                inWorld = false;
            }
            if (failed != NONE && tabled && wentBack(view, world, x, y, z, acked, flags, omitted, cfg)) {
                judged++;
                continue;
            }
            if (failed != NONE) {
                boolean same = looked == failed && lookedX == hitX && lookedY == hitY && lookedZ == hitZ;
                if (looked == NONE) {
                    // Phase's move for PredictionA from the first look on.
                    own(x, y, z);
                }
                if (waits || marks != null && !(same && lookedMark != 0L && markDone >= lookedMark)) {
                    if (!waits) {
                        waits = true;
                        keptValid = refValid;
                        keptHeld = held;
                        keptX = ax;
                        keptY = ay;
                        keptZ = az;
                        keptAnswerX = answerX;
                        keptAnswerY = answerY;
                        keptAnswerZ = answerZ;
                    }
                    if (tail == null) {
                        tail = new Tail();
                    }
                    // The mark of the drain after the first look: the block it saw is written to the client in between.
                    tail.set(kept++, x, y, z, acked, nanos, flags, failed, hitX, hitY, hitZ,
                            !same ? 0L : lookedMark != 0L ? lookedMark : mark, backX, backY, backZ);
                    held = true;
                    continue;
                }
                judged++;
                count(failed, a, b, c, dd, x, y, z);
                held = true;
                continue;
            }
            if (waits) {
                tail.set(kept++, x, y, z, acked, nanos, flags, NONE, 0, 0, 0, 0L, backX, backY, backZ);
            } else if (judge) {
                judged++;
                pass(0, a);
                pass(1, b);
                if (shapes) {
                    pass(2, c);
                    pass(3, dd);
                    if (guarded) {
                        glitch(world, x, y, z, (flags & AFTER_OMITTED) != 0 ? OMITTED + EPSILON : EPSILON,
                                (flags & STEP) != 0, nanos);
                    }
                }
            }
            if (inWorld) {
                if ((flags & ANSWER) != 0) {
                    answerX = walksIn ? x : Double.NaN;
                    answerY = walksIn ? y : Double.NaN;
                    answerZ = walksIn ? z : Double.NaN;
                }
                reference(x, y, z);
                if (!waits && Protocols.putsBack(version)) {
                    stood(x, y, z);
                }
            }
        }
        if (tail != null) {
            tail.size = kept;
        }
        if (waits) {
            refValid = keptValid;
            held = keptHeld;
            ax = keptX;
            ay = keptY;
            az = keptZ;
            answerX = keptAnswerX;
            answerY = keptAnswerY;
            answerZ = keptAnswerZ;
        }
    }

    /**
     * The rule the move to {@code x, y, z} fails from the reference (0 PhaseA, 1 PhaseB, 2 PhaseC, 3 PhaseD; the block
     * in {@code hitX, hitY, hitZ}), or {@link #NONE}. Changes nothing but the scratch fields.
     */
    private int judge(BlockView view, PredictionWorld world, PredictionWorld shapeWorld, boolean shapes,
                      CheckSettings a, CheckSettings b, CheckSettings c, CheckSettings dd, double x, double y, double z,
                      long acked, long nanos, int flags, double omitted) {
        double slack = (flags & AFTER_OMITTED) != 0 ? omitted + EPSILON : EPSILON;
        boolean step = (flags & STEP) != 0;
        if (world != null && world.table() != null) {
            world.peek(acked, nanos); // the view as well
        }
        if (a.enabled && into(view, x, y, z, acked, a.margin)) {
            return 0;
        }
        if (b.enabled && !held && through(view, x, y, z, acked, slack, step)) {
            return 1;
        }
        if (shapes) {
            world.peek(acked, nanos);
            if (c.enabled && intoShape(view, shapeWorld, x, y, z, acked, c.margin)) {
                return 2;
            }
            if (dd.enabled && !held && throughShape(shapeWorld, x, y, z, slack, step)) {
                return 3;
            }
        }
        return NONE;
    }

    /**
     * True if no rule fails the move just judged from {@code backX, backY, backZ} either. Changes nothing but the
     * scratch fields, and those not if one does: the failure is the one from the reference.
     */
    private boolean fromBack(BlockView view, PredictionWorld world, PredictionWorld shapeWorld, boolean shapes,
                             CheckSettings a, CheckSettings b, CheckSettings c, CheckSettings dd, double x, double y,
                             double z, long acked, long nanos, int flags, double omitted, double backX, double backY,
                             double backZ) {
        double refX = ax;
        double refY = ay;
        double refZ = az;
        boolean wasHeld = held;
        int blockX = hitX;
        int blockY = hitY;
        int blockZ = hitZ;
        double depth = hitDepth;
        ax = backX;
        ay = backY;
        az = backZ;
        held = false;
        boolean clean = judge(view, world, shapeWorld, shapes, a, b, c, dd, x, y, z, acked, nanos,
                flags & STEP | AFTER_OMITTED, omitted) == NONE;
        ax = refX;
        ay = refY;
        az = refZ;
        held = wasHeld;
        hitX = blockX;
        hitY = blockY;
        hitZ = blockZ;
        hitDepth = depth;
        return clean;
    }

    /** As {@link #fromBack} from the last position sent as a move ({@link #SENT}), if the way there passes them too. */
    private boolean fromSent(BlockView view, PredictionWorld world, PredictionWorld shapeWorld, boolean shapes,
                             CheckSettings a, CheckSettings b, CheckSettings c, CheckSettings dd, double x, double y,
                             double z, long acked, long nanos, int flags, double omitted, double sentX, double sentY,
                             double sentZ) {
        if (held) {
            return false;
        }
        int blockX = hitX;
        int blockY = hitY;
        int blockZ = hitZ;
        double depth = hitDepth;
        tx = sentX;
        ty = sentY;
        tz = sentZ;
        boolean reached = judge(view, world, shapeWorld, shapes, a, b, c, dd, sentX, sentY, sentZ, acked, nanos,
                STEP | AFTER_OMITTED, omitted) == NONE;
        tx = x;
        ty = y;
        tz = z;
        hitX = blockX;
        hitY = blockY;
        hitZ = blockZ;
        hitDepth = depth;
        return reached && fromBack(view, world, shapeWorld, shapes, a, b, c, dd, x, y, z, acked, nanos, flags, omitted,
                sentX, sentY, sentZ);
    }

    private void stood(double x, double y, double z) {
        if (stood == null) {
            stood = new double[3 * STOOD];
        }
        int i = 3 * (stoodCount++ & STOOD - 1);
        stood[i] = x;
        stood[i + 1] = y;
        stood[i + 2] = z;
    }

    /** True if {@code x, y, z} was one of the last {@link #STOOD} references. */
    private boolean stoodAt(double x, double y, double z) {
        for (int i = 3 * Math.min(stoodCount, STOOD) - 3; i >= 0; i -= 3) {
            if (stood[i] == x && stood[i + 1] == y && stood[i + 2] == z) {
                return true;
            }
        }
        return false;
    }

    /** Counts a failure of rule {@code i} for the move just judged; the rules before it passed. */
    private void count(int i, CheckSettings a, CheckSettings b, CheckSettings c, CheckSettings dd, double x, double y,
                       double z) {
        if (i > 0) {
            pass(0, a);
        }
        if (i > 1) {
            pass(1, b);
        }
        if (i > 2) {
            pass(2, c);
        }
        String block = hitX + "," + hitY + "," + hitZ;
        if (i == 0 || i == 2) {
            maxDepth = Math.max(maxDepth, hitDepth);
            fail(i, i == 0 ? a : c, String.format("moved %.4f into %s %s", hitDepth,
                    i == 0 ? "solid block" : "the shape of block", block));
            return;
        }
        double d = Math.sqrt((x - ax) * (x - ax) + (y - ay) * (y - ay) + (z - az) * (z - az));
        fail(i, i == 1 ? b : dd, String.format("moved %.3f through %s %s", d,
                i == 1 ? "solid block" : "the shape of block", block));
    }

    /**
     * Main thread: a failure waits for a later drain. The platform holds the safe position where it was meanwhile, so
     * the setback still reaches the near side.
     */
    public boolean waiting() {
        return tail != null && tail.size > 0;
    }

    /**
     * A move that no check passes from the reference: true if it passes them all from a place the client may have put
     * its player back to by itself ({@link PredictionWorld#returns}). It is the new reference then. Where the player
     * stood is known as far as a position that the client left out.
     */
    private boolean wentBack(BlockView view, PredictionWorld world, double x, double y, double z, long acked, int flags,
                             double omitted, CheckConfig cfg) {
        double fromX = ax;
        double fromY = ay;
        double fromZ = az;
        int depthX = hitX;
        int depthY = hitY;
        int depthZ = hitZ;
        double depth = hitDepth;
        double t = omitted + EPSILON;
        boolean step = (flags & STEP) != 0;
        for (int i = world.returns(back) - 1; i >= 0; i--) {
            ax = back[3 * i];
            ay = back[3 * i + 1];
            az = back[3 * i + 2];
            if (!into(view, x, y, z, acked, cfg.get(CheckType.PHASE_A).margin) && !through(view, x, y, z, acked, t, step)
                    && !intoShape(view, world, x, y, z, acked, cfg.get(CheckType.PHASE_C).margin)
                    && !throughShape(world, x, y, z, t, step)) {
                reference(x, y, z);
                return true;
            }
        }
        ax = fromX;
        ay = fromY;
        az = fromZ;
        hitX = depthX;
        hitY = depthY;
        hitZ = depthZ;
        hitDepth = depth;
        return false;
    }

    /** The boxes {@code EntityDimensions.scale} makes of the player's: in float, as the client. */
    private void body(int version, float scale, float step) {
        height = scale == 1.0F ? Protocols.lowestBox(version) : (float) Protocols.lowestBox(version) * scale;
        half = scale == 1.0F ? HALF_WIDTH : 0.6F * scale / 2.0F;
        standing = scale == 1.0F ? HEIGHT : 1.8F * scale;
        maxStep = step;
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
     * that the reference box does not overlap. Only cells outside the reference box are looked up.
     */
    private boolean into(BlockView view, double x, double y, double z, long acked, double margin) {
        double t = EPSILON + Math.max(0.0D, margin);
        double minX = x - half;
        double maxX = x + half;
        double minY = y;
        double maxY = y + height;
        double minZ = z - half;
        double maxZ = z + half;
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
        }
        return found;
    }

    /**
     * PhaseB: every path one tick can take from the reference to {@code x, y, z} sweeps a full cube neither end
     * overlaps. {@code t}: how far a cell must reach into a sweep to count.
     */
    private boolean through(BlockView view, double x, double y, double z, long acked, double t, boolean step) {
        double dx = x - ax;
        double dy = y - ay;
        double dz = z - az;
        // y, x, z (no step); 1.14+ also y, z, x.
        if (pathClear(view, acked, t, 0.0D, false, false, dx, dy, dz)
                || zFirst && pathClear(view, acked, t, 0.0D, false, true, dx, dy, dz)) {
            return false;
        }
        int bx = hitX;
        int by = hitY;
        int bz = hitZ;
        if (stepPath(step, dy, t)) {
            // The step: up by a lift, x, z, then down to the final height. The fewest cells are swept at the lowest
            // lift and at the lift that just clears the cell layer at the feet.
            double h0 = lowestLift(dy);
            double h1 = Math.ceil(ay) - ay;
            if (pathClear(view, acked, t, h0, true, false, dx, dy, dz)
                    || (h1 > h0 && h1 <= maxStep && pathClear(view, acked, t, h1, true, false, dx, dy, dz))
                    || zFirst && (pathClear(view, acked, t, h0, true, true, dx, dy, dz)
                    || (h1 > h0 && h1 <= maxStep && pathClear(view, acked, t, h1, true, true, dx, dy, dz)))) {
                return false;
            }
        }
        hitX = bx;
        hitY = by;
        hitZ = bz;
        return true;
    }

    /**
     * Whether a step may have led to {@code dy}: from or to the ground, up to 0.6 higher; 1.14-1.20.6 also lower, and as
     * high as a jump or a knockback rises ({@link Protocols#stepFalls}).
     */
    private boolean stepPath(boolean step, double dy, double t) {
        return stepFalls ? step || dy < 0.0D : step && dy >= -t && dy <= maxStep + t;
    }

    /** A step ends where it lifted to or lower; 1.14-1.20.6 it goes on by the move's own rise from any lift. */
    private double lowestLift(double dy) {
        return stepFalls ? 0.0D : Math.max(0.0D, dy);
    }

    /**
     * One path's sweeps, from the reference box; true if none of them holds a full cube outside both ends.
     * {@code zx}: z before x (1.14+ when {@code abs(x) < abs(z)}).
     */
    private boolean pathClear(BlockView view, long acked, double t, double lift, boolean step, boolean zx, double dx,
                              double dy, double dz) {
        double minX = ax - half;
        double minY = ay;
        double minZ = az - half;
        double w = 2.0D * half;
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
        if (zx) {
            if (!sweepClear(view, acked, t, minX, minY, minZ, w, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
        if (!sweepClear(view, acked, t, minX, minY, minZ, w, 0, dx)) {
            return false;
        }
        minX += dx;
        if (!zx) {
            if (!sweepClear(view, acked, t, minX, minY, minZ, w, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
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
        double sMaxY = minY + height;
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
        if (Cells.more(x0, x1, y0, y1, z0, z1, MAX_CELLS)) {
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

    // ---- glitch guard (main thread) ------------------------------------------------------------------------------

    /** How long a glitch waits for the server's own answer (a dig or click it allows) before it sets back. */
    public static final long GLITCH_CONFIRM_NANOS = 500_000_000L;
    private static final int GLITCHES = 4;
    private final int[] glitchCell = new int[3 * GLITCHES];
    private final long[] glitchAt = new long[GLITCHES];
    private final int[] glitchState = new int[GLITCHES];
    private int glitchCount;
    private boolean glitchSeen;
    private long glitchSetbacks;

    /**
     * A move a legit client may make in its own world that the server's does not allow: into or through a block the
     * client may hold either way (a door it clicked or a block it dug, which the server may refuse: WorldGuard, a
     * spawn protection; a change by another player in flight) where the server holds a collision box. The client is
     * not cheating (its world showed the way open), so nothing is reported; a knockback into a door the server never
     * opened is how a glitch phase works. Kept until {@link #glitchConfirmed}.
     */
    private void glitch(PredictionWorld world, double x, double y, double z, double t, boolean step, long nanos) {
        serverMode = true;
        try {
            boolean hit = intoShape(null, world, x, y, z, 0L, 0.0D) || throughShape(world, x, y, z, t, step);
            if (!hit || glitchCount == GLITCHES) {
                return;
            }
            int k = glitchCount++;
            glitchCell[3 * k] = hitX;
            glitchCell[3 * k + 1] = hitY;
            glitchCell[3 * k + 2] = hitZ;
            glitchAt[k] = nanos;
            glitchState[k] = world.serverState(hitX, hitY, hitZ);
            glitchSeen = true;
        } finally {
            serverMode = false;
        }
    }

    /**
     * Main thread: true once since a glitch was seen (the platform holds the safe position where it was, so a setback
     * still reaches the near side).
     */
    public boolean takeGlitchSeen() {
        boolean seen = glitchSeen;
        glitchSeen = false;
        return seen;
    }

    /**
     * Main thread: true if a glitch seen {@link #GLITCH_CONFIRM_NANOS} or longer before {@code now} still stands: the
     * server still holds the block in the state the client went into or through (it refused the click or the dig). Then the platform
     * sets the player back. A glitch whose block the server let go (it opened the door, the dig broke it) is dropped.
     */
    public boolean glitchConfirmed(PredictionWorld world, long now) {
        boolean confirmed = false;
        int kept = 0;
        for (int k = 0; k < glitchCount; k++) {
            if (now - glitchAt[k] < GLITCH_CONFIRM_NANOS) {
                if (kept != k) {
                    System.arraycopy(glitchCell, 3 * k, glitchCell, 3 * kept, 3);
                    glitchAt[kept] = glitchAt[k];
                    glitchState[kept] = glitchState[k];
                }
                kept++;
                continue;
            }
            int x = glitchCell[3 * k];
            int y = glitchCell[3 * k + 1];
            int z = glitchCell[3 * k + 2];
            if (!confirmed && world.serverState(x, y, z) == glitchState[k] && serverHolds(world, x, y, z)) {
                confirmed = true;
            }
        }
        glitchCount = kept;
        if (confirmed) {
            glitchSetbacks++;
            // The reference is where the client went: the setback's answer starts a new one.
            refValid = false;
        }
        return confirmed;
    }

    /** True if the server holds a collision box in the cell (any non-air state with a shape). */
    private boolean serverHolds(PredictionWorld world, int bx, int by, int bz) {
        int state = world.serverState(bx, by, bz);
        if (state <= 0 || BlockStates.twoStates(state)) {
            return false;
        }
        server.world = world;
        boxes.clear();
        BlockShapes.collect(server, bx, by, bz, bx - 1.0D, by - 1.0D, bz - 1.0D, bx + 2.0D, by + 2.0D, bz + 2.0D,
                boxes);
        return boxes.size() > 0;
    }

    /** Main thread: a glitch waits for {@link #glitchConfirmed}. */
    public boolean glitchPending() {
        return glitchCount > 0;
    }

    /** Glitch phases set back (main thread). */
    public long glitchSetbacks() {
        return glitchSetbacks;
    }

    /**
     * PhaseC: a collision box of a block the client certainly has that the box at {@code x, y, z} overlaps by more
     * than {@code EPSILON + margin} on every axis and the reference box does not overlap ({@link #opensToReference}).
     * Cells {@code view} counts as walls are PhaseA's.
     */
    private boolean intoShape(BlockView view, PredictionWorld world, double x, double y, double z, long acked,
                              double margin) {
        double t = EPSILON + Math.max(0.0D, margin);
        double minX = x - half;
        double maxX = x + half;
        double minY = y;
        double maxY = y + height;
        double minZ = z - half;
        double maxZ = z + half;
        int x0 = first(minX, t);
        int x1 = last(maxX, t);
        // Fences, walls and gates reach 0.5 above their cell.
        int y0 = first(minY, t) - 1;
        int y1 = last(maxY, t);
        int z0 = first(minZ, t);
        int z1 = last(maxZ, t);
        boolean found = false;
        double deepest = 0.0D;
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (view != null && view.solid(bx, by, bz, acked)
                            || !shapeBoxes(world, bx, by, bz, minX, minY, minZ, maxX, maxY, maxZ)) {
                        continue;
                    }
                    for (int i = 0; i < boxes.size(); i++) {
                        double depth = Math.min(Math.min(span(minX, maxX, boxes.minX(i), boxes.maxX(i)),
                                span(minY, maxY, boxes.minY(i), boxes.maxY(i))),
                                span(minZ, maxZ, boxes.minZ(i), boxes.maxZ(i)));
                        if (depth <= t || touchesReference(i) || opensToReference(i)) {
                            continue;
                        }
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
        }
        if (found) {
            hitDepth = deepest;
        }
        return found;
    }

    /**
     * PhaseD: as {@link #through} over every collision box. The step is tried at the lowest lift, then at the top of
     * each box that blocks it at the feet, up to 0.6: a lift between two of those sweeps the same boxes or more.
     */
    private boolean throughShape(PredictionWorld world, double x, double y, double z, double t, boolean step) {
        double dx = x - ax;
        double dy = y - ay;
        double dz = z - az;
        if (shapePathClear(world, t, 0.0D, false, false, dx, dy, dz)
                || zFirst && shapePathClear(world, t, 0.0D, false, true, dx, dy, dz)) {
            return false;
        }
        int bx = hitX;
        int by = hitY;
        int bz = hitZ;
        if (stepPath(step, dy, t)) {
            double lift = lowestLift(dy);
            for (int tries = 0; tries < 8 && lift <= maxStep; tries++) {
                if (shapePathClear(world, t, lift, true, false, dx, dy, dz)) {
                    return false;
                }
                double next = hitTop - ay;
                if (zFirst) {
                    if (shapePathClear(world, t, lift, true, true, dx, dy, dz)) {
                        return false;
                    }
                    // The lower of the two blockers' tops above this lift.
                    double other = hitTop - ay;
                    if (other > lift + 1.0E-9D && (!(next > lift + 1.0E-9D) || other < next)) {
                        next = other;
                    }
                }
                if (!(next > lift + 1.0E-9D)) {
                    break;
                }
                lift = next;
            }
        }
        hitX = bx;
        hitY = by;
        hitZ = bz;
        return true;
    }

    private boolean shapePathClear(PredictionWorld world, double t, double lift, boolean step, boolean zx, double dx,
                                   double dy, double dz) {
        double minX = ax - half;
        double minY = ay;
        double minZ = az - half;
        double w = 2.0D * half;
        double up = step ? lift : dy;
        if (!shapeSweepClear(world, t, minX, minY, minZ, w, 1, up)) {
            return false;
        }
        minY += up;
        if (zx) {
            if (!shapeSweepClear(world, t, minX, minY, minZ, w, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
        if (!shapeSweepClear(world, t, minX, minY, minZ, w, 0, dx)) {
            return false;
        }
        minX += dx;
        if (!zx) {
            if (!shapeSweepClear(world, t, minX, minY, minZ, w, 2, dz)) {
                return false;
            }
            minZ += dz;
        }
        return !step || shapeSweepClear(world, t, minX, minY, minZ, w, 1, (ay + dy) - minY);
    }

    /** The box at {@code min*} moved {@code d} along {@code axis}: true if it sweeps no collision box outside both ends. */
    private boolean shapeSweepClear(PredictionWorld world, double t, double minX, double minY, double minZ, double w,
                                    int axis, double d) {
        if (d == 0.0D) {
            return true;
        }
        double sMinX = minX;
        double sMaxX = minX + w;
        double sMinY = minY;
        double sMaxY = minY + height;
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
        int y0 = first(sMinY, t) - 1;
        int y1 = last(sMaxY, t);
        int z0 = first(sMinZ, t);
        int z1 = last(sMaxZ, t);
        if (Cells.more(x0, x1, y0, y1, z0, z1, MAX_CELLS)) {
            return true;
        }
        for (int bx = x0; bx <= x1; bx++) {
            for (int by = y0; by <= y1; by++) {
                for (int bz = z0; bz <= z1; bz++) {
                    if (!shapeBoxes(world, bx, by, bz, sMinX, sMinY, sMinZ, sMaxX, sMaxY, sMaxZ)) {
                        continue;
                    }
                    for (int i = 0; i < boxes.size(); i++) {
                        if (span(sMinX, sMaxX, boxes.minX(i), boxes.maxX(i)) <= t
                                || span(sMinY, sMaxY, boxes.minY(i), boxes.maxY(i)) <= t
                                || span(sMinZ, sMaxZ, boxes.minZ(i), boxes.maxZ(i)) <= t
                                || touchesReference(i) || touchesTarget(i)) {
                            continue;
                        }
                        hitX = bx;
                        hitY = by;
                        hitZ = bz;
                        hitTop = boxes.maxY(i);
                        return false;
                    }
                }
            }
        }
        return true;
    }

    /**
     * Fills {@link #boxes} with the collision boxes of the block at {@code bx, by, bz} that meet the query box; false
     * if there are none or the client's shape there is not certain (unknown, one of two states, a guessed shape).
     */
    private boolean shapeBoxes(PredictionWorld world, int bx, int by, int bz, double qMinX, double qMinY,
                               double qMinZ, double qMaxX, double qMaxY, double qMaxZ) {
        int wall = world.borderWall(bx, bz);
        if (wall != 0) {
            // The world border's wall: stone to the client (not a cell it may hold either way).
            if (serverMode || wall < 0) {
                return false;
            }
            boxes.clear();
            boxes.add(bx, by, bz, bx + 1.0D, by + 1.0D, bz + 1.0D);
            return true;
        }
        int state = world.state(bx, by, bz);
        BlockStates shapes = world;
        if (serverMode) {
            // The glitch guard: only the cells the client may hold either way (its own click or dig, maybe cancelled
            // by the server; another player's change in flight), read as the server holds them.
            if (!BlockStates.twoStates(state)) {
                return false;
            }
            server.world = world;
            shapes = server;
            state = world.serverState(bx, by, bz);
            if (BlockStates.twoStates(state)) {
                return false;
            }
        }
        if (state <= 0 || BlockStates.twoStates(state)) {
            return false;
        }
        boxes.clear();
        int id = state >>> 4;
        if (isDoor(id) && BlockStates.twoStates(shapes.state(bx, (state & 8) != 0 ? by - 1 : by + 1, bz))) {
            // A door's shape is its lower half's: one the client may hold open or closed is not certain.
            return false;
        }
        if (id == CHEST || id == TRAPPED_CHEST) {
            // Every chest variant holds this part (BlockShapes.chestBox).
            boxes.add(bx + 0.0625D, by, bz + 0.0625D, bx + 0.9375D, by + 0.875D, bz + 0.9375D);
            return true;
        }
        if (id == ANVIL) {
            boxes.add(bx + 0.125D, by, bz + 0.125D, bx + 0.875D, by + 1.0D, bz + 0.875D);
            return true;
        }
        BlockShapes.collect(shapes, bx, by, bz, qMinX, qMinY, qMinZ, qMaxX, qMaxY, qMaxZ, boxes);
        return !boxes.uncertain() && boxes.size() > 0;
    }

    /** {@link PredictionWorld#serverState} as {@link BlockStates}, for the shapes of the glitch guard's cells. */
    private static final class ServerStates implements BlockStates {
        PredictionWorld world;

        @Override
        public int state(int x, int y, int z) {
            return world.serverState(x, y, z);
        }
    }

    private final ServerStates server = new ServerStates();
    /** Main thread: {@link #shapeBoxes} reads the guard's cells (see {@link #glitchConfirmed}). */
    private boolean serverMode;

    private static boolean isDoor(int id) {
        return id == 64 || id == 71 || id >= 193 && id <= 197;
    }

    private static final int CHEST = 54;
    private static final int TRAPPED_CHEST = 146;
    private static final int ANVIL = 145;

    /** Overlap of {@code [min, max]} with {@code [bMin, bMax]} (negative: apart). */
    static double span(double min, double max, double bMin, double bMax) {
        return Math.min(max, bMax) - Math.max(min, bMin);
    }

    /**
     * Up to 1.12.2 a client whose box is a rounding error inside a block walks into it: its own collision only stops a
     * box that is not in yet ({@code AxisAlignedBB.calculateXOffset}). Two ways lead there. A teleport builds the box
     * from the position: these are the last answer's coordinates. And a move that a block stops ends exactly at its
     * face, but for the faces under 1 from an axis of the world that are not on it ({@link #ROUNDED}). NaN and false for
     * a newer client (it forgives 1.0E-7).
     */
    private double answerX = Double.NaN;
    private double answerY = Double.NaN;
    private double answerZ = Double.NaN;
    private boolean walksIn;
    /**
     * How far the edge of a box around a reported position may be from the client's, which adds its moves to both edges
     * and reports the middle. Within 1 of an axis; farther out {@link Math#ulp} grows past it.
     */
    private static final double ROUNDED = 1.0E-12D;

    /**
     * On one axis: true if the reference box, from {@code below} under {@code at} to {@code above} over it, reaches into
     * {@code [bMin, bMax]}, by more than a hair that a cheat could claim, or by the rounding of the last teleport. Not by
     * a longer hair of the teleport's: a setback goes to a position the client claimed.
     */
    private static boolean within(double at, double answer, double below, double above, double bMin, double bMax) {
        if (span(at - below, at + above, bMin, bMax) > EPSILON) {
            return true;
        }
        double rounding = Math.max(ROUNDED, 4.0D * Math.ulp(at));
        double in = span(answer - below, answer + above, bMin, bMax);
        return Math.abs(at - answer) <= rounding && in > 0.0D && in <= rounding;
    }

    /** On one axis: true if the client may have been stopped at {@code [bMin, bMax]} a rounding error inside it. */
    private static boolean stoppedInside(double min, double max, double bMin, double bMax) {
        double face = max - bMin < bMax - min ? bMin : bMax;
        return face > -1.0D && face < 1.0D && face != 0.0D && Math.abs(span(min, max, bMin, bMax)) <= ROUNDED;
    }

    /** True if the reference box overlaps box {@code i} of {@link #boxes} ({@link #within}). */
    private boolean touchesReference(int i) {
        return within(ax, answerX, half, half, boxes.minX(i), boxes.maxX(i))
                && within(ay, answerY, 0.0D, standing, boxes.minY(i), boxes.maxY(i))
                && within(az, answerZ, half, half, boxes.minZ(i), boxes.maxZ(i));
    }

    /** True if a client at the reference may walk into box {@code i} of {@link #boxes}: it is inside, but for rounding. */
    private boolean opensToReference(int i) {
        return walksIn
                && (within(ax, answerX, half, half, boxes.minX(i), boxes.maxX(i))
                || stoppedInside(ax - half, ax + half, boxes.minX(i), boxes.maxX(i)))
                && within(ay, answerY, 0.0D, standing, boxes.minY(i), boxes.maxY(i))
                && (within(az, answerZ, half, half, boxes.minZ(i), boxes.maxZ(i))
                || stoppedInside(az - half, az + half, boxes.minZ(i), boxes.maxZ(i)));
    }

    /** True if the box at the position being judged overlaps box {@code i} of {@link #boxes} at all. */
    private boolean touchesTarget(int i) {
        return span(tx - half, tx + half, boxes.minX(i), boxes.maxX(i)) > 0.0D
                && span(ty, ty + standing, boxes.minY(i), boxes.maxY(i)) > 0.0D
                && span(tz - half, tz + half, boxes.minZ(i), boxes.maxZ(i)) > 0.0D;
    }

    /**
     * True if the reference box overlaps cell {@code bx, by, bz} ({@link #within}): standing against a wall, even
     * claimed a hair into it, is no reason to be let through.
     */
    private boolean inReference(int bx, int by, int bz) {
        return within(ax, answerX, half, half, bx, bx + 1)
                && within(ay, answerY, 0.0D, standing, by, by + 1)
                && within(az, answerZ, half, half, bz, bz + 1);
    }

    private double tx;
    private double ty;
    private double tz;

    /** True if the box at the position being judged overlaps the cell at all (PhaseA's business). */
    private boolean inTarget(int bx, int by, int bz) {
        return overlap(tx - half, tx + half, bx) > 0.0D && overlap(ty, ty + standing, by) > 0.0D
                && overlap(tz - half, tz + half, bz) > 0.0D;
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

    @Override
    public boolean owns(double x, double y, double z) {
        for (int k = 0; k < failedCount; k++) {
            if (failedX[k] == x && failedY[k] == y && failedZ[k] == z) {
                return true;
            }
        }
        return false;
    }

    private void own(double x, double y, double z) {
        failedX[failedNext] = x;
        failedY[failedNext] = y;
        failedZ[failedNext] = z;
        failedNext = (failedNext + 1) % OWNED;
        failedCount = Math.min(OWNED, failedCount + 1);
    }

    private void fail(int i, CheckSettings s, String detail) {
        checks[i].failWeighted(uuid, name, pingNanos, s, sink, FAIL_WEIGHT, i == 0 || i == 2 ? hitDepth : 1.0D, detail);
    }

    // ---- diagnostics ---------------------------------------------------------------------------------------------

    /** Moves judged (main thread). */
    public long judged() {
        return judged;
    }

    /** Deepest a failed PhaseA or PhaseC move went into a block. */
    public double maxDepth() {
        return maxDepth;
    }
}
