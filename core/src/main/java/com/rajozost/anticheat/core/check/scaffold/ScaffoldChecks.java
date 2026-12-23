package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.MouseStep;
import com.rajozost.anticheat.core.check.PoseClicks;
import com.rajozost.anticheat.core.check.SubCheck;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.movement.BlockShapes;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.SkipClock;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.SwimPose;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Supplier;

/**
 * ScaffoldA, ScaffoldB and ScaffoldC: block clicks ({@code C08} with a face) whose target the 1.8.9 client could not
 * have picked. See {@code docs/checks/scaffold.md}.
 *
 * <p>The client picks the clicked block once at the start of the tick ({@code Minecraft.runTick}, "pick":
 * {@code EntityRenderer.getMouseOver(1.0F)}): a ray from the eye at the end of the previous tick (the last reported
 * position, plus 1.62, 1.54 sneaking) along {@code getLook(1.0F)} ({@code rotationYawHead}, i.e. the yaw of the previous
 * tick, and the live pitch, which is sent at the end of this tick), up to the block reach (4.5, 5.0 in creative). The
 * {@code C08} carries the block, the face the ray entered and the hit point inside the block as three bytes
 * ({@code (int) (f * 16.0F)}), so the true hit point lies in a 1/16 cube.
 * <ul>
 *   <li><b>ScaffoldA</b>: the eye is behind the clicked face (on the inner side of its plane through the hit point).
 *       A ray cannot enter a face from behind. Rotation-free. Skipped while the eye may be inside the clicked block
 *       (tall grass, sugar cane at head height), where the ray starts inside it.</li>
 *   <li><b>ScaffoldB</b>: no ray from either eye height along any candidate rotation (yaw of the previous or this tick,
 *       pitch of this or the previous tick) passes through the hit point. Scaffold and place modules that click
 *       without turning, or turn a tick late. Skipped when the server set the rotation since the last tick, and
 *       while the eye may be inside the clicked block.</li>
 *   <li><b>ScaffoldC</b>: the hit point is farther from the eye than the block reach (BlockReach, far place).</li>
 *   <li><b>ScaffoldD</b>: around the click the look turned at least {@value #SNAP_MIN} degrees to a look held 1 to 3
 *       ticks and turned back as far the next tick (silent rotations that face the block only for the click).
 *       Judged 4 ticks after the click, when the return can be seen; skipped while the server sets the look.</li>
 *   <li><b>ScaffoldF</b>: the clicked block was air, a liquid or fire on the client's screen ({@link #clickedBlock},
 *       main thread): the ray never stops there (AirPlace, LiquidPlace, place packets built by hand).</li>
 *   <li><b>ScaffoldG</b>: two click ticks in a row (at most {@value #ANCHOR_GAP} ticks apart) turned the look by the
 *       same yaw and pitch change of {@value #TURN_MIN} degrees or more, to a ten-thousandth of a degree, and the turn
 *       spans enough mouse steps that a hand rarely repeats it (rotations computed to the block; supplements D and E,
 *       which see a turn and return or the same point).</li>
 *   <li><b>ScaffoldH</b>: the hit point is not on the face the click names, for a full cube or a slab-like box the
 *       client held ({@link #clickedBlock}, {@link #ownBlockClicked}, main thread): the pick's hit lies on the entered
 *       face, so its cursor byte along that face's axis is the face's sixteenth (0 or 16 on a cube). A and B build
 *       the face from the cursor and cannot see it.</li>
 *   <li><b>ScaffoldE</b>: a click hits the same point (to {@value #ANCHOR_EXACT} block) of the same face as the
 *       previous click although the previous look, cast from the new eye, misses its 1/16 cell by
 *       {@value #ANCHOR_SHIFT} or more, for the second time in a row (aim computed to a fixed point of the block:
 *       centre, corner, edge; one repeat is chance). Only clicks on the cube's face (cursor 0 or 16 along its axis):
 *       a smaller shape's face lies elsewhere.</li>
 *   <li><b>ScaffoldI</b>: the look came back bit for bit to a look it had at most {@value #RETURN_WINDOW} ticks
 *       before, after turning at least {@value #RETURN_YAW_MIN} degrees in yaw and {@value #RETURN_PITCH_MIN} in pitch
 *       away for a block click (silent rotations that hand the camera's own look back; D sees only 1-tick turns).</li>
 * </ul>
 * Slack: 0.03 when the last flying packet omitted the position, plus 0.01 for float rounding and non-vanilla trig.
 * Judged in the flying packet that ends the click's tick (its rotation is needed); nothing is judged while the
 * player may ride or look through another entity. O(1) per click (at most 72 ray tests: 2 eyes, 3 yaws, 3 pitches,
 * 4 trig variants; a second, measuring pass only on a ScaffoldB failure), no allocation until a report; at most
 * {@value #MAX_PENDING} clicks per tick are kept.
 */
