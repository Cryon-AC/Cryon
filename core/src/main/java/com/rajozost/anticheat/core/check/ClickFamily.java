package com.rajozost.anticheat.core.check;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.version.BlockPick;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

import java.util.function.Supplier;

/**
 * A family that judges block clicks by the client's own pick: a ray from the eye of the previous tick along the look, up
 * to the block reach. A click waits for the flying packet that ends its tick, with the eyes it may have been picked
 * from; then every eye and every rotation the client may have picked with is cast at the block. Network thread, no
 * allocation.
 */
public abstract class ClickFamily extends CheckFamily {

    public static final int MAX_PENDING = 8;
    public static final double SURVIVAL_REACH = 4.5D;
    public static final double CREATIVE_REACH = 5.0D;
    /** Float rounding of the eye and the block (every trig variant is tried exactly, see {@link #rays}). */
    public static final double NUMERIC_SLACK = 0.01D;
    protected static final double MAX_EXPANSION = 3.0D;

    /** The client's release: eye heights, look formula and pick rotations ({@link BlockPick}). */
    protected final BlockPick pick = new BlockPick();
    protected final Vec3 look = new Vec3();
    /** The candidate rotations of the click being judged ({@link BlockPick#rotations}), {@link #rotations} of them. */
    protected final float[] yaws = new float[BlockPick.MAX_ROTATIONS];
    protected final float[] pitches = new float[BlockPick.MAX_ROTATIONS];
    protected int rotations;
    private final Aabb scratch = new Aabb();

    // The clicks of this tick.
    protected int pending;
    protected final int[] blockX = new int[MAX_PENDING];
    protected final int[] blockY = new int[MAX_PENDING];
    protected final int[] blockZ = new int[MAX_PENDING];
    protected final double[] eyeX = new double[MAX_PENDING];
    protected final double[] eyeBaseY = new double[MAX_PENDING];
    protected final double[] eyeZ = new double[MAX_PENDING];
    /** The eye heights of click i's pick from {@code i * BlockPick.MAX_EYES}, lowest first, {@link #eyeCount} of them. */
    protected final double[] eyeHeights = new double[MAX_PENDING * BlockPick.MAX_EYES];
    protected final int[] eyeCount = new int[MAX_PENDING];
    protected final double[] slack = new double[MAX_PENDING];
    protected final float[] prevYaw = new float[MAX_PENDING];
    protected final float[] prevPitch = new float[MAX_PENDING];
    protected final float[] tickYaw = new float[MAX_PENDING];
    protected final float[] tickPitch = new float[MAX_PENDING];
    protected final double[] reach = new double[MAX_PENDING];
    /** It may have been sprinting, so swimming; {@link #lowers}: the world tells which lower poses it can have had. */
    protected final boolean[] maySwim = new boolean[MAX_PENDING];
    protected final boolean[] lowers = new boolean[MAX_PENDING];

    /** The eyes looked from: those of {@link #ownEyes}, or the one of {@link #lowerEye}. */
    protected double[] heights = eyeHeights;
    protected int eyeFrom;
    protected int eyeTo;
    protected final double[] oneEye = new double[1];
    /** 1.13+ clicks only a lower pose's eye explains, waiting for the main thread; made with the first one. */
    protected volatile PoseClicks poseClicks;

    // The ray that entered the box in the last rays(i, box, false).
    protected float hitYaw;
    protected float hitPitch;
    protected int hitTrig;
    protected int hitEye;

    protected ClickFamily(Supplier<CheckConfig> config, ViolationSink sink, CheckType... types) {
        super(config, sink, types);
    }

    /** Keeps a click on this block with the state at its arrival: the eye of the previous tick and its rotation. */
    protected final int keep(PlayerContext player, int x, int y, int z, boolean creative) {
        SelfState self = player.self();
        int i = pending++;
        blockX[i] = x;
        blockY[i] = y;
        blockZ[i] = z;
        eyeX[i] = self.baseX();
        eyeBaseY[i] = self.baseY();
        eyeZ[i] = self.baseZ();
        pick.follow(player);
        // A 1.8 server's world tells whether the client can have swum or had no room for its pose (PoseClicks).
        lowers[i] = pick.modern() && player.modernSelf() == null;
        maySwim[i] = pick.maySwim(player);
        int o = i * BlockPick.MAX_EYES;
        eyeCount[i] = lowers[i] ? pick.uprightEyes(player, eyeHeights, o) : pick.eyes(player, eyeHeights, o);
        slack[i] = pick.positionSlack(self) + NUMERIC_SLACK;
        prevYaw[i] = self.yaw();
        prevPitch[i] = self.pitch();
        tickYaw[i] = self.tickYaw();
        tickPitch[i] = self.tickPitch();
        reach[i] = creative ? CREATIVE_REACH : SURVIVAL_REACH;
        return i;
    }

    protected final double lowestEye(int i) {
        return eyeHeights[i * BlockPick.MAX_EYES];
    }

    protected final double highestEye(int i) {
        return eyeHeights[i * BlockPick.MAX_EYES + eyeCount[i] - 1];
    }

    /** Looks from the eyes of the poses the client's packets say. */
    protected final void ownEyes(int i) {
        heights = eyeHeights;
        eyeFrom = i * BlockPick.MAX_EYES;
        eyeTo = eyeFrom + eyeCount[i];
    }

    /** Looks from the eye of {@code pose} instead. False if the client has no such pose below those. */
    protected final boolean lowerEye(int i, int pose) {
        double height = lowers[i] ? pick.lowerEye(pose) : Double.NaN;
        if (!(height < lowestEye(i))) {
            return false;
        }
        oneEye[0] = height;
        heights = oneEye;
        eyeFrom = 0;
        eyeTo = 1;
        return true;
    }

    /**
     * Over every eye height and candidate rotation: 0 if a ray enters {@code box}; otherwise, with {@code measure}, the
     * smallest further expansion that lets one in (else {@link #MAX_EXPANSION}).
     */
    protected final double rays(int i, Aabb box, boolean measure) {
        double best = MAX_EXPANSION;
        int formula = pick.lookFormula();
        // The highest eye first: ScaffoldE goes on with the one found.
        for (int e = eyeTo - 1; e >= eyeFrom; e--) {
            double ey = eyeBaseY[i] + heights[e];
            for (int r = 0; r < rotations; r++) {
                // Vanilla table, OptiFine Fast Math (up to 3.2E-3 rad off) and accurate sine, each exact.
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaws[r], pitches[r], look);
                    if (measure) {
                        best = Math.min(best, Intersections.requiredExpansion(eyeX[i], ey, eyeZ[i], look.x,
                                look.y, look.z, box, MAX_EXPANSION, 1.0e-3D, scratch));
                    } else if (Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, box)
                            != Intersections.MISS) {
                        hitYaw = yaws[r];
                        hitPitch = pitches[r];
                        hitTrig = trig;
                        hitEye = e - eyeFrom;
                        return 0.0D;
                    }
                }
            }
        }
        return best;
    }

    /**
     * Keeps a click that only the eye of {@code pose} explains for the main thread, which looks whether the client can
     * have had that pose; the caller fills in the rest and calls {@link PoseClicks#ask}. -1 if too many already wait:
     * then neither a pass nor a failure.
     */
    protected final int askPose(int i, int pose, long acked) {
        PoseClicks clicks = poseClicks;
        if (clicks == null) {
            poseClicks = clicks = new PoseClicks();
        }
        return clicks.add(eyeX[i], eyeBaseY[i], eyeZ[i], slack[i] - NUMERIC_SLACK, pick.poseNeeded(pose), maySwim[i],
                acked);
    }
}
