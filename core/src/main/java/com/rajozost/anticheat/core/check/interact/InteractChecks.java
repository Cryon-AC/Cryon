package com.rajozost.anticheat.core.check.interact;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.MouseStep;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.wall.BlockCache;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.LineOfSight;
import com.rajozost.anticheat.core.check.wall.LowPose;
import com.rajozost.anticheat.core.check.wall.PlayerCovers;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * InteractA-D: block interactions the 1.8.9 client could not have made from where it stood. See
 * {@code docs/checks/interact.md}.
 *
 * <p>Every block interaction comes from the same pick: at the start of the tick {@code getMouseOver(1.0F)} casts a ray
 * from the eye of the previous tick (the last reported position plus 1.62, 1.54 sneaking) along the look (yaw of the
 * previous tick, live pitch), up to the block reach (4.5, 5.0 creative). The ray stops at the first block it enters,
 * and an entity whose box (grown by 0.1) it enters before that block takes the click instead (beyond 3.0 the click
 * then does nothing). A {@code C08} with a face (open a chest, press a button, place a block) and a {@code C07} START or
 * FINISH are only sent for that picked block.
 * <ul>
 *   <li><b>InteractA</b>: every line from every possible eye point to the clicked point (the {@code C08} cursor's 1/16
 *       cube) or to the dug block crosses a layer of full blocks first ({@link LineOfSight}). Rotation-free: chest
 *       aura, ghost hand, freecam behind a wall. A dig also fails when every candidate look ray (InteractD's) that
 *       reaches the block enters a full block first: the pick stops at the first block, so a look through a wall to a
 *       block whose top shows over it cannot dig it. Needs blocks, so judged on the main thread ({@link #drain}) like
 *       WallA, and confirmed on a later drain only if the wall still stands.</li>
 *   <li><b>InteractB</b>: every such line enters another player's box first ({@link PlayerCovers}), from packets only.
 *       Skipped while the eye may be inside a player. For 1.9+ clients the box of an end crystal they have not hit
 *       too: a crystal aura that clicks a base through a crystal.</li>
 *   <li><b>InteractC</b>: the dug block is farther than the block reach: where a candidate look ray enters its cell
 *       (the pick stops at the reach), else its nearest point from either eye height (Nuker, BlockReach, freecam).
 *       Block clicks are ScaffoldC's.</li>
 *   <li><b>InteractD</b>: no ray from either eye height along any candidate rotation (as ScaffoldB) enters the dug
 *       block (Nuker, digging without turning). Skipped in a tick where the server set the rotation. Block clicks are
 *       ScaffoldB's.</li>
 * </ul>
 * <p>1.9+ clients (ViaVersion) are judged as version branches of the same pick ({@link BlockPick}): the release's eye
 * heights (1.27 crouching from 1.14, 0.4 swimming from 1.13), look formula and pick rotation (from 1.11 the tick's own,
 * and the previous packet's while the tick may have been an idle one without a flying packet), the release's move
 * threshold as slack on the eye, always for a client that skips idle ticks; InteractB with the release's pick border (0
 * from 1.9) and the crouching box of a sneaking player for a 1.14+ viewer, only where the span up to the interaction is
 * certainly one tick (the others' interpolation may have run on through skipped ticks). A pick from inside the dug
 * block hits it in every release. A judgement only the eye of a lower pose passes (a 1.13+ swimmer's; a 1.14+ client's
 * that crouches or lies by itself where a block leaves no room) waits for the main thread to look at the blocks around
 * the player ({@link PoseClicks}), so no such eye counts in the open. ViaVersion drops off-hand block clicks and turns a
 * click without a block into a
 * face-255 {@code C08}, which is not judged; the cursor keeps the 1/16 quantisation.
 *
 * <p><b>InteractE</b>: a dug face (START or FINISH) whose plane every possible eye point is behind. The pick's ray
 * enters a block through a face whose outer side its eye is on, and the {@code C07} names that face
 * ({@code sideHit}); a block the eye is below cannot be dug from the top, and so on. Judged on full cubes only (their
 * box is the cell; any other box needs the block's data), with the eye's slack, and not while the eye may be inside
 * the block. For 1.9+ clients every eye of the release's pick. Rotation-free: Nukers and packet miners that name a fixed face.
 *
 * <p>Nothing is judged while the player may ride, be in spectator mode or look through another entity. Network thread:
 * fixed arrays for at most {@value #MAX_PENDING} interactions per tick; a query for the main thread is allocated per
 * interaction (a few per second at most), at most {@value #MAX_QUEUED} wait.
 */
public final class InteractChecks implements PlayerContext.PlaceListener, PlayerContext.DigListener,
        PlayerContext.TickListener, PlayerContext.PacketFieldListener {

    static final int MAX_PENDING = 8;
    static final int MAX_QUEUED = 64;
    public static final double SURVIVAL_REACH = 4.5D;
    public static final double CREATIVE_REACH = 5.0D;
    /** Float rounding of the eye and the block (every trig variant is tried exactly, as Scaffold). */
    static final double NUMERIC_SLACK = 0.01D;
    /** Interactions this close to a server teleport, respawn or world change are not judged by InteractA. */
    public static final long GRACE_NANOS = WallChecks.GRACE_NANOS;
    public static final long SETTLE_NANOS = WallChecks.SETTLE_NANOS;
    public static final long NEVER = WallChecks.NEVER;
    private static final double CUBE = 1.0D / 16.0D;
    /** The cursor byte is {@code (int) ((float) f * 16)}: float rounding may put the true point just outside. */
    private static final double CURSOR_SLACK = 1.0e-4D;
    private static final double MAX_EXPANSION = 3.0D;
    /** As {@code WallChecks.eyeBox}: float rounding of the eye. */
    private static final double EYE_SLACK = 1.0e-3D;

    private static final int KIND_PLACE = 0;
    private static final int KIND_DIG = 1;

    /** One block interaction for InteractA, captured on the network thread and judged on the main thread. */
    private static final class Query {
        final long nanos;
        final boolean dig;
        final int x;
        final int y;
        final int z;
        /** The eyes of the poses the client's packets say; with a lower one's too once {@link #seenLower} let it in. */
        double[] eye;
        final double[] target;
        final long ackedSequence;
        final UUID player;
        final String name;
        final long pingNanos;
        /** 1.13+: how low {@link #eye} goes in the crouching and the swimming pose (NaN: not one of the release's). */
        double crouchedEye = Double.NaN;
        double lyingEye = Double.NaN;
        double feetY;
        double slack;
        boolean maySwim;
        LineOfSight.Proof proof;
        /**
         * A dig: the client's own look rays to the block ({@link #RAY} doubles each: origin, unit direction, distance at which it
         * reaches the target, how far a wall may be shrunk), or null: every one crosses a full block first.
         */
        double[] rays;
        /** The block a ray was stopped at, for the report. */
        int wallX;
        int wallY;
        int wallZ;
        long mark;

        Query(long nanos, boolean dig, int x, int y, int z, double[] eye, double[] target, long ackedSequence,
              UUID player, String name, long pingNanos) {
            this.nanos = nanos;
            this.dig = dig;
            this.x = x;
            this.y = y;
            this.z = z;
            this.eye = eye;
            this.target = target;
            this.ackedSequence = ackedSequence;
            this.player = player;
            this.name = name;
            this.pingNanos = pingNanos;
        }
    }

    /** The view without the interacted block itself: the ray ends in it. Main thread. */
    private static final class Without implements BlockView {
        BlockView view;
        int x;
        int y;
        int z;

        @Override
        public boolean solid(int bx, int by, int bz, long ackedSequence) {
            return !(bx == x && by == y && bz == z) && view.solid(bx, by, bz, ackedSequence);
        }
    }

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;
    private final EntityWallChecks.Occluders occluders;
    private final SubCheck wallCheck = new SubCheck(CheckType.INTERACT_A);
    private final SubCheck playerCheck = new SubCheck(CheckType.INTERACT_B);
    private final SubCheck reachCheck = new SubCheck(CheckType.INTERACT_C);
    private final SubCheck lookCheck = new SubCheck(CheckType.INTERACT_D);
    private final SubCheck faceCheck = new SubCheck(CheckType.INTERACT_E);
    // InteractD, silent rotations: the looks of the last RING ticks, whether a dig came in each, and whether the look
    // was the client's own.
    private static final int RING = 32;
    /** Ticks back in which a return to the exact look is looked for (as ScaffoldI). */
    static final int RETURN_WINDOW = 30;
    private final float[] ringYaw = new float[RING];
    private final float[] ringPitch = new float[RING];
    private final boolean[] ringDig = new boolean[RING];
    private final boolean[] ringBlind = new boolean[RING];
    /** InteractD: the player's mouse step. */
    private final MouseStep mouse = new MouseStep();
    private long tick;
    private long lastDigTick = Long.MIN_VALUE / 2;
    private boolean dugThisTick;
    private long returnsFailed;
    private final PlayerCovers covers = new PlayerCovers();

    // ---- network thread state ----
    /** InteractE: the face of the {@code C07} START/FINISH whose raw fields came last (-1: none). */
    private int rawDigFace = -1;
    private final int[] digFace = new int[MAX_PENDING];
    private final boolean[] digFullCube = new boolean[MAX_PENDING];
    private volatile long facesJudged;
    private int pendingFace = -1;
    private int pendingDig = -1;
    private long pendingNanos;
    private int pending;
    private final int[] kinds = new int[MAX_PENDING];
    private final int[] blockX = new int[MAX_PENDING];
    private final int[] blockY = new int[MAX_PENDING];
    private final int[] blockZ = new int[MAX_PENDING];
    private final double[][] eyes = new double[MAX_PENDING][];
    private final double[][] targets = new double[MAX_PENDING][];
    private final double[] eyeX = new double[MAX_PENDING];
    private final double[] eyeBaseY = new double[MAX_PENDING];
    private final double[] eyeZ = new double[MAX_PENDING];
    /** The eye heights of interaction i's pick from {@code i * BlockPick.MAX_EYES}, {@link #eyeCount} of them. */
    private final double[] eyeHeights = new double[MAX_PENDING * BlockPick.MAX_EYES];
    private final int[] eyeCount = new int[MAX_PENDING];
    /** The eyes looked from: those of {@link #ownEyes}, or the one of {@link #lowerEye}. */
    private double[] heights = eyeHeights;
    private int eyeFrom;
    private int eyeTo;
    private final double[] oneEye = new double[1];
    /** It may have been sprinting, so swimming; {@link #lowers}: the world tells which lower poses it can have had. */
    private final boolean[] maySwim = new boolean[MAX_PENDING];
    private final boolean[] lowers = new boolean[MAX_PENDING];
    /** InteractB: the lower pose from whose eye nothing covers the target ({@link SwimPose#OWN}: none). */
    private final int[] coverPose = new int[MAX_PENDING];
    /** Judgements only a lower pose's eye passes; null until the first. */
    private volatile PoseClicks poseClicks;
    private final double[] slack = new double[MAX_PENDING];
    private final float[] prevYaw = new float[MAX_PENDING];
    private final float[] prevPitch = new float[MAX_PENDING];
    private final float[] tickYaw = new float[MAX_PENDING];
    private final float[] tickPitch = new float[MAX_PENDING];
    private final double[] reach = new double[MAX_PENDING];
    private final int[] coverOutcome = new int[MAX_PENDING];
    private final boolean[] coverCrystal = new boolean[MAX_PENDING];
    private final long[] acked = new long[MAX_PENDING];
    private final long[] arrival = new long[MAX_PENDING];
    private final Aabb cell = new Aabb();
    private final Aabb reachCell = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb work = new Aabb();
    private final Vec3 look = new Vec3();
    private final BlockPick pick = new BlockPick();
    /** The candidate rotations of the dig being judged ({@link BlockPick#rotations}), {@link #rotations} of them. */
    private final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    private final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    private int rotations;
    /** Network thread: the rays of one dig before they are copied into its query. */
    private double[] rayScratch = new double[0];
    /** Main thread: a wall cell, shrunk. */
    private final Aabb wall = new Aabb();
    private final double[][] oneTarget = new double[1][];
    /** Arrival time of the last tick in which a server-set rotation (teleport, respawn) may have been applied. */
    private volatile long lastForcedNanos = NEVER;
    private volatile long playerJudged;
    private volatile long digsJudged;

    // ---- main thread state ----
    private final ConcurrentLinkedQueue<Query> queue = new ConcurrentLinkedQueue<>();
    private final AtomicInteger queued = new AtomicInteger();
    private final ArrayDeque<Query> proven = new ArrayDeque<>();
    private final BlockCache cache = new BlockCache();
    private final Without without = new Without();
    private final LineOfSight sight = new LineOfSight();
    private long wallJudged;

    /** For replays and tests: every other player counts as cover. */
    public InteractChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this(config, sink, EntityWallChecks.Occluders.PACKETS_ONLY);
    }

    public InteractChecks(Supplier<CheckConfig> config, ViolationSink sink, EntityWallChecks.Occluders occluders) {
        this.config = config;
        this.sink = sink;
        this.occluders = occluders;
    }

    // ---- network thread ---------------------------------------------------------------------------------------------

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
        pendingNanos = nanos;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cx, int cy, int cz) {
        int face = pendingFace;
        pendingFace = -1;
        if (face < 0 || face > 5) {
            return;
        }
        // The cursor's 1/16 cube, inside the clicked block (the hit point lies on the block's own box).
        double[] target = {
                clamp(x + cx * CUBE - CURSOR_SLACK, x), clamp(y + cy * CUBE - CURSOR_SLACK, y),
                clamp(z + cz * CUBE - CURSOR_SLACK, z),
                clamp(x + (cx + 1) * CUBE + CURSOR_SLACK, x), clamp(y + (cy + 1) * CUBE + CURSOR_SLACK, y),
                clamp(z + (cz + 1) * CUBE + CURSOR_SLACK, z)};
        capture(player, KIND_PLACE, x, y, z, target);
    }

    private static double clamp(double v, int block) {
        return Math.max(block, Math.min(block + 1.0D, v));
    }

    @Override
    public void onDig(PlayerContext player, int action, long nanos) {
        pendingDig = action == ConnectionEvents.DIG_START || action == ConnectionEvents.DIG_FINISH ? action : -1;
        pendingNanos = nanos;
    }

    @Override
    public void onDigTarget(PlayerContext player, int x, int y, int z, int blockId, int itemId, int efficiency) {
        int action = pendingDig;
        pendingDig = -1;
        if (action < 0) {
            return;
        }
        dugThisTick = true;
        int before = pending;
        capture(player, KIND_DIG, x, y, z, new double[]{x, y, z, x + 1.0D, y + 1.0D, z + 1.0D});
        if (pending > before) {
            digFace[before] = rawDigFace;
            digFullCube[before] = ScaffoldChecks.pickFullCube(blockId);
        }
        rawDigFace = -1;
    }

    @Override
    public void onRawFields(PlayerContext player, int kind, int a, int b, int c, int d, int e, long nanos) {
        if (kind == ConnectionEvents.RAW_DIG) {
            rawDigFace = a == ConnectionEvents.DIG_START || a == ConnectionEvents.DIG_FINISH ? e : -1;
        }
    }

    @Override
    public void onRemovedTarget(PlayerContext player, int entityId, boolean attack, long nanos) {
    }

    /** The state at arrival: the eye of the previous tick and its rotation, before this tick's flying packet. */
    private void capture(PlayerContext player, int kind, int x, int y, int z, double[] target) {
        SelfState self = player.self();
        boolean legacy = player.legacyClient();
        if (pending == MAX_PENDING || !self.hasPosition() || !self.hasLook() || player.selfPossiblyRiding()
                || player.gameMode().possiblyAtPick(GameModeTracker.SPECTATOR, legacy)) {
            return;
        }
        int i = pending++;
        kinds[i] = kind;
        blockX[i] = x;
        blockY[i] = y;
        blockZ[i] = z;
        targets[i] = target;
        pick.follow(player);
        int o = i * BlockPick.MAX_EYES;
        // A 1.8 server's world tells whether the client can have swum or had no room for its pose (PoseClicks).
        lowers[i] = pick.modern() && player.modernSelf() == null;
        maySwim[i] = pick.maySwim(player);
        eyeCount[i] = lowers[i] ? pick.uprightEyes(player, eyeHeights, o) : pick.eyes(player, eyeHeights, o);
        eyeX[i] = self.baseX();
        eyeBaseY[i] = self.baseY();
        eyeZ[i] = self.baseZ();
        double positionSlack = pick.positionSlack(self);
        if (pick.modern()) {
            // Every eye of the release's pick (lowest first), within its move threshold.
            double box = positionSlack + EYE_SLACK;
            eyes[i] = new double[]{self.baseX() - box, self.baseY() + eyeHeights[o] - box, self.baseZ() - box,
                    self.baseX() + box, self.baseY() + eyeHeights[o + eyeCount[i] - 1] + box, self.baseZ() + box};
        } else {
            eyes[i] = WallChecks.eyeBox(self);
        }
        slack[i] = positionSlack + NUMERIC_SLACK;
        prevYaw[i] = self.yaw();
        prevPitch[i] = self.pitch();
        tickYaw[i] = self.tickYaw();
        tickPitch[i] = self.tickPitch();
        reach[i] = player.gameMode().possiblyAtPick(GameModeTracker.CREATIVE, legacy) ? CREATIVE_REACH : SURVIVAL_REACH;
        acked[i] = player.latency().ackedSequence();
        arrival[i] = pendingNanos;
        if (config.get().get(CheckType.INTERACT_B).enabled) {
            // A client that skips idle ticks may have moved the others on through ticks without a flying packet before
            // this one, which the model only follows at the next: players are covers only where the span is certainly
            // one tick, end crystals (never moved) always.
            oneTarget[0] = target;
            covers.setBorder(Protocols.pickBorder(player.protocol()));
            covers.setCrystalsOnly(player.tickGapAt(pendingNanos) != 0);
            coverOutcome[i] = covers.hiddenBehind(player, -1, eyes[i], oneTarget, occluders, false);
            coverCrystal[i] = coverOutcome[i] >= 0 && covers.crystal(coverOutcome[i]);
            coverPose[i] = coverOutcome[i] >= 0 ? uncovered(player, i) : SwimPose.OWN;
        } else {
            coverOutcome[i] = PlayerCovers.SKIP;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean forced = player.rotationForcedThisTick();
        if (forced) {
            lastForcedNanos = nanos;
        }
        int n = pending;
        pending = 0;
        pendingFace = -1;
        pendingDig = -1;
        boolean dug = dugThisTick;
        dugThisTick = false;
        if (poseClicks != null) {
            judgeAnswered(player);
        }
        judgeReturn(player, dug);
        judgeFaces(player, n, forced);
        if (n == 0 || player.cameraAwayThisTick()) {
            return;
        }
        CheckConfig c = config.get();
        CheckSettings sa = c.get(CheckType.INTERACT_A);
        CheckSettings sb = c.get(CheckType.INTERACT_B);
        CheckSettings sc = c.get(CheckType.INTERACT_C);
        CheckSettings sd = c.get(CheckType.INTERACT_D);
        float curYaw = player.self().yaw();
        float curPitch = player.self().pitch();
        for (int i = 0; i < n; i++) {
            boolean dig = kinds[i] == KIND_DIG;
            judgeCover(player, i, sb, dig);
            if (dig) {
                digsJudged++;
                cell.set(blockX[i], blockY[i], blockZ[i], blockX[i] + 1, blockY[i] + 1, blockZ[i] + 1);
                rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i],
                        player.tickGap() > 0, yaws, pitches);
                judgeReach(player, i, sc, !forced);
                if (!forced) {
                    judgeLook(player, i, sd, curYaw, curPitch);
                }
            }
            if (sa.enabled && queued.get() < MAX_QUEUED && !near(arrival[i], lastForcedNanos)) {
                Query q = new Query(arrival[i], dig, blockX[i], blockY[i], blockZ[i], eyes[i], targets[i], acked[i],
                        player.uuid(), player.name(), player.latency().medianRttNanos());
                q.rays = dig && !forced ? lookRays(i) : null;
                if (lowers[i]) {
                    q.feetY = eyeBaseY[i];
                    q.slack = unreported(i);
                    q.maySwim = maySwim[i];
                    q.crouchedEye = eyeBaseY[i] + pick.lowerEye(SwimPose.CROUCHED, maySwim[i]) - q.slack - EYE_SLACK;
                    q.lyingEye = eyeBaseY[i] + pick.lowerEye(SwimPose.LYING, maySwim[i]) - q.slack - EYE_SLACK;
                }
                queue.add(q);
                queued.incrementAndGet();
            }
            eyes[i] = null;
            targets[i] = null;
        }
    }

    // ---- InteractE: the dug face ---------------------------------------------------------------------------------

    /**
     * InteractE: for each dig of a full cube this tick, fails if every eye point (both heights, with the position's
     * slack and {@code margin}) lies behind the plane of the face the {@code C07} named. O(1) per dig, no allocation.
     */
    private void judgeFaces(PlayerContext player, int n, boolean forced) {
        CheckSettings s = config.get().get(CheckType.INTERACT_E);
        if (n == 0 || !s.enabled || forced || player.cameraAwayThisTick()) {
            return;
        }
        for (int i = 0; i < n; i++) {
            int face = digFace[i];
            if (kinds[i] != KIND_DIG || !digFullCube[i] || face < 0 || face > 5) {
                continue;
            }
            double pad = slack[i] + s.margin;
            double minX = eyeX[i] - pad;
            double maxX = eyeX[i] + pad;
            double minY = eyeBaseY[i] + eyeHeights[i * BlockPick.MAX_EYES] - pad;
            double maxY = eyeBaseY[i] + eyeHeights[i * BlockPick.MAX_EYES + eyeCount[i] - 1] + pad;
            double minZ = eyeZ[i] - pad;
            double maxZ = eyeZ[i] + pad;
            int x = blockX[i];
            int y = blockY[i];
            int z = blockZ[i];
            if (maxX > x && minX < x + 1 && maxY > y && minY < y + 1 && maxZ > z && minZ < z + 1) {
                continue; // the ray may start inside the block and leave through any face
            }
            facesJudged++;
            double behind = behind(face, x, y, z, minX, maxX, minY, maxY, minZ, maxZ);
            if (behind <= 0.0D) {
                faceCheck.pass(s);
                continue;
            }
            int pose = SwimPose.OWN;
            for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && face == 0 && pose == SwimPose.OWN; p++) {
                if (lowerEye(i, p) && eyeBaseY[i] + oneEye[0] - pad <= y) {
                    pose = p;
                }
            }
            fail(player, i, faceCheck, s, pose, behind, String.format(
                    "dug %d,%d,%d on its %s face from %.2f blocks behind that face", x, y, z, FACE_NAMES[face], behind));
        }
    }

    static final String[] FACE_NAMES = {"bottom", "top", "north", "south", "west", "east"};

    /**
     * How far the eye box lies behind the plane of {@code face} (1.8 {@code EnumFacing} index) of the cell at
     * {@code x, y, z}: positive only if every point of it is on the inner side.
     */
    static double behind(int face, int x, int y, int z, double minX, double maxX, double minY, double maxY,
                         double minZ, double maxZ) {
        switch (face) {
            case 0:
                return minY - y;
            case 1:
                return y + 1 - maxY;
            case 2:
                return minZ - z;
            case 3:
                return z + 1 - maxZ;
            case 4:
                return minX - x;
            default:
                return x + 1 - maxX;
        }
    }

    // ---- InteractD: the exact look back after the dig (silent rotations) -----------------------------------------------------------------

    /**
     * At the first tick of a new look, looks back up to {@link #RETURN_WINDOW} ticks for the nearest tick with the same
     * yaw and pitch, bit for bit. If the look turned at least {@link ScaffoldChecks#RETURN_YAW_MIN} degrees in yaw and
     * {@link ScaffoldChecks#RETURN_PITCH_MIN} in pitch away from it in between and a START or FINISH came in between
     * (up to the return's own tick), the client went back to exactly the look it left: silent rotations that face the
     * block only for the dig and hand the camera's own look back (ScaffoldI's rule, for digs). A return a hand with this
     * mouse step makes now and then counts only with another one ({@link MouseStep#returnWeight}).
     * O({@link #RETURN_WINDOW}) on a tick that changed the look while a dig lies in the window, no allocation.
     */
    private void judgeReturn(PlayerContext player, boolean dug) {
        long now = ++tick;
        int slot = (int) (now & (RING - 1));
        ringYaw[slot] = player.self().yaw();
        ringPitch[slot] = player.self().pitch();
        boolean blind = player.rotationForcedThisTick() || player.cameraAwayThisTick() || player.selfPossiblyRiding()
                || !player.self().hasLook();
        ringBlind[slot] = blind;
        ringDig[slot] = dug && !blind;
        int prev = (int) ((now - 1) & (RING - 1));
        if (!blind) {
            mouse.sample(now, ringYaw[prev], ringPitch[prev], now >= 2 && !ringBlind[prev], ringYaw[slot],
                    ringPitch[slot]);
        }
        if (ringDig[slot]) {
            lastDigTick = now;
        }
        long expired = now - RETURN_WINDOW;
        if (expired >= 1) {
            // The look before a dig there would now lie beyond the window: no return covers it any more (the dig's
            // own look already passed or failed the ray test).
            ringDig[(int) (expired & (RING - 1))] = false;
        }
        if (now < 2 || blind || now - lastDigTick >= RETURN_WINDOW) {
            return;
        }
        float yaw = ringYaw[slot];
        float pitch = ringPitch[slot];
        if (ringYaw[prev] == yaw && ringPitch[prev] == pitch) {
            return;
        }
        boolean digged = ringDig[slot];
        long home = -1L;
        long first = Math.max(1L, now - RETURN_WINDOW);
        for (long j = now - 1; j >= first; j--) {
            int q = (int) (j & (RING - 1));
            if (ringBlind[q]) {
                return;
            }
            if (ringYaw[q] == yaw && ringPitch[q] == pitch) {
                home = j;
                break;
            }
            digged |= ringDig[q];
        }
        if (home < 0L || !digged) {
            return;
        }
        double devYaw = 0.0D;
        double devPitch = 0.0D;
        for (long j = home + 1; j < now; j++) {
            int q = (int) (j & (RING - 1));
            double dy = (double) ringYaw[q] - yaw;
            if (dy >= 180.0D || dy < -180.0D) {
                dy -= 360.0D * Math.floor((dy + 180.0D) / 360.0D);
            }
            devYaw = Math.max(devYaw, Math.abs(dy));
            devPitch = Math.max(devPitch, Math.abs(ringPitch[q] - pitch));
        }
        CheckSettings s = config.get().get(CheckType.INTERACT_D);
        if (devYaw < ScaffoldChecks.RETURN_YAW_MIN + s.margin || devPitch < ScaffoldChecks.RETURN_PITCH_MIN + s.margin) {
            return;
        }
        int covered = 0;
        for (long k = home + 1; k <= now; k++) {
            int c = (int) (k & (RING - 1));
            covered += ringDig[c] ? 1 : 0;
            ringDig[c] = false;
        }
        if (!s.enabled) {
            return;
        }
        double chance = mouse.returnChance(devYaw, devPitch);
        double weight = mouse.returnWeight(now, chance);
        if (weight == 0.0D) {
            return; // a coarse mouse comes back like this now and then: evidence only with another one
        }
        returnsFailed += covered;
        lookCheck.failWeighted(player, s, sink, weight, 0.0D, String.format("turned %.1f/%.1f deg (yaw/pitch) away for "
                + "%d dig(s) and came back to the exact look of %d ticks before (yaw %.4f, pitch %.4f, mouse step at most "
                + "%.3f, chance %.5f)", devYaw, devPitch, covered, now - home, yaw, pitch, mouse.bound(), chance));
    }

    /** InteractB. */
    private void judgeCover(PlayerContext player, int i, CheckSettings s, boolean dig) {
        int outcome = coverOutcome[i];
        if (!s.enabled || outcome == PlayerCovers.SKIP || outcome == PlayerCovers.EYE_INSIDE) {
            return;
        }
        playerJudged++;
        if (outcome == PlayerCovers.PASS) {
            playerCheck.pass(s);
            return;
        }
        fail(player, i, playerCheck, s, coverPose[i], 1.0D, String.format(
                "%s %d,%d,%d through %s #%d: every line of sight enters that %s box first",
                dig ? "dug" : "clicked", blockX[i], blockY[i], blockZ[i], coverCrystal[i] ? "end crystal" : "player",
                outcome, coverCrystal[i] ? "crystal's" : "player's"));
    }

    /**
     * InteractC: the dug block lies beyond the block reach: the nearest entry of a candidate look ray when the look is
     * the client's own and a ray enters, else the block's nearest point from both eye heights.
     */
    private void judgeReach(PlayerContext player, int i, CheckSettings s, boolean lookKnown) {
        ownEyes(i);
        double distance = lookKnown ? entry(i) : Intersections.MISS;
        if (distance == Intersections.MISS) {
            // No candidate look enters the block (InteractD judges that) or the look is the server's: the nearest point.
            distance = nearest(i);
        }
        double excess = distance - reach[i] - NUMERIC_SLACK - s.margin;
        if (!s.enabled) {
            return;
        }
        if (excess <= 0.0D) {
            reachCheck.pass(s);
            return;
        }
        int pose = SwimPose.OWN;
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && pose == SwimPose.OWN; p++) {
            // Along its own look, if the look is known: InteractD's eye must be the same one.
            if (lowerEye(i, p) && (lookKnown ? entry(i) : nearest(i)) <= reach[i] + NUMERIC_SLACK + s.margin) {
                pose = p;
            }
        }
        fail(player, i, reachCheck, s, pose, excess, String.format("dug %d,%d,%d from %.2f blocks (reach %.1f)",
                blockX[i], blockY[i], blockZ[i], distance, reach[i]));
    }

    /** The block's nearest point from the eyes looked from. */
    private double nearest(int i) {
        double distance = Intersections.MISS;
        for (int e = eyeFrom; e < eyeTo; e++) {
            distance = Math.min(distance, Intersections.pointDistance(eyeX[i], eyeBaseY[i] + heights[e], eyeZ[i], cell));
        }
        return distance - unreported(i);
    }

    /** How far dig {@code i}'s eye may be from the last sent position: 0, or 0.03 when the client left its move out. */
    private double unreported(int i) {
        return slack[i] - NUMERIC_SLACK;
    }

    /**
     * InteractC: the shortest distance at which a candidate look ray enters the dug block's cell (the client's pick
     * stops at the block reach, and every 1.8 block box lies in its cell), or {@link Intersections#MISS}. The cell is
     * grown by {@link #unreported}: from an eye that far off, the ray enters it no later than the client's own ray
     * entered the cell. Taking it off the distance instead is too little along a wall, where an eye 0.03 to the side
     * moves the entry by several times that.
     */
    private double entry(int i) {
        scratch.copyFrom(cell).expand(unreported(i));
        double best = Intersections.MISS;
        int formula = pick.lookFormula();
        for (int e = eyeFrom; e < eyeTo; e++) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    best = Math.min(best, Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y,
                            look.z, scratch));
                }
            }
        }
        return best;
    }

    /** InteractD: no candidate ray enters the dug block. */
    private void judgeLook(PlayerContext player, int i, CheckSettings s, float curYaw, float curPitch) {
        if (!s.enabled) {
            return;
        }
        scratch.copyFrom(cell).expand(slack[i] + s.margin);
        ownEyes(i);
        if (rays(i, false) == 0.0D) {
            lookCheck.pass(s);
            return;
        }
        double miss = rays(i, true);
        int pose = SwimPose.OWN;
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING && pose == SwimPose.OWN; p++) {
            if (lowerEye(i, p) && rays(i, false) == 0.0D) {
                pose = p;
            }
        }
        fail(player, i, lookCheck, s, pose, miss, String.format(
                "dug %d,%d,%d, the look missed the block by %.2f (yaw %.1f, pitch %.1f)",
                blockX[i], blockY[i], blockZ[i], miss, curYaw, curPitch));
    }

    /**
     * Over every eye height and candidate rotation: 0 if a ray enters {@link #scratch}; otherwise, with
     * {@code measure}, the smallest further expansion that lets one in (else {@link #MAX_EXPANSION}).
     */
    private double rays(int i, boolean measure) {
        double best = MAX_EXPANSION;
        Aabb grown = scratch;
        int formula = pick.lookFormula();
        for (int e = eyeFrom; e < eyeTo; e++) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                // Vanilla table, OptiFine Fast Math (up to 3.2E-3 rad off) and accurate sine, each exact.
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    if (!measure) {
                        if (Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, grown)
                                != Intersections.MISS) {
                            return 0.0D;
                        }
                    } else {
                        best = Math.min(best, Intersections.requiredExpansion(eyeX[i], ey, eyeZ[i], look.x,
                                look.y, look.z, grown, MAX_EXPANSION, 1.0e-3D, work));
                    }
                }
            }
        }
        return best;
    }

    // ---- 1.13+: what only the eye of a lower pose explains -----------------------------------------------------------

    /** Looks from the eyes of the poses the client's packets say. */
    private void ownEyes(int i) {
        heights = eyeHeights;
        eyeFrom = i * BlockPick.MAX_EYES;
        eyeTo = eyeFrom + eyeCount[i];
    }

    /** Looks from the eye of {@code pose} instead. False if the client has no such pose below those. */
    private boolean lowerEye(int i, int pose) {
        double height = lowers[i] ? pick.lowerEye(pose, maySwim[i]) : Double.NaN;
        if (!(height < eyeHeights[i * BlockPick.MAX_EYES])) {
            return false;
        }
        oneEye[0] = height;
        heights = oneEye;
        eyeFrom = 0;
        eyeTo = 1;
        return true;
    }

    /** InteractB: the first lower pose from whose eye interaction {@code i}'s target is not covered. At the arrival. */
    private int uncovered(PlayerContext player, int i) {
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (!lowerEye(i, p)) {
                continue;
            }
            double[] eye = eyes[i].clone();
            eye[1] = eyeBaseY[i] + oneEye[0] - unreported(i) - EYE_SLACK;
            if (covers.hiddenBehind(player, -1, eye, oneTarget, occluders, false) < 0) {
                return p;
            }
        }
        return SwimPose.OWN;
    }

    /**
     * A failed judgement of interaction {@code i}. With a {@code pose} whose eye passes it, the world is asked first
     * whether the client can have had it ({@link #drain}, at most a tick later).
     */
    private void fail(PlayerContext player, int i, SubCheck check, CheckSettings s, int pose, double magnitude,
                      String detail) {
        if (pose == SwimPose.OWN) {
            check.fail(player, s, sink, magnitude, detail);
            return;
        }
        PoseClicks clicks = poseClicks;
        if (clicks == null) {
            poseClicks = clicks = new PoseClicks();
        }
        int slot = clicks.add(eyeX[i], eyeBaseY[i], eyeZ[i], unreported(i), pick.poseNeeded(pose), maySwim[i], acked[i]);
        if (slot < 0) {
            return; // too many wait: neither a pass nor a failure
        }
        clicks.check[slot] = check.type.ordinal();
        clicks.miss[slot] = magnitude;
        clicks.detail[slot] = detail;
        clicks.ask(slot);
    }

    /** The judgements {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        PoseClicks clicks = poseClicks;
        for (int k = clicks.take(); k >= 0; k = clicks.take()) {
            SubCheck check = sub(TYPES[clicks.check[k]]);
            CheckSettings s = config.get().get(check.type);
            if (clicks.possible(k) || !s.enabled) {
                check.pass(s);
            } else {
                check.fail(player, s, sink, clicks.miss[k], clicks.detail[k] + ", with room to stand and no water around");
            }
            clicks.detail[k] = null;
        }
    }

    private static final CheckType[] TYPES = CheckType.values();

    // ---- InteractA by the client's own lines -------------------------------------------------------------------------

    /** Doubles per ray in {@link Query#rays}. */
    static final int RAY = 8;
    /** Cells a ray may cross before its target (reach 5 over a diagonal). */
    private static final int MAX_CELLS = 24;

    /**
     * A dig: every candidate look (InteractD's eye heights and rotations, all trig variants) that enters the
     * block's cell within the block reach, up to where it enters. The pick stops at the first block the ray enters, so
     * one of them must reach the block unblocked. Null if none reaches it (InteractC/D judge that). The eye may lie
     * up to the slack from the reported one, so a look counts when it enters the cell grown by the slack, and walls
     * are shrunk by it: the ray from the real eye is this one shifted by at most the slack.
     */
    private double[] lookRays(int i) {
        ownEyes(i);
        // Sized by the candidates seen so far: most digs have one eye and a few rotations, and a player who never digs
        // needs none (MAX_EYES x MAX_ROTATIONS would be 7 KB for every player).
        int most = eyeCount[i] * rotations * LookVector.TRIG_VARIANTS * RAY;
        if (rayScratch.length < most) {
            rayScratch = new double[most];
        }
        double[] out = rayScratch;
        int n = 0;
        reachCell.set(cell.minX - slack[i], cell.minY - slack[i], cell.minZ - slack[i], cell.maxX + slack[i],
                cell.maxY + slack[i], cell.maxZ + slack[i]);
        int formula = pick.lookFormula();
        for (int e = eyeFrom; e < eyeTo; e++) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    double d = Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z,
                            reachCell);
                    if (d == Intersections.MISS || d > reach[i] + slack[i]) {
                        continue;
                    }
                    n = ray(out, n, eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, d, slack[i]);
                }
            }
        }
        return n == 0 ? null : java.util.Arrays.copyOf(out, n);
    }

    private static int ray(double[] out, int n, double ox, double oy, double oz, double dx, double dy, double dz,
                           double distance, double shrink) {
        out[n] = ox;
        out[n + 1] = oy;
        out[n + 2] = oz;
        out[n + 3] = dx;
        out[n + 4] = dy;
        out[n + 5] = dz;
        out[n + 6] = distance;
        out[n + 7] = shrink;
        return n + RAY;
    }

    /** Main thread: true if every ray of {@code q} enters a full block (shrunk) before its target. */
    private boolean raysBlocked(Query q, BlockView view) {
        double[] r = q.rays;
        if (r == null) {
            return false;
        }
        for (int k = 0; k < r.length; k += RAY) {
            if (!rayBlocked(q, view, r[k], r[k + 1], r[k + 2], r[k + 3], r[k + 4], r[k + 5], r[k + 6], r[k + 7])) {
                return false;
            }
        }
        return true;
    }

    /** Walks the cells along one ray (Amanatides-Woo) up to {@code distance}. */
    private boolean rayBlocked(Query q, BlockView view, double ox, double oy, double oz, double dx, double dy,
                               double dz, double distance, double shrink) {
        int x = (int) Math.floor(ox);
        int y = (int) Math.floor(oy);
        int z = (int) Math.floor(oz);
        int sx = dx > 0 ? 1 : dx < 0 ? -1 : 0;
        int sy = dy > 0 ? 1 : dy < 0 ? -1 : 0;
        int sz = dz > 0 ? 1 : dz < 0 ? -1 : 0;
        double tdx = sx == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dx);
        double tdy = sy == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dy);
        double tdz = sz == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0D / dz);
        double tx = sx == 0 ? Double.POSITIVE_INFINITY : ((sx > 0 ? x + 1 - ox : ox - x) * tdx);
        double ty = sy == 0 ? Double.POSITIVE_INFINITY : ((sy > 0 ? y + 1 - oy : oy - y) * tdy);
        double tz = sz == 0 ? Double.POSITIVE_INFINITY : ((sz > 0 ? z + 1 - oz : oz - z) * tdz);
        double t = 0.0D;
        for (int c = 0; c < MAX_CELLS && t < distance; c++) {
            if (view.solid(x, y, z, q.ackedSequence)) {
                wall.set(x + shrink, y + shrink, z + shrink, x + 1 - shrink, y + 1 - shrink, z + 1 - shrink);
                double enter = Intersections.rayEntryDistance(ox, oy, oz, dx, dy, dz, wall);
                if (enter != Intersections.MISS && enter < distance - 1.0e-9D) {
                    q.wallX = x;
                    q.wallY = y;
                    q.wallZ = z;
                    return true;
                }
            }
            if (tx <= ty && tx <= tz) {
                t = tx;
                tx += tdx;
                x += sx;
            } else if (ty <= tz) {
                t = ty;
                ty += tdy;
                y += sy;
            } else {
                t = tz;
                tz += tdz;
                z += sz;
            }
        }
        return false;
    }

    // ---- main thread ------------------------------------------------------------------------------------------------

    /**
     * InteractA: judges every captured interaction at least {@link #SETTLE_NANOS} old, as {@link WallChecks#drain}
     * (same marks, same teleport grace). Call from the thread that may read {@code blocks}, once per server tick.
     */
    public void drain(BlockView blocks, long now, long serverTeleportNanos, long mark, long markDone) {
        PoseClicks clicks = poseClicks;
        if (clicks != null && clicks.waiting()) {
            clicks.answer((x, y, z, swims, off, acked) -> LowPose.lowest(blocks, x, y, z, swims, off, acked));
        }
        CheckSettings s = config.get().get(CheckType.INTERACT_A);
        for (Iterator<Query> it = proven.iterator(); it.hasNext(); ) {
            Query q = it.next();
            if (q.mark == 0) {
                q.mark = mark;
            }
            if (!s.enabled || near(q.nanos, serverTeleportNanos) || near(q.nanos, lastForcedNanos)
                    || now - q.nanos >= GRACE_NANOS) {
                it.remove();
                continue;
            }
            if (markDone >= q.mark) {
                it.remove();
                confirm(s, q, blocks);
            }
        }
        Query q;
        while ((q = queue.peek()) != null && now - q.nanos >= SETTLE_NANOS) {
            queue.poll();
            queued.decrementAndGet();
            if (!s.enabled || near(q.nanos, serverTeleportNanos) || near(q.nanos, lastForcedNanos)) {
                continue;
            }
            BlockView view = view(blocks, q);
            q.proof = sight.hiddenByBlocks(q.eye, q.target, view, q.ackedSequence);
            if (q.proof == null && !raysBlocked(q, view) || seenLower(q, blocks, view)) {
                wallJudged++;
                wallCheck.pass(s);
            } else if (proven.size() < MAX_QUEUED) {
                proven.add(q);
            }
        }
    }

    /**
     * True if the client can have had a lower pose there and sees the target from its eye. {@code q} goes on with that eye,
     * and without its look rays, which are the upright eyes'.
     */
    private boolean seenLower(Query q, BlockView blocks, BlockView view) {
        double bottom = q.lyingEye;
        if (!(bottom < q.eye[1])) {
            return false;
        }
        int pose = LowPose.lowest(blocks, (q.eye[0] + q.eye[3]) * 0.5D, q.feetY, (q.eye[2] + q.eye[5]) * 0.5D, q.maySwim,
                q.slack, q.ackedSequence);
        if (pose == SwimPose.OWN) {
            return false;
        }
        if (pose == SwimPose.CROUCHED && q.crouchedEye == q.crouchedEye) {
            bottom = q.crouchedEye;
        }
        if (!(bottom < q.eye[1])) {
            return false;
        }
        q.eye = q.eye.clone();
        q.eye[1] = bottom;
        q.rays = null;
        q.proof = sight.hiddenByBlocks(q.eye, q.target, view, q.ackedSequence);
        return q.proof == null;
    }

    private BlockView view(BlockView blocks, Query q) {
        without.view = cache.reset(blocks);
        without.x = q.x;
        without.y = q.y;
        without.z = q.z;
        return without;
    }

    private void confirm(CheckSettings s, Query q, BlockView blocks) {
        wallJudged++;
        BlockView view = view(blocks, q);
        if (seenLower(q, blocks, view)) {
            wallCheck.pass(s);
            return;
        }
        if (q.proof != null && LineOfSight.holds(q.eye, q.proof, view, q.ackedSequence)) {
            wallCheck.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "%s %d,%d,%d through a solid wall: every line of sight crosses the full blocks at %s",
                    q.dig ? "dug" : "clicked", q.x, q.y, q.z, q.proof.describe()));
            return;
        }
        if (raysBlocked(q, view)) {
            wallCheck.fail(q.player, q.name, q.pingNanos, s, sink, 1.0D, String.format(
                    "dug %d,%d,%d through a solid wall: every look that reaches it crosses the full block at %d,%d,%d "
                    + "first", q.x, q.y, q.z, q.wallX, q.wallY, q.wallZ));
            return;
        }
        wallCheck.pass(s);
    }

    /** True if interactions wait for {@link #drain}. Main thread only. */
    public boolean hasQueued() {
        PoseClicks clicks = poseClicks;
        return queued.get() > 0 || !proven.isEmpty() || clicks != null && clicks.waiting();
    }

    /** Drops interactions not judged yet (world change, quit). Main thread only. */
    public void clear() {
        while (queue.poll() != null) {
            queued.decrementAndGet();
        }
        proven.clear();
        PoseClicks clicks = poseClicks;
        if (clicks != null) {
            clicks.answer(null);
        }
    }

    private static boolean near(long nanos, long event) {
        return event != NEVER && nanos - event < GRACE_NANOS;
    }

    // ---- results ----------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type.family().equals("Interact");
    }

    private SubCheck sub(CheckType type) {
        switch (type) {
            case INTERACT_A:
                return wallCheck;
            case INTERACT_B:
                return playerCheck;
            case INTERACT_C:
                return reachCheck;
            case INTERACT_D:
                return lookCheck;
            case INTERACT_E:
                return faceCheck;
            default:
                throw new IllegalArgumentException(type.id() + " is not an Interact check");
        }
    }

    public double buffer(CheckType type) {
        return sub(type).buffer();
    }

    public int violations(CheckType type) {
        return sub(type).violations();
    }

    public long failures(CheckType type) {
        return sub(type).failures();
    }

    /** InteractA: interactions judged against the blocks (main thread). */
    public long wallJudged() {
        return wallJudged;
    }

    /** InteractB: interactions with another player that might have stood in the way. */
    public long playerJudged() {
        return playerJudged;
    }

    /** InteractD: digs a bit-exact return to the look before them failed (silent rotations). */
    public long returnsFailed() {
        return returnsFailed;
    }

    /** InteractE: digs of full cubes whose face was judged (the eye outside the block). */
    public long facesJudged() {
        return facesJudged;
    }

    /** InteractC/D: digs judged. */
    public long digsJudged() {
        return digsJudged;
    }
}