public final class ScaffoldChecks implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    static final int MAX_PENDING = 8;
    public static final double SURVIVAL_REACH = 4.5D;
    public static final double CREATIVE_REACH = 5.0D;
    /** Float rounding of the eye and hit point (every trig variant is tried exactly, see {@link #rays}). */
    static final double NUMERIC_SLACK = 0.01D;
    private static final double CUBE = 1.0D / 16.0D;
    private static final double MAX_EXPANSION = 3.0D;
    private static final double[] FULL_WEIGHT_AT = {0.5D, 0.5D, 1.0D, 1.0D, 1.0D, 1.0D, 1.0D, 1.0D, 1.0D};
    private static final CheckType[] TYPES = {CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C,
            CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_F, CheckType.SCAFFOLD_G,
            CheckType.SCAFFOLD_H, CheckType.SCAFFOLD_I};
    private static final int D = 3;
    private static final int E = 4;
    private static final int F = 5;
    private static final int G = 6;
    private static final int H = 7;
    private static final int I = 8;
    /** ScaffoldH: a failure weighs this much (exact: the second within the decay is confirmed). */
    static final double H_WEIGHT = 2.0D;
    /** Farmland: a full cell for collision, but its pick box is 15/16 high. */
    private static final int FARMLAND = 60;
    /** ScaffoldG: smallest turn (degrees, yaw or pitch) of a click tick that is compared; {@code margin} adds to it. */
    public static final double TURN_MIN = 2.0D;
    /** ScaffoldG: two turns are the same within this (degrees), plus the float spacing at the yaw's size. */
    static final double TURN_EPSILON = 1.0e-4D;
    /**
     * ScaffoldG: a repeated turn is evidence only if a hand repeats it by chance at most this often: per axis that
     * turned, about {@code 2 / steps} for a turn of that many mouse steps (a hand's turn per tick varies by some 15 %).
     */
    static final double TURN_CHANCE = 1.0D / 32.0D;
    /** ScaffoldF: a failure weighs this much (exact: the second within the decay is confirmed). */
    static final double F_WEIGHT = 2.0D;

    /** ScaffoldD: smallest turn (degrees) into and out of the held look; {@code margin} adds to it. */
    public static final double SNAP_MIN = 20.0D;
    /** ScaffoldD: the look held for the click may drift at most this share of the smaller snap. */
    static final double PLATEAU_SHARE = 0.25D;
    /** ScaffoldD: the look after the return lies within this share of the smaller snap from the look before. */
    static final double RETURN_SHARE = 0.35D;
    /** ScaffoldD: the held look lasts at most this many ticks. */
    static final int MAX_PLATEAU = 3;
    /** Ticks a click waits: the held look may end at t+2, then the return and one calm tick. */
    private static final int SNAP_WAIT = MAX_PLATEAU + 1;
    /** Ticks before the click that are read: the held look may start at t-3, after a turn and one calm tick. */
    private static final int SNAP_BACK = MAX_PLATEAU + 2;
    private static final int RING = 32;
    /** ScaffoldI: the excursion turned at least this far (yaw, degrees) from the look it returned to; margin adds. */
    public static final double RETURN_YAW_MIN = 30.0D;
    /** ScaffoldI: ... and at least this far in pitch (degrees); margin adds. */
    public static final double RETURN_PITCH_MIN = 10.0D;
    /** ScaffoldI: the look before the click lies at most this many ticks before the return (less than RING). */
    static final int RETURN_WINDOW = 30;
    /** ScaffoldE: the previous click's look from this eye misses this click's 1/16 cell by at least this (blocks). */
    public static final double ANCHOR_SHIFT = 3.0D / 16.0D;
    /** ScaffoldE: two hit points (block-relative, on the face) are the same point within this (blocks, per axis). */
    static final double ANCHOR_EXACT = 0.002D;
    /** ScaffoldE: clicks further apart than this (ticks) start a new chain. */
    static final int ANCHOR_GAP = 20;
    /** ScaffoldE: judged repeats in a row before a repeat is evidence (the third click on the same cell). */
    static final int ANCHOR_RUN = 2;

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final Aabb cube = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Vec3 look = new Vec3();
    /** The client's release: eye heights, look formula and pick rotations ({@link BlockPick}). */
    private final BlockPick pick = new BlockPick();
    private final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    private final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    private int rotations;
    /** 1.13+ clicks only a lower pose's eye explains, waiting for the main thread; made with the first one. */
    private volatile PoseClicks poseClicks;
    /** The eyes looked from: those of {@link #ownEyes}, or the one of {@link #lowerEye}. */
    private double[] heights = new double[0];
    private int eyeFrom;
    private int eyeTo;
    private final double[] oneEye = new double[1];
    /** The client may have been sprinting, so swimming; {@link #lowers}: the world tells which lower poses it can have had. */
    private final boolean[] maySwim = new boolean[MAX_PENDING];
    private final boolean[] lowers = new boolean[MAX_PENDING];
    /** A click of this span was picked with the previous flying packet's look (1.11+): in a skipped tick. */
    private boolean pickedIdle;

    private int pendingFace = -1;
    private int pending;
    private final int[] blockX = new int[MAX_PENDING];
    private final int[] blockY = new int[MAX_PENDING];
    private final int[] blockZ = new int[MAX_PENDING];
    private final int[] faces = new int[MAX_PENDING];
    private final int[] cursorX = new int[MAX_PENDING];
    private final int[] cursorY = new int[MAX_PENDING];
    private final int[] cursorZ = new int[MAX_PENDING];
    private final double[] eyeX = new double[MAX_PENDING];
    private final double[] eyeBaseY = new double[MAX_PENDING];
    private final double[] eyeZ = new double[MAX_PENDING];
    private final double[] eyeLow = new double[MAX_PENDING];
    private final double[] eyeHigh = new double[MAX_PENDING];
    /** The eye heights each click may have been picked from, lowest first ({@link BlockPick#eyes}). */
    private final double[] eyeHeights = new double[MAX_PENDING * BlockPick.MAX_EYES];
    private final int[] eyeCount = new int[MAX_PENDING];
    private final double[] slack = new double[MAX_PENDING];
    private final float[] prevYaw = new float[MAX_PENDING];
    private final float[] prevPitch = new float[MAX_PENDING];
    private final float[] tickYaw = new float[MAX_PENDING];
    private final float[] tickPitch = new float[MAX_PENDING];
    private final double[] reach = new double[MAX_PENDING];

    // ScaffoldD: the look of the last RING ticks and the clicks waiting for their return.
    private long tick;
    private final float[] ringYaw = new float[RING];
    private final float[] ringPitch = new float[RING];
    private final boolean[] ringBlind = new boolean[RING];
    /** The span before this tick's flying packet may hold ticks without one (a client that skips idle ticks). */
    private final boolean[] ringGap = new boolean[RING];
    /** The skipped ticks counted in {@link #maxTicks}, and those ScaffoldB's clicks were picked in. */
    private final SkipClock skips = new SkipClock();
    private final SkipClock pickSkips = new SkipClock();
    /** The most client ticks so far: one per flying packet plus the ticks each span may have skipped. */
    private long maxTicks;
    /** {@link #maxTicks} at each ring tick. */
    private final long[] ringMaxTicks = new long[RING];
    /** ScaffoldI: a block click in this tick that no return has covered yet. */
    private final boolean[] ringClick = new boolean[RING];
    /** ScaffoldI: the last tick with a block click (a return is looked for while it lies in the window). */
    private long lastClickTick = Long.MIN_VALUE / 2;
    private long returnsJudged;
    private final long[] snapTicks = new long[MAX_PENDING];
    private int snapCount;

    // ScaffoldE: the last click with a known look.
    private float hitYaw;
    private float hitPitch;
    private int hitTrig;
    private int hitEye;
    /** ScaffoldE: the hit point of the judged click on its face, block-relative (two tangent axes). */
    private double pointU;
    private double pointV;
    private double anchorU;
    private double anchorV;
    private int anchorTrig;
    private boolean anchorValid;
    /** Judged clicks in a row (aim moved) that landed on the previous click's cell. */
    private int anchorRun;
    private long anchorTick;
    private int anchorFace;
    private float anchorYaw;
    private float anchorPitch;

    private final SubCheck[] checks = SubCheck.of(TYPES);
    /** ScaffoldH: 1.14+ clicks whose pick may have started inside the clicked block (written here, read on main). */
    private static final int INSIDE_KEPT = 4;
    private final AtomicLongArray insideClicks = new AtomicLongArray(INSIDE_KEPT);
    private int insideNext;
    private long judged;
    private long snapsJudged;
    private long anchorsJudged;

    // ScaffoldG: the turn of the last click tick.
    private boolean turnValid;
    private boolean turnBig;
    private long turnTick;
    private float turnYaw;
    private float turnPitch;
    private long turnsJudged;
    /** ScaffoldG and I: the player's mouse step. */
    private final MouseStep mouse = new MouseStep();
    private volatile long clicksJudged;
    private volatile long facesJudged;

    public ScaffoldChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
        for (int k = 0; k < INSIDE_KEPT; k++) {
            insideClicks.set(k, Long.MIN_VALUE);
        }
    }

    /** A block position as one key ({@link #insideClicks}). */
    private static long blockKey(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) z & 0x3FFFFFFL) << 12 | (long) y & 0xFFFL;
    }

    /** ScaffoldH: a 1.14+ click on this block may have been picked from inside it ({@link BlockPick#insideHits}). */
    private boolean pickedInside(int x, int y, int z) {
        long key = blockKey(x, y, z);
        for (int k = 0; k < INSIDE_KEPT; k++) {
            if (insideClicks.get(k) == key) {
                return true;
            }
        }
        return false;
    }

    @Override
    public void onBlockPlace(PlayerContext player, int face, long nanos) {
        pendingFace = face;
    }

    @Override
    public void onPlaceTarget(PlayerContext player, int x, int y, int z, int cx, int cy, int cz) {
        int face = pendingFace;
        pendingFace = -1;
        SelfState self = player.self();
        if (face < 0 || face > 5 || pending == MAX_PENDING || !self.hasPosition() || !self.hasLook()
                || player.selfPossiblyRiding() || player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        // State at arrival: the eye of the previous tick and its rotation, before this tick's flying packet.
        int i = pending++;
        blockX[i] = x;
        blockY[i] = y;
        blockZ[i] = z;
        faces[i] = face;
        cursorX[i] = cx;
        cursorY[i] = cy;
        cursorZ[i] = cz;
        eyeX[i] = self.baseX();
        eyeBaseY[i] = self.baseY();
        eyeZ[i] = self.baseZ();
        pick.follow(player);
        // A 1.8 server's world tells whether the client can have swum or had no room for its pose (PoseClicks).
        lowers[i] = pick.modern() && player.modernSelf() == null;
        maySwim[i] = pick.maySwim(player);
        int eyes = lowers[i] ? pick.uprightEyes(player, eyeHeights, i * BlockPick.MAX_EYES)
                : pick.eyes(player, eyeHeights, i * BlockPick.MAX_EYES);
        eyeCount[i] = eyes;
        eyeLow[i] = eyeHeights[i * BlockPick.MAX_EYES];
        eyeHigh[i] = eyeHeights[i * BlockPick.MAX_EYES + eyes - 1];
        slack[i] = pick.positionSlack(self) + NUMERIC_SLACK;
        double lying = lowers[i] ? pick.lowerEye(SwimPose.LYING, maySwim[i]) : Double.NaN;
        if (pick.insideHits() && eyeInBlock(i, slack[i], lying < eyeLow[i] ? lying : eyeLow[i])) {
            // 1.14+: a pick that starts inside the block hits it there (VoxelShape.clip, "inside"), off every face.
            insideClicks.set(insideNext, blockKey(x, y, z));
            insideNext = (insideNext + 1) & (INSIDE_KEPT - 1);
        }
        prevYaw[i] = self.yaw();
        prevPitch[i] = self.pitch();
        tickYaw[i] = self.tickYaw();
        tickPitch[i] = self.tickPitch();
        reach[i] = player.gameMode().possibly(GameModeTracker.CREATIVE) ? CREATIVE_REACH : SURVIVAL_REACH;
        // ScaffoldD: the flying packet that ends this click's tick is tick + 1; one entry per tick.
        long clickTick = tick + 1;
        if (snapCount < MAX_PENDING && (snapCount == 0 || snapTicks[snapCount - 1] != clickTick)) {
            snapTicks[snapCount++] = clickTick;
        }
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        boolean skipping = player.skipsTicks();
        long now = ++tick;
        int slot = (int) (now & (RING - 1));
        ringYaw[slot] = player.self().yaw();
        ringPitch[slot] = player.self().pitch();
        // A client that skips idle ticks (1.9-1.21.1): the span may hold ticks without a packet, which did not turn.
        int gap = 0;
        int pickGap = 0;
        if (skipping) {
            gap = skips.most(player, nanos);
            skips.take(gap);
            skips.settle(player);
            pickGap = pickSkips.most(player, nanos);
        }
        ringGap[slot] = gap > 0;
        maxTicks += 1L + gap;
        ringMaxTicks[slot] = maxTicks;
        ringBlind[slot] = player.rotationForcedThisTick() || player.cameraAwayThisTick() || player.selfPossiblyRiding();
        if (ringBlind[slot]) {
            // Teleport, respawn, world change, camera or vehicle: E and G never chain a click across it, clicked or not.
            anchorValid = false;
            anchorRun = 0;
            turnValid = false;
        } else {
            int prev = (int) ((now - 1) & (RING - 1));
            mouse.sample(now, ringYaw[prev], ringPitch[prev], now >= 2 && !ringBlind[prev], ringYaw[slot],
                    ringPitch[slot]);
        }
        if (poseClicks != null) {
            judgeAnswered(player);
        }
        if (snapCount > 0 && snapTicks[0] + SNAP_WAIT <= now) {
            judgeSnaps(player, now);
        }
        int n = pending;
        pending = 0;
        pendingFace = -1;
        judgeReturn(player, now, n > 0 && !ringBlind[slot]);
        if (n == 0 || player.cameraAwayThisTick()) {
            if (skipping) {
                pickSkips.settle(player);
            }
            return;
        }
        judgeTurn(player, now, n);
        boolean rotationKnown = !player.rotationForcedThisTick();
        float curYaw = player.self().yaw();
        float curPitch = player.self().pitch();
        CheckConfig c = config.get();
        pickedIdle = false;
        for (int i = 0; i < n; i++) {
            judged++;
            setCube(i);
            judgeFace(player, i, c.get(CheckType.SCAFFOLD_A));
            boolean looked = rotationKnown
                    && judgeRay(player, i, curYaw, curPitch, pickGap > 0, c.get(CheckType.SCAFFOLD_B));
            judgeReach(player, i, c.get(CheckType.SCAFFOLD_C));
            if (looked) {
                judgeAnchor(player, i, pickGap > 0, c.get(CheckType.SCAFFOLD_E));
            } else {
                anchorValid = false;
                anchorRun = 0;
            }
        }
        if (skipping) {
            if (pickedIdle) {
                pickSkips.take(1);
            }
            pickSkips.settle(player);
        }
    }

    /** {@link #cube}: the 1/16 cell the click's cursor names. */
    private void setCube(int i) {
        cube.set(blockX[i] + cursorX[i] * CUBE, blockY[i] + cursorY[i] * CUBE, blockZ[i] + cursorZ[i] * CUBE,
                blockX[i] + (cursorX[i] + 1) * CUBE, blockY[i] + (cursorY[i] + 1) * CUBE,
                blockZ[i] + (cursorZ[i] + 1) * CUBE);
    }

    // ---- ScaffoldD: turned to the block for the click only -------------------------------------------------------

    private void judgeSnaps(PlayerContext player, long now) {
        CheckSettings s = config.get().get(CheckType.SCAFFOLD_D);
        int kept = 0;
        for (int k = 0; k < snapCount; k++) {
            long t = snapTicks[k];
            if (t + SNAP_WAIT > now) {
                snapTicks[kept++] = t;
                continue;
            }
            // The window t-4 .. t+4 must still be in the ring and its looks the client's own.
            if (t - SNAP_BACK < 1 || now - (t - SNAP_BACK) >= RING) {
                continue;
            }
            boolean blind = false;
            for (long j = t - SNAP_BACK; j <= t + SNAP_WAIT && !blind; j++) {
                blind = ringBlind[(int) (j & (RING - 1))];
            }
            if (blind) {
                continue;
            }
            snapsJudged++;
            double snap = snap(t, SNAP_MIN + s.margin);
            if (snap == 0.0D || !s.enabled) {
                pass(D, s);
                continue;
            }
            fail(player, D, s, snap, 1.0D, String.format("turned %.0f deg to a block for the click and back the next "
                    + "tick (yaw %.1f, pitch %.1f)", snap, ringYaw[(int) (t & (RING - 1))],
                    ringPitch[(int) (t & (RING - 1))]));
        }
        snapCount = kept;
    }

    /**
     * The largest snap around the click of tick {@code t}: from a calm look, a turn of at least {@code min} in one tick
     * into a look held 1 to {@link #MAX_PLATEAU} ticks that holds the click's look (tick t-1 or t), then a turn of at
     * least {@code min} in one tick back to within {@link #RETURN_SHARE} of the look before, which stays calm. A human
     * turning to a block and back speeds up and slows down over several ticks. 0 if there is none.
     */
    private double snap(long t, double min) {
        double best = 0.0D;
        for (long s = t - MAX_PLATEAU; s <= t; s++) {
            for (long e = Math.max(s, t - 1); e <= Math.min(s + MAX_PLATEAU - 1, t + SNAP_WAIT - 2); e++) {
                double in = angle(s - 1, s);
                double out = angle(e, e + 1);
                double m = Math.min(in, out);
                if (m < min || m <= best) {
                    continue;
                }
                if (ringMaxTicks[(int) (e + 1 & (RING - 1))] - ringMaxTicks[(int) (s & (RING - 1))] > MAX_PLATEAU) {
                    continue; // ticks without a packet may have held the look longer than its packets show
                }
                double drift = m * PLATEAU_SHARE;
                boolean held = angle(s, e) <= drift && angle(s - 2, s - 1) <= drift && angle(e + 1, e + 2) <= drift;
                for (long j = s; j < e && held; j++) {
                    held = angle(j, j + 1) <= drift;
                }
                if (held && angle(s - 1, e + 1) <= m * RETURN_SHARE) {
                    best = m;
                }
            }
        }
        return best;
    }

    /** Angle in degrees between the looks of ticks {@code a} and {@code b} (yaw wrapped, then with pitch). */
    private double angle(long a, long b) {
        int i = (int) (a & (RING - 1));
        int j = (int) (b & (RING - 1));
        double dy = (ringYaw[j] - ringYaw[i]) % 360.0D;
        if (dy > 180.0D) {
            dy -= 360.0D;
        } else if (dy < -180.0D) {
            dy += 360.0D;
        }
        double dp = ringPitch[j] - ringPitch[i];
        return Math.sqrt(dy * dy + dp * dp);
    }

    // ---- ScaffoldI: the exact look back after the click ---------------------------------------------------------

    /**
     * At the first tick of a new look, looks back up to {@link #RETURN_WINDOW} ticks for the nearest tick with the
     * same yaw and pitch, bit for bit. If the look turned at least {@link #RETURN_YAW_MIN} degrees in yaw and
     * {@link #RETURN_PITCH_MIN} in pitch away from it in between, and a block click came in between (up to the
     * return's own tick, whose {@code C08} arrived before the flying packet that returned), the client went
     * back to exactly the look it left: silent rotations that hand the camera's own look back after the click. A hand
     * that turns away and back moves the mouse by another count of steps in at least one axis (and a float sum of
     * the steps there and back is not always the start again). A return a hand with this
     * mouse step makes now and then counts only with another one ({@link MouseStep#returnWeight}). A click no return
     * covered within the window passes.
     * O({@value #RETURN_WINDOW}) on a tick that changed the look while a click lies in the window, no allocation.
     */
    private void judgeReturn(PlayerContext player, long now, boolean click) {
        int slot = (int) (now & (RING - 1));
        ringClick[slot] = click;
        if (click) {
            lastClickTick = now;
        }
        long expired = now - RETURN_WINDOW;
        if (expired >= 1 && ringClick[(int) (expired & (RING - 1))]) {
            // The look before this click would now lie beyond the window: no return covers it any more.
            ringClick[(int) (expired & (RING - 1))] = false;
            returnsJudged++;
            pass(I, config.get().get(CheckType.SCAFFOLD_I));
        }
        if (now < 2 || ringBlind[slot] || now - lastClickTick >= RETURN_WINDOW) {
            return;
        }
        float yaw = ringYaw[slot];
        float pitch = ringPitch[slot];
        int prev = (int) ((now - 1) & (RING - 1));
        if (ringYaw[prev] == yaw && ringPitch[prev] == pitch) {
            return;
        }
        // A click in this tick counts: its C08 came before the flying packet that returned (a module that places
        // after its turned flying packet).
        boolean clicked = click;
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
            clicked |= ringClick[q];
        }
        if (home < 0L || !clicked) {
            return;
        }
        // Rare from here on (an exact return over a click): how far the excursion turned.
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
        CheckSettings s = config.get().get(CheckType.SCAFFOLD_I);
        if (devYaw < RETURN_YAW_MIN + s.margin || devPitch < RETURN_PITCH_MIN + s.margin) {
            return;
        }
        int covered = 0;
        for (long k = home + 1; k <= now; k++) {
            int c = (int) (k & (RING - 1));
            covered += ringClick[c] ? 1 : 0;
            ringClick[c] = false;
        }
        returnsJudged += covered;
        if (!s.enabled) {
            return;
        }
        double chance = mouse.returnChance(devYaw, devPitch);
        double weight = mouse.returnWeight(now, chance);
        if (weight == 0.0D) {
            return; // a coarse mouse comes back like this now and then: evidence only with another one
        }
        fail(player, I, s, 0.0D, weight, String.format("turned %.1f/%.1f deg (yaw/pitch) away for %d block click(s) and "
                + "came back to the exact look of %d ticks before (yaw %.4f, pitch %.4f, mouse step at most %.3f, "
                + "chance %.5f)", devYaw, devPitch, covered, now - home, yaw, pitch, mouse.bound(), chance));
    }

    // ---- ScaffoldG: the same turn for every click ------------------------------------------------------------------

    /**
     * Compares the turn of this click tick (its look minus the previous tick's) with the last click tick's, when both
     * turned {@link #TURN_MIN} degrees or more and lie at most {@link #ANCHOR_GAP} ticks apart. The same yaw and pitch
     * change to a ten-thousandth of a degree is a rotation computed to the block each time, if a hand would repeat it
     * by chance at most {@link #TURN_CHANCE} of the time ({@link MouseStep#repeatChance}): a hand turns by whole
     * mouse steps, so a turn of few steps, or with one axis held still in both ticks, repeats often.
     */
    private void judgeTurn(PlayerContext player, long now, int clicks) {
        int cur = (int) (now & (RING - 1));
        int prev = (int) ((now - 1) & (RING - 1));
        if (now < 2 || ringBlind[cur] || ringBlind[prev] || ringGap[cur] && !turnedToClick(clicks)) {
            // A possible idle tick before this packet: the clicks may come from it, which did not turn.
            turnValid = false;
            return;
        }
        CheckSettings s = config.get().get(CheckType.SCAFFOLD_G);
        float dy = ringYaw[cur] - ringYaw[prev];
        float dp = ringPitch[cur] - ringPitch[prev];
        boolean big = Math.max(Math.abs(dy), Math.abs(dp)) >= TURN_MIN + s.margin;
        boolean chained = turnValid && turnBig && big && maxTicks - turnTick <= ANCHOR_GAP;
        float lastYaw = turnYaw;
        float lastPitch = turnPitch;
        turnValid = true;
        turnBig = big;
        turnTick = maxTicks;
        turnYaw = dy;
        turnPitch = dp;
        if (!chained) {
            return;
        }
        double eps = TURN_EPSILON + 2.0D * Math.ulp(Math.max(Math.abs(ringYaw[cur]), Math.abs(ringYaw[prev])));
        if (!s.enabled || Math.abs(dy - lastYaw) > eps || Math.abs(dp - lastPitch) > eps) {
            turnsJudged++;
            pass(G, s);
            return;
        }
        double step = mouse.bound();
        double chance = MouseStep.repeatChance(dy, step) * MouseStep.repeatChance(dp, step);
        if (chance > TURN_CHANCE) {
            return; // a hand repeats a turn of so few mouse steps often: no evidence either way
        }
        turnsJudged++;
        fail(player, G, s, 0.0D, 1.0D, String.format("turned %.4f/%.4f deg (yaw/pitch) for this block click, the same"
                + " as for the last one (mouse step at most %.3f)", dy, dp, step));
    }

    /** One of the span's clicks cannot have been picked with the look before the turn: it came in the turn's tick. */
    private boolean turnedToClick(int clicks) {
        rotations = 1;
        for (int i = 0; i < clicks; i++) {
            yaws[0] = prevYaw[i];
            pitches[0] = prevPitch[i];
            if (!eyeInBlock(i, slack[i], eyeLow[i])) {
                setCube(i);
                grown.copyFrom(cube).expand(slack[i]);
                ownEyes(i);
                if (rays(i, false) != 0.0D && lowerPose(i, slack[i]) == SwimPose.OWN) {
                    return true;
                }
            }
        }
        return false;
    }

    // ---- ScaffoldE: the same point of every new block -------------------------------------------------------------

    /**
     * Compares this click with the previous one on the same face: if the previous look, cast from this click's eye,
     * misses this click's 1/16 cell by {@link #ANCHOR_SHIFT} or more, the aim had to move to hit the point it hit. A
     * human lands on another point; aim computed to a fixed point of the block (centre, corner, edge) lands on the
     * same, to {@link #ANCHOR_EXACT} (the hit point of the candidate ray B found, on the face's plane). The cell alone
     * is not enough: a hand aiming at a face's centre (a cell corner) or held in a narrow band by the sneak edge and a
     * steep pitch lands on a few cells only.
     */
    private void judgeAnchor(PlayerContext player, int i, boolean idlePossible, CheckSettings s) {
        if (!onCubeFace(i) || !eyeKnown(i) || !hitPoint(i) || idlePossible && pickedInSkippedTick(i, s)) {
            // A smaller shape (ladder, slab, chest, ...): its face is not the cube's plane cellMiss measures on. Or the
            // eye height or the hit point is not certain.
            anchorValid = false;
            anchorRun = 0;
            return;
        }
        boolean chained = anchorValid && anchorFace == faces[i] && maxTicks - anchorTick <= ANCHOR_GAP;
        float lastYaw = anchorYaw;
        float lastPitch = anchorPitch;
        int lastTrig = anchorTrig;
        boolean same = Math.abs(pointU - anchorU) <= ANCHOR_EXACT && Math.abs(pointV - anchorV) <= ANCHOR_EXACT;
        anchorU = pointU;
        anchorV = pointV;
        anchorTrig = hitTrig;
        anchorValid = true;
        anchorTick = maxTicks;
        anchorFace = faces[i];
        anchorYaw = hitYaw;
        anchorPitch = hitPitch;
        if (!chained || !s.enabled) {
            anchorRun = 0;
            return;
        }
        double shift = cellMiss(i, lastYaw, lastPitch, lastTrig) - slack[i] - s.margin;
        if (shift < ANCHOR_SHIFT) {
            if (!same) {
                anchorRun = 0;
            }
            return; // the old look still lands in or next to this cell: no aim was needed
        }
        anchorsJudged++;
        if (!same) {
            anchorRun = 0;
            pass(E, s);
            return;
        }
        if (++anchorRun < ANCHOR_RUN) {
            return; // one repeat of a point after moving the aim is chance
        }
        fail(player, E, s, shift, 1.0D, String.format("hit point %.3f,%.3f of %s face again at %d,%d,%d (%d clicks in a "
                + "row); the last look lands %.2f away from here", pointU, pointV, faceName(faces[i]), blockX[i],
                blockY[i], blockZ[i], anchorRun + 1, shift + slack[i] + s.margin));
    }

    /**
     * ScaffoldB's ray only grazes the cell's cube beside the face and lands outside the cell, so it is not the look that
     * clicked: another one did, in a tick the client skipped.
     */
    private boolean pickedInSkippedTick(int i, CheckSettings s) {
        if (cellMiss(i, hitYaw, hitPitch, hitTrig) <= CUBE * 0.5D + slack[i] + s.margin) {
            return false;
        }
        pickedIdle = true;
        return true;
    }

    /**
     * The eye height of the ray ScaffoldB found is the only one the client's packets allow, or the upright one of a
     * sprinting 1.13+ client. A swimmer's or a crawling client's own ray (eye at 0.4) meets the face elsewhere, so its
     * points computed from the upright eye repeat no more than chance.
     */
    private boolean eyeKnown(int i) {
        return eyeCount[i] == 1
                || eyeCount[i] == 2 && hitEye == 1 && eyeLow[i] == BlockPick.SWIM_EYE_HEIGHT;
    }

    /**
     * The click's cursor lies on the block cube's face it names ({@code (int) (f * 16)} along the face's axis is 0 for
     * down, north and west, 16 for up, south and east), as for every full block.
     */
    private boolean onCubeFace(int i) {
        int face = faces[i];
        int along = face >> 1 == 0 ? cursorY[i] : face >> 1 == 1 ? cursorZ[i] : cursorX[i];
        return along == ((face & 1) == 0 ? 0 : 16);
    }

    /**
     * How far (largest tangent offset, blocks) the ray from this click's eye along {@code (yaw, pitch)} meets the
     * clicked face's plane from the centre of this click's 1/16 cell; {@link #MAX_EXPANSION} if it never meets it.
     */
    private double cellMiss(int i, float yaw, float pitch, int trig) {
        LookVector.variant(pick.lookFormula(), trig, yaw, pitch, look);
        double ex = eyeX[i];
        double ey = eyeBaseY[i] + eyeHeights[i * BlockPick.MAX_EYES + hitEye];
        double ez = eyeZ[i];
        int axis = faces[i] >> 1; // 0: y, 1: z, 2: x
        double plane;
        double origin;
        double dir;
        switch (axis) {
            case 0:
                plane = blockY[i] + (faces[i] == 1 ? 1 : 0);
                origin = ey;
                dir = look.y;
                break;
            case 1:
                plane = blockZ[i] + (faces[i] == 3 ? 1 : 0);
                origin = ez;
                dir = look.z;
                break;
            default:
                plane = blockX[i] + (faces[i] == 5 ? 1 : 0);
                origin = ex;
                dir = look.x;
                break;
        }
        if (Math.abs(dir) < 1.0e-9D) {
            return MAX_EXPANSION;
        }
        double k = (plane - origin) / dir;
        if (k <= 0.0D) {
            return MAX_EXPANSION;
        }
        double miss = 0.0D;
        if (axis != 2) {
            miss = Math.max(miss, Math.abs(ex + look.x * k - (blockX[i] + (cursorX[i] + 0.5D) * CUBE)));
        }
        if (axis != 0) {
            miss = Math.max(miss, Math.abs(ey + look.y * k - (blockY[i] + (cursorY[i] + 0.5D) * CUBE)));
        }
        if (axis != 1) {
            miss = Math.max(miss, Math.abs(ez + look.z * k - (blockZ[i] + (cursorZ[i] + 0.5D) * CUBE)));
        }
        return Math.min(miss, MAX_EXPANSION);
    }

    /**
     * ScaffoldE: the hit point of the candidate ray ScaffoldB found ({@link #hitYaw}, {@link #hitPitch}, its trig
     * variant and eye) on the clicked cube face's plane, block-relative, into {@link #pointU}/{@link #pointV} (the
     * face's tangent axes: x and z, x and y, z and y). False if the ray does not meet the plane ahead.
     */
    private boolean hitPoint(int i) {
        LookVector.variant(pick.lookFormula(), hitTrig, hitYaw, hitPitch, look);
        double ex = eyeX[i];
        double ey = eyeBaseY[i] + eyeHeights[i * BlockPick.MAX_EYES + hitEye];
        double ez = eyeZ[i];
        int axis = faces[i] >> 1;
        double k;
        switch (axis) {
            case 0:
                k = Math.abs(look.y) < 1.0e-9D ? -1.0D : (blockY[i] + (faces[i] == 1 ? 1 : 0) - ey) / look.y;
                pointU = ex + look.x * k - blockX[i];
                pointV = ez + look.z * k - blockZ[i];
                break;
            case 1:
                k = Math.abs(look.z) < 1.0e-9D ? -1.0D : (blockZ[i] + (faces[i] == 3 ? 1 : 0) - ez) / look.z;
                pointU = ex + look.x * k - blockX[i];
                pointV = ey + look.y * k - blockY[i];
                break;
            default:
                k = Math.abs(look.x) < 1.0e-9D ? -1.0D : (blockX[i] + (faces[i] == 5 ? 1 : 0) - ex) / look.x;
                pointU = ez + look.z * k - blockZ[i];
                pointV = ey + look.y * k - blockY[i];
                break;
        }
        return k > 0.0D;
    }

    /** The eye ({@code low} to the highest one above the feet) may be inside the clicked block's cube, {@code sl} grown. */
    private boolean eyeInBlock(int i, double sl, double low) {
        return eyeX[i] > blockX[i] - sl && eyeX[i] < blockX[i] + 1 + sl
                && eyeZ[i] > blockZ[i] - sl && eyeZ[i] < blockZ[i] + 1 + sl
                && eyeBaseY[i] + eyeHigh[i] > blockY[i] - sl && eyeBaseY[i] + low < blockY[i] + 1 + sl;
    }

    /** ScaffoldA: how far the eye is behind the clicked face's plane, or 0. */
    private void judgeFace(PlayerContext player, int i, CheckSettings s) {
        double high = eyeBaseY[i] + eyeHigh[i];
        double sl = slack[i] + s.margin;
        if (eyeInBlock(i, sl, eyeLow[i])) {
            // The eye may be inside the clicked block: the ray then starts inside it and leaves through any face.
            pass(0, s);
            return;
        }
        double behind;
        switch (faces[i]) {
            case 0: // down: the ray comes from below
                behind = eyeBaseY[i] + eyeLow[i] - cube.maxY;
                break;
            case 1: // up
                behind = cube.minY - high;
                break;
            case 2: // north (-z)
                behind = eyeZ[i] - cube.maxZ;
                break;
            case 3: // south (+z)
                behind = cube.minZ - eyeZ[i];
                break;
            case 4: // west (-x)
                behind = eyeX[i] - cube.maxX;
                break;
            default: // east (+x)
                behind = cube.minX - eyeX[i];
                break;
        }
        behind -= sl;
        if (behind <= 0.0D || !s.enabled) {
            pass(0, s);
            return;
        }
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            double eye = lowerEye(i, p) ? oneEye[0] : Double.NaN;
            if (eyeInBlock(i, sl, eye) || faces[i] == 0 && eyeBaseY[i] + eye - cube.maxY <= sl) {
                ask(player, i, 0, p, behind);
                return;
            }
        }
        failFace(player, s, behind, faceName(faces[i]), blockX[i], blockY[i], blockZ[i], behind + sl);
    }

    private void failFace(PlayerContext player, CheckSettings s, double behind, String face, int x, int y, int z,
                          double by) {
        fail(player, 0, s, behind, weight(0, behind), String.format("clicked face %s of %d,%d,%d from %.2f behind it",
                face, x, y, z, by));
    }

    /** ScaffoldB: no candidate ray passes through the hit point. */
    private boolean judgeRay(PlayerContext player, int i, float curYaw, float curPitch, boolean idlePossible,
                             CheckSettings s) {
        if (eyeInBlock(i, slack[i] + s.margin, eyeLow[i])) {
            // Head inside the clicked block (suffocating, glitched into a wall): the pick starts inside it, where a
            // position off by the omitted-move radius moves the exit point along the face. Not judged.
            return false;
        }
        grown.copyFrom(cube).expand(slack[i] + s.margin);
        rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i],
                idlePossible, yaws, pitches);
        ownEyes(i);
        if (rays(i, false) == 0.0D) {
            // From 1.11 only a tick without a flying packet picks with the look before this packet's.
            // From 1.21.11 its yaw alone goes with every pick.
            pickedIdle |= idlePossible && !pick.headYaw()
                    && (hitPitch != curPitch || hitYaw != curYaw && !pick.itemPick());
            pass(1, s);
            return true;
        }
        if (!s.enabled) {
            pass(1, s);
        } else {
            double miss = rays(i, true);
            int pose = lowerPose(i, slack[i] + s.margin);
            if (pose != SwimPose.OWN) {
                ask(player, i, 1, pose, miss);
                return false;
            }
            fail(player, 1, s, miss, weight(1, miss), String.format("look missed the clicked point of %d,%d,%d by %.2f "
                    + "(yaw %.1f, pitch %.1f)", blockX[i], blockY[i], blockZ[i], miss, curYaw, curPitch));
        }
        return false;
    }

    // ---- ScaffoldA-C, 1.13+: clicks only the eye of a lower pose explains ---------------------------------------------

    /** Looks from the eyes of the poses the client's packets say. */
    private void ownEyes(int i) {
        heights = eyeHeights;
        eyeFrom = i * BlockPick.MAX_EYES;
        eyeTo = eyeFrom + eyeCount[i];
    }

    /** Looks from the eye of {@code pose} instead. False if the client has no such pose below those. */
    private boolean lowerEye(int i, int pose) {
        double height = lowers[i] ? pick.lowerEye(pose, maySwim[i]) : Double.NaN;
        if (!(height < eyeLow[i])) {
            return false;
        }
        oneEye[0] = height;
        heights = oneEye;
        eyeFrom = 0;
        eyeTo = 1;
        return true;
    }

    /**
     * The first lower pose from whose eye a candidate ray enters {@link #grown}, or whose eye may be inside the clicked
     * block, {@code sl} grown; {@link SwimPose#OWN} if there is none.
     */
    private int lowerPose(int i, double sl) {
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (lowerEye(i, p) && (eyeInBlock(i, sl, oneEye[0]) || rays(i, false) == 0.0D)) {
                return p;
            }
        }
        return SwimPose.OWN;
    }

    /**
     * Click {@code i} passes {@code check} (0-2: A, B, C) from the eye of {@code pose} and is {@code miss} off without: the
     * main thread looks whether the client can have had that pose. It passes if too many already wait.
     */
    private void ask(PlayerContext player, int i, int check, int pose, double miss) {
        PoseClicks clicks = poseClicks;
        if (clicks == null) {
            poseClicks = clicks = new PoseClicks();
        }
        int slot = clicks.add(eyeX[i], eyeBaseY[i], eyeZ[i], slack[i] - NUMERIC_SLACK, pick.poseNeeded(pose), maySwim[i],
                player.latency().ackedSequence());
        if (slot < 0) {
            pass(check, config.get().get(TYPES[check]));
            return;
        }
        clicks.check[slot] = check;
        clicks.miss[slot] = miss;
        clicks.blockX[slot] = blockX[i];
        clicks.blockY[slot] = blockY[i];
        clicks.blockZ[slot] = blockZ[i];
        clicks.face[slot] = faces[i];
        clicks.ask(slot);
    }

    /** Whether clicks wait for {@link #drain}. Any thread. */
    public boolean hasQueued() {
        PoseClicks clicks = poseClicks;
        return clicks != null && clicks.waiting();
    }

    /**
     * Main thread: whether the player can have had the lower pose at the clicks only its eye explains. They are judged on
     * its next tick, on its network thread.
     */
    public void drain(MotionView world) {
        PoseClicks clicks = poseClicks;
        if (clicks != null && clicks.waiting()) {
            clicks.answer(world::lowestPose);
        }
    }

    /** Judges the clicks {@link #drain} has answered, in order. */
    private void judgeAnswered(PlayerContext player) {
        PoseClicks clicks = poseClicks;
        for (int k = clicks.take(); k >= 0; k = clicks.take()) {
            int check = clicks.check[k];
            CheckSettings s = config.get().get(TYPES[check]);
            double miss = clicks.miss[k];
            if (clicks.possible(k) || !s.enabled) {
                pass(check, s);
            } else if (check == 0) {
                failFace(player, s, miss, faceName(clicks.face[k]), clicks.blockX[k], clicks.blockY[k], clicks.blockZ[k], miss);
            } else if (check == 1) {
                fail(player, 1, s, miss, weight(1, miss), String.format("look missed the clicked point of %d,%d,%d by "
                        + "%.2f, with room to stand and no water around", clicks.blockX[k], clicks.blockY[k],
                        clicks.blockZ[k], miss));
            } else {
                fail(player, 2, s, miss, weight(2, miss), String.format("clicked %d,%d,%d from %.2f blocks over the "
                        + "reach, with room to stand and no water around", clicks.blockX[k], clicks.blockY[k],
                        clicks.blockZ[k], miss));
            }
        }
    }

    /**
     * Over every eye height and candidate rotation: 0 if a ray enters {@link #grown}; otherwise, with {@code measure},
     * the smallest further expansion that lets one in (else {@link #MAX_EXPANSION}).
     */
    private double rays(int i, boolean measure) {
        double best = MAX_EXPANSION;
        int formula = pick.lookFormula();
        // The highest eye first: ScaffoldE goes on with the one found.
        for (int e = eyeTo - 1; e >= eyeFrom; e--) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                // Vanilla table, OptiFine Fast Math (up to 3.2E-3 rad off) and accurate sine, each exact.
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    if (!measure) {
                        if (Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, grown)
                                != Intersections.MISS) {
                            hitYaw = yaws[r];
                            hitPitch = pitches[r];
                            hitTrig = trig;
                            hitEye = e - eyeFrom;
                            return 0.0D;
                        }
                    } else {
                        best = Math.min(best, Intersections.requiredExpansion(eyeX[i], ey, eyeZ[i], look.x,
                                look.y, look.z, grown, MAX_EXPANSION, 1.0e-3D, scratch));
                    }
                }
            }
        }
        return best;
    }

    /** ScaffoldC: the hit point lies beyond the block reach from both eye heights. */
    private void judgeReach(PlayerContext player, int i, CheckSettings s) {
        double nearest = Double.POSITIVE_INFINITY;
        for (int e = eyeCount[i] - 1; e >= 0; e--) {
            nearest = Math.min(nearest, eyeDistance(i, eyeHeights[i * BlockPick.MAX_EYES + e]));
        }
        double excess = nearest - reach[i] - slack[i] - s.margin;
        if (excess <= 0.0D || !s.enabled) {
            pass(2, s);
            return;
        }
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (lowerEye(i, p) && eyeDistance(i, oneEye[0]) <= reach[i] + slack[i] + s.margin) {
                ask(player, i, 2, p, excess);
                return;
            }
        }
        fail(player, 2, s, excess, weight(2, excess), String.format("clicked %d,%d,%d from %.2f blocks (reach %.1f)", blockX[i],
                blockY[i], blockZ[i], nearest, reach[i]));
    }

    /** From an eye {@code height} above the feet of click {@code i} to the nearest point of its 1/16 cell. */
    private double eyeDistance(int i, double height) {
        return Intersections.pointDistance(eyeX[i], eyeBaseY[i] + height, eyeZ[i], cube);
    }

    private static String faceName(int face) {
        switch (face) {
            case 0:
                return "down";
            case 1:
                return "up";
            case 2:
                return "north";
            case 3:
                return "south";
            case 4:
                return "west";
            default:
                return "east";
        }
    }

    private void pass(int i, CheckSettings s) {
        checks[i].pass(s);
    }

    private static double weight(int i, double magnitude) {
        return 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT[i]);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, double weight, String detail) {
        checks[i].failWeighted(player, s, sink, weight, magnitude, detail);
    }

    // ---- ScaffoldF (main thread) -----------------------------------------------------------------------------------

    /**
     * True if the 1.8.9 look ray can never stop at a block with this id ({@code World.rayTraceBlocks} with
     * {@code stopOnLiquid} false: {@code canCollideCheck} is false for air, fire and every liquid).
     */
    public static boolean unpickable(int blockId) {
        return blockId == 0 || blockId == 8 || blockId == 9 || blockId == 10 || blockId == 11 || blockId == 51;
    }

    /**
     * {@link #unpickable(int)} for the client's release: from 1.16 fire has an outline ({@code BaseFireBlock}: a
     * 1/16 layer on the floor or the faces it burns on), so the pick stops at it ({@link Protocols#picksFire}). Air and
     * liquids are never picked ({@code ClipContext.Fluid.NONE}).
     */
    public static boolean unpickable(int blockId, int protocol) {
        return blockId == 51 ? !Protocols.picksFire(protocol) : unpickable(blockId);
    }

    /**
     * ScaffoldF, main thread: the client clicked ({@code C08} with a face) the block at {@code x, y, z}, which held
     * {@code state} ({@code id << 4 | data}) on its screen at the click for certain (the platform's {@code BlockSync}
     * decides that). A click on a block the look ray cannot pick (air, liquid, fire) is AirPlace/LiquidPlace or a
     * place module that builds its own packet. Only called from one thread; ScaffoldA-E run on the network thread with
     * their own state.
     */
    public void clickedBlock(PlayerContext player, int x, int y, int z, int state) {
        clickedBlock(player, x, y, z, state, -1);
    }

    /**
     * As {@link #clickedBlock(PlayerContext, int, int, int, int)}, with the click's face and cursor ({@code info}:
     * {@code face << 24 | cx << 16 | cy << 8 | cz}, -1 if not known) for ScaffoldH.
     */
    public void clickedBlock(PlayerContext player, int x, int y, int z, int state, int info) {
        CheckSettings s = config.get().get(CheckType.SCAFFOLD_F);
        if (player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            return;
        }
        judgeHit(player, x, y, z, state, info, true);
        clicksJudged++;
        if (!s.enabled) {
            return;
        }
        int id = state >>> 4;
        if (!unpickable(id, player.protocol())) {
            checks[F].pass(s);
            return;
        }
        fail(player, F, s, 0.0D, F_WEIGHT, "clicked " + (id == 0 ? "air" : id == 51 ? "fire" : id <= 9 ? "water"
                : "lava") + " at " + x + " " + y + " " + z + " (the look ray cannot stop there)");
    }

    /**
     * ScaffoldH, main thread: the client clicked ({@code info} as in {@link #clickedBlock(PlayerContext, int, int,
     * int, int, int)}) a block it placed itself, which held {@code state} on its screen or air (the platform's
     * {@code BlockSync} decides that). ScaffoldF does not judge it (the block is not settled); ScaffoldH holds for
     * both, since a block click on air is not possible.
     */
    public void ownBlockClicked(PlayerContext player, int x, int y, int z, int state, int info) {
        if (!player.gameMode().possibly(GameModeTracker.SPECTATOR)) {
            judgeHit(player, x, y, z, state, info, false);
        }
    }

    /** True if the 1.8.9 pick box ({@code Block} bounds) of the block is the whole cell in every state. */
    public static boolean pickFullCube(int blockId) {
        return BlockShapes.fullCube(blockId) && blockId != FARMLAND;
    }

    /**
     * The 1.8.9 pick box of a block whose box spans the whole cell in x and z and whose height the state fixes
     * ({@code setBlockBounds}, {@code setBlockBoundsBasedOnState} from the state alone): {@code bottom << 8 | top} in
     * sixteenths, or -1 for any other block. Full cubes ({@link #pickFullCube}) give 0..16. {@code own}: the client's
     * own fresh placement, whose data the client may still predict differently (snow layers, carpet stacking): only
     * full cubes and slabs, whose data is fixed at placement (a second slab changes the id).
     */
    static int slabBox(int state, boolean own) {
        int id = state >>> 4;
        int data = state & 15;
        if (pickFullCube(id)) {
            return 16;
        }
        switch (id) {
            case 44: case 126: case 182: // single slabs (BlockSlab: top half with data bit 8)
                return (data & 8) != 0 ? 8 << 8 | 16 : 8;
            default:
                break;
        }
        if (own) {
            return -1;
        }
        switch (id) {
            case 26: // bed, 0.5625
                return 9;
            case 60: // farmland, 0.9375
                return 15;
            case 78: // snow layer: layers / 8 with layers = data + 1
                return ((data & 7) + 1) * 2;
            case 116: // enchantment table, 0.75
                return 12;
            case 151: case 178: // daylight sensors, 0.375
                return 6;
            case 171: // carpet, 1/16
                return 1;
            default:
                return -1;
        }
    }

    /**
     * ScaffoldH: {@code Block.collisionRayTrace} returns the face the ray entered and a hit point on that face of the
     * block's box; {@code (int) ((float) (hit - block) * 16)} of a full cube's face is exactly 0 (down, north, west)
     * or 16 (up, south, east) along its axis, and 0-16 along the other two. The same holds for the boxes of
     * {@link #slabBox} (faces on whole sixteenths: down at the bottom, up at the top, the y byte of a side face between
     * them). Exact, no margin; other shapes are not judged.
     */
    private void judgeHit(PlayerContext player, int x, int y, int z, int state, int info, boolean settled) {
        int box = info < 0 ? -1 : slabBox(state, !settled);
        if (box < 0 || pickedInside(x, y, z)) {
            // 1.14+ from inside the block: the hit point is the eye (plus 0.001 of the ray), on no face.
            return;
        }
        int face = info >>> 24;
        if (face > 5) {
            return;
        }
        CheckSettings s = config.get().get(CheckType.SCAFFOLD_H);
        facesJudged++;
        if (!s.enabled) {
            return;
        }
        int cx = info >>> 16 & 0xFF;
        int cy = info >>> 8 & 0xFF;
        int cz = info & 0xFF;
        int bottom = box >>> 8;
        int top = box & 0xFF;
        int along = face < 2 ? cy : face < 4 ? cz : cx;
        int want = face == 0 ? bottom : face == 1 ? top : (face & 1) == 0 ? 0 : 16;
        if (along == want && cx <= 16 && cy >= bottom && cy <= top && cz <= 16) {
            checks[H].pass(s);
            return;
        }
        fail(player, H, s, 0.0D, H_WEIGHT, "clicked " + faceName(face) + " face of " + x + " " + y + " " + z
                + " at cursor " + cx + "," + cy + "," + cz + " sixteenths (the block's " + faceName(face)
                + " face lies at " + want + (top - bottom < 16 ? ", its box spans y " + bottom + "-" + top : "")
                + ")");
    }

    /** ScaffoldH: block clicks on a full cube or a slab-like box the client held, judged for their hit point. */
    public long facesJudged() {
        return facesJudged;
    }

    /** ScaffoldG: click ticks whose turn was compared with the last click tick's. */
    public long turnsJudged() {
        return turnsJudged;
    }

    /** ScaffoldF: block clicks whose block was certain on the client. */
    public long clicksJudged() {
        return clicksJudged;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    private static int index(CheckType type) {
        for (int i = 0; i < TYPES.length; i++) {
            if (TYPES[i] == type) {
                return i;
            }
        }
        throw new IllegalArgumentException(type.id() + " is not a Scaffold check");
    }

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.SCAFFOLD_A || type == CheckType.SCAFFOLD_B || type == CheckType.SCAFFOLD_C
                || type == CheckType.SCAFFOLD_D || type == CheckType.SCAFFOLD_E || type == CheckType.SCAFFOLD_F
                || type == CheckType.SCAFFOLD_G || type == CheckType.SCAFFOLD_H || type == CheckType.SCAFFOLD_I;
    }

    /** Block clicks judged. */
    public long judged() {
        return judged;
    }

    /** ScaffoldI: block clicks whose excursion was decided (an exact return covered them or the window passed). */
    public long returnsJudged() {
        return returnsJudged;
    }

    /** ScaffoldD: click ticks whose looks around them were judged. */
    public long snapsJudged() {
        return snapsJudged;
    }

    /** ScaffoldE: clicks whose aim had to move from the previous click's look to hit their cell. */
    public long anchorsJudged() {
        return anchorsJudged;
    }

    public double buffer(CheckType type) {
        return checks[index(type)].buffer();
    }

    public int violations(CheckType type) {
        return checks[index(type)].violations();
    }

    public long failures(CheckType type) {
        return checks[index(type)].failures();
    }
}
