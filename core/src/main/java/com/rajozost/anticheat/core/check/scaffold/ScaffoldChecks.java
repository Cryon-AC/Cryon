package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ClickFamily;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.LookReturns;
import com.rajozost.anticheat.core.check.PoseClicks;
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

import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.Supplier;

/**
 * ScaffoldA, ScaffoldB and ScaffoldC: block clicks ({@code C08} with a face) whose target the 1.8.9 client could not
 * have picked. See {@code docs/checks/scaffold.md}.
 */
public final class ScaffoldChecks extends ClickFamily
        implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    private static final double CUBE = 1.0D / 16.0D;
    private static final double[] FULL_WEIGHT_AT = {0.5D, 0.5D, 1.0D, 1.0D, 1.0D, 1.0D, 1.0D, 1.0D};
    private static final CheckType[] TYPES = {CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C,
            CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_F,
            CheckType.SCAFFOLD_H, CheckType.SCAFFOLD_I};
    private static final int D = 3;
    private static final int E = 4;
    private static final int F = 5;
    private static final int H = 6;
    private static final int I = 7;
    /** ScaffoldH: a failure weighs this much (exact: the second within the decay is confirmed). */
    static final double H_WEIGHT = 2.0D;
    /** Farmland: a full cell for collision, but its pick box is 15/16 high. */
    private static final int FARMLAND = 60;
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
    /** ScaffoldE: the previous click's look from this eye misses this click's 1/16 cell by at least this (blocks). */
    public static final double ANCHOR_SHIFT = 3.0D / 16.0D;
    /** ScaffoldE: two hit points (block-relative, on the face) are the same point within this (blocks, per axis). */
    static final double ANCHOR_EXACT = 0.002D;
    /** ScaffoldE: clicks further apart than this (ticks) start a new chain. */
    static final int ANCHOR_GAP = 20;
    /** ScaffoldE: judged repeats in a row before a repeat is evidence (the third click on the same cell). */
    static final int ANCHOR_RUN = 2;

    private final Aabb cube = new Aabb();
    private final Aabb grown = new Aabb();
    /** A click of this span was picked with the previous flying packet's look (1.11+): in a skipped tick. */
    private boolean pickedIdle;

    private int pendingFace = -1;
    private final int[] faces = new int[MAX_PENDING];
    private final int[] cursorX = new int[MAX_PENDING];
    private final int[] cursorY = new int[MAX_PENDING];
    private final int[] cursorZ = new int[MAX_PENDING];

    // ScaffoldD: the look of the last LookReturns.RING ticks and the clicks waiting for their return.
    private long tick;
    /** The looks of the last ticks (ScaffoldD, I) and the clicks in them (I). */
    private final LookReturns returns = new LookReturns();
    /** The skipped ticks counted in {@link #maxTicks}, and those ScaffoldB's clicks were picked in. */
    private final SkipClock skips = new SkipClock();
    private final SkipClock pickSkips = new SkipClock();
    /** The most client ticks so far: one per flying packet plus the ticks each span may have skipped. */
    private long maxTicks;
    /** {@link #maxTicks} at each ring tick. */
    private final long[] ringMaxTicks = new long[LookReturns.RING];
    private long returnsJudged;
    private final long[] snapTicks = new long[MAX_PENDING];
    private int snapCount;

    // ScaffoldE: the last click with a known look.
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

    /** ScaffoldH: 1.14+ clicks whose pick may have started inside the clicked block (written here, read on main). */
    private static final int INSIDE_KEPT = 4;
    private final AtomicLongArray insideClicks = new AtomicLongArray(INSIDE_KEPT);
    private int insideNext;
    private long judged;
    private long snapsJudged;
    private long anchorsJudged;

    private volatile long clicksJudged;
    private volatile long facesJudged;

    public ScaffoldChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        super(config, sink, TYPES);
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
        int i = keep(player, x, y, z, player.gameMode().possibly(GameModeTracker.CREATIVE));
        faces[i] = face;
        cursorX[i] = cx;
        cursorY[i] = cy;
        cursorZ[i] = cz;
        double lying = lowers[i] ? pick.lowerEye(SwimPose.LYING) : Double.NaN;
        if (pick.insideHits() && eyeInBlock(i, slack[i], lying < lowestEye(i) ? lying : lowestEye(i))) {
            // 1.14+: a pick that starts inside the block hits it there (VoxelShape.clip, "inside"), off every face.
            insideClicks.set(insideNext, blockKey(x, y, z));
            insideNext = (insideNext + 1) & (INSIDE_KEPT - 1);
        }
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
        int slot = (int) (now & (LookReturns.RING - 1));
        // A client that skips idle ticks (1.9-1.21.1): the span may hold ticks without a packet, which did not turn.
        int gap = 0;
        int pickGap = 0;
        if (skipping) {
            gap = skips.most(player, nanos);
            skips.take(gap);
            skips.settle(player);
            pickGap = pickSkips.most(player, nanos);
        }
        maxTicks += 1L + gap;
        ringMaxTicks[slot] = maxTicks;
        boolean blind = player.rotationForcedThisTick() || player.camera().cameraAwayThisTick()
                || player.selfPossiblyRiding();
        returns.add(now, player.self().yaw(), player.self().pitch(), blind);
        if (blind) {
            // Teleport, respawn, world change, camera or vehicle: E and G never chain a click across it, clicked or not.
            anchorValid = false;
            anchorRun = 0;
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
        judgeReturn(player, now, n > 0 && !blind);
        if (n == 0 || player.camera().cameraAwayThisTick()) {
            if (skipping) {
                pickSkips.settle(player);
            }
            return;
        }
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
        CheckSettings s = settings(CheckType.SCAFFOLD_D);
        int kept = 0;
        for (int k = 0; k < snapCount; k++) {
            long t = snapTicks[k];
            if (t + SNAP_WAIT > now) {
                snapTicks[kept++] = t;
                continue;
            }
            // The window t-4 .. t+4 must still be in the ring and its looks the client's own.
            if (t - SNAP_BACK < 1 || now - (t - SNAP_BACK) >= LookReturns.RING) {
                continue;
            }
            boolean blind = false;
            for (long j = t - SNAP_BACK; j <= t + SNAP_WAIT && !blind; j++) {
                blind = returns.blind(j);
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
                    + "tick (yaw %.1f, pitch %.1f)", snap, returns.yaw(t), returns.pitch(t)));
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
                if (ringMaxTicks[(int) (e + 1 & (LookReturns.RING - 1))] - ringMaxTicks[(int) (s & (LookReturns.RING - 1))] > MAX_PLATEAU) {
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
        double dy = (returns.yaw(b) - returns.yaw(a)) % 360.0D;
        if (dy > 180.0D) {
            dy -= 360.0D;
        } else if (dy < -180.0D) {
            dy += 360.0D;
        }
        double dp = returns.pitch(b) - returns.pitch(a);
        return Math.sqrt(dy * dy + dp * dp);
    }

    // ---- ScaffoldI: the exact look back after the click ---------------------------------------------------------

    /** A block click between a look and the exact way back to it ({@link LookReturns}). One no return covered passes. */
    private void judgeReturn(PlayerContext player, long now, boolean click) {
        CheckSettings s = settings(CheckType.SCAFFOLD_I);
        if (returns.click(now, click)) {
            returnsJudged++;
            pass(I, s);
        }
        int covered = returns.covered(now, s.margin);
        returnsJudged += covered;
        if (covered == 0 || !s.enabled) {
            return;
        }
        double weight = returns.weight(now);
        if (weight > 0.0D) {
            fail(player, I, s, 0.0D, weight, returns.describe(now, "block click(s)"));
        }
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
                || eyeCount[i] == 2 && hitEye == 1 && lowestEye(i) == BlockPick.SWIM_EYE_HEIGHT;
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
                && eyeBaseY[i] + highestEye(i) > blockY[i] - sl && eyeBaseY[i] + low < blockY[i] + 1 + sl;
    }

    /** ScaffoldA: how far the eye is behind the clicked face's plane, or 0. */
    private void judgeFace(PlayerContext player, int i, CheckSettings s) {
        double high = eyeBaseY[i] + highestEye(i);
        double sl = slack[i] + s.margin;
        if (eyeInBlock(i, sl, lowestEye(i))) {
            // The eye may be inside the clicked block: the ray then starts inside it and leaves through any face.
            pass(0, s);
            return;
        }
        double behind;
        switch (faces[i]) {
            case 0: // down: the ray comes from below
                behind = eyeBaseY[i] + lowestEye(i) - cube.maxY;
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
        if (eyeInBlock(i, slack[i] + s.margin, lowestEye(i))) {
            // Head inside the clicked block (suffocating, glitched into a wall): the pick starts inside it, where a
            // position off by the omitted-move radius moves the exit point along the face. Not judged.
            return false;
        }
        grown.copyFrom(cube).expand(slack[i] + s.margin);
        rotations = pick.rotations(prevYaw[i], prevPitch[i], curYaw, curPitch, tickYaw[i], tickPitch[i],
                idlePossible, yaws, pitches);
        ownEyes(i);
        if (rays(i, grown, false) == 0.0D) {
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
            double miss = rays(i, grown, true);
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

    // ---- ScaffoldA-C, 1.9+: clicks only the eye of a lower pose explains ----------------------------------------------

    /**
     * The first lower pose from whose eye a candidate ray enters {@link #grown}, or whose eye may be inside the clicked
     * block, {@code sl} grown; {@link SwimPose#OWN} if there is none.
     */
    private int lowerPose(int i, double sl) {
        for (int p = SwimPose.CROUCHED; p <= SwimPose.LYING; p++) {
            if (lowerEye(i, p) && (eyeInBlock(i, sl, oneEye[0]) || rays(i, grown, false) == 0.0D)) {
                return p;
            }
        }
        return SwimPose.OWN;
    }

    /**
     * Click {@code i} passes {@code check} (0-2: A, B, C) from the eye of {@code pose} and is {@code miss} off without: the
     * main thread looks whether the client can have had that pose. Neither a pass nor a failure if too many already wait.
     */
    private void ask(PlayerContext player, int i, int check, int pose, double miss) {
        int slot = askPose(i, pose, player.latency().ackedSequence());
        if (slot < 0) {
            return;
        }
        PoseClicks clicks = poseClicks;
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
            CheckSettings s = settings(TYPES[check]);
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
        CheckSettings s = settings(CheckType.SCAFFOLD_F);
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
        CheckSettings s = settings(CheckType.SCAFFOLD_H);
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

    /** ScaffoldF: block clicks whose block was certain on the client. */
    public long clicksJudged() {
        return clicksJudged;
    }

    // ---- results ---------------------------------------------------------------------------------------------------

    /** True for the checks this class judges. */
    public static boolean judges(CheckType type) {
        return type == CheckType.SCAFFOLD_A || type == CheckType.SCAFFOLD_B || type == CheckType.SCAFFOLD_C
                || type == CheckType.SCAFFOLD_D || type == CheckType.SCAFFOLD_E || type == CheckType.SCAFFOLD_F
                || type == CheckType.SCAFFOLD_H || type == CheckType.SCAFFOLD_I;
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
}
