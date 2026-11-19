package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.self.GameModeTracker;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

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
 *       without turning, or turn a tick late. Skipped when the server set the rotation since the last tick.</li>
 *   <li><b>ScaffoldC</b>: the hit point is farther from the eye than the block reach (BlockReach, far place).</li>
 * </ul>
 * Slack: 0.03 when the last flying packet omitted the position, plus 0.01 for float rounding and non-vanilla trig.
 * Judged in the flying packet that ends the click's tick (its rotation is needed); nothing is judged while the
 * player may ride or look through another entity. O(1) per click (at most 18 ray tests), no allocation until a
 * report; at most {@value #MAX_PENDING} clicks per tick are kept.
 */
public final class ScaffoldChecks implements PlayerContext.PlaceListener, PlayerContext.TickListener {

    static final int MAX_PENDING = 8;
    public static final double SURVIVAL_REACH = 4.5D;
    public static final double CREATIVE_REACH = 5.0D;
    /** Float rounding of the eye and hit point (every trig variant is tried exactly, see {@link #rays}). */
    static final double NUMERIC_SLACK = 0.01D;
    private static final double CUBE = 1.0D / 16.0D;
    private static final double MAX_EXPANSION = 3.0D;
    private static final double[] FULL_WEIGHT_AT = {0.5D, 0.5D, 1.0D};
    private static final CheckType[] TYPES = {CheckType.SCAFFOLD_A, CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C};

    private final Supplier<CheckConfig> config;
    private final ViolationSink sink;

    private final Aabb cube = new Aabb();
    private final Aabb grown = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Vec3 look = new Vec3();
    private final float[] yaws = new float[3];
    private final float[] pitches = new float[3];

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
    private final double[] slack = new double[MAX_PENDING];
    private final float[] prevYaw = new float[MAX_PENDING];
    private final float[] prevPitch = new float[MAX_PENDING];
    private final float[] tickYaw = new float[MAX_PENDING];
    private final float[] tickPitch = new float[MAX_PENDING];
    private final double[] reach = new double[MAX_PENDING];

    private final double[] buffers = new double[3];
    private final int[] violations = new int[3];
    private final long[] failures = new long[3];
    private long judged;

    public ScaffoldChecks(Supplier<CheckConfig> config, ViolationSink sink) {
        this.config = config;
        this.sink = sink;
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
        eyeX[i] = self.x();
        eyeBaseY[i] = self.y();
        eyeZ[i] = self.z();
        if (self.sneakChangedWithin(1)) {
            eyeLow[i] = SelfState.EYE_HEIGHT_SNEAKING;
            eyeHigh[i] = SelfState.EYE_HEIGHT;
        } else {
            eyeLow[i] = self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT;
            eyeHigh[i] = eyeLow[i];
        }
        slack[i] = (self.positionExact() ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + NUMERIC_SLACK;
        prevYaw[i] = self.yaw();
        prevPitch[i] = self.pitch();
        tickYaw[i] = self.tickYaw();
        tickPitch[i] = self.tickPitch();
        reach[i] = player.gameMode().possibly(GameModeTracker.CREATIVE) ? CREATIVE_REACH : SURVIVAL_REACH;
    }

    @Override
    public void onClientTick(PlayerContext player, long nanos) {
        int n = pending;
        pending = 0;
        pendingFace = -1;
        if (n == 0 || player.cameraAwayThisTick()) {
            return;
        }
        boolean rotationKnown = !player.rotationForcedThisTick();
        float curYaw = player.self().yaw();
        float curPitch = player.self().pitch();
        CheckConfig c = config.get();
        for (int i = 0; i < n; i++) {
            judged++;
            cube.set(blockX[i] + cursorX[i] * CUBE, blockY[i] + cursorY[i] * CUBE, blockZ[i] + cursorZ[i] * CUBE,
                    blockX[i] + (cursorX[i] + 1) * CUBE, blockY[i] + (cursorY[i] + 1) * CUBE,
                    blockZ[i] + (cursorZ[i] + 1) * CUBE);
            judgeFace(player, i, c.get(CheckType.SCAFFOLD_A));
            if (rotationKnown) {
                judgeRay(player, i, curYaw, curPitch, c.get(CheckType.SCAFFOLD_B));
            }
            judgeReach(player, i, c.get(CheckType.SCAFFOLD_C));
        }
    }

    /** ScaffoldA: how far the eye is behind the clicked face's plane, or 0. */
    private void judgeFace(PlayerContext player, int i, CheckSettings s) {
        double low = eyeBaseY[i] + eyeLow[i];
        double high = eyeBaseY[i] + eyeHigh[i];
        double sl = slack[i] + s.margin;
        if (eyeX[i] > blockX[i] - sl && eyeX[i] < blockX[i] + 1 + sl
                && eyeZ[i] > blockZ[i] - sl && eyeZ[i] < blockZ[i] + 1 + sl
                && high > blockY[i] - sl && low < blockY[i] + 1 + sl) {
            // The eye may be inside the clicked block: the ray then starts inside it and leaves through any face.
            pass(0, s);
            return;
        }
        double behind;
        switch (faces[i]) {
            case 0: // down: the ray comes from below
                behind = low - cube.maxY;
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
        fail(player, 0, s, behind, String.format("clicked face %s of %d,%d,%d from %.2f behind it",
                faceName(faces[i]), blockX[i], blockY[i], blockZ[i], behind + sl));
    }

    /** ScaffoldB: no candidate ray passes through the hit point. */
    private void judgeRay(PlayerContext player, int i, float curYaw, float curPitch, CheckSettings s) {
        grown.copyFrom(cube).expand(slack[i] + s.margin);
        yaws[0] = prevYaw[i];
        yaws[1] = curYaw;
        yaws[2] = tickYaw[i];
        pitches[0] = curPitch;
        pitches[1] = prevPitch[i];
        pitches[2] = tickPitch[i];
        if (rays(i, false) == 0.0D || !s.enabled) {
            pass(1, s);
            return;
        }
        double miss = rays(i, true);
        fail(player, 1, s, miss, String.format("look missed the clicked point of %d,%d,%d by %.2f (yaw %.1f, pitch %.1f)",
                blockX[i], blockY[i], blockZ[i], miss, curYaw, curPitch));
    }

    /**
     * Over every eye height and candidate rotation: 0 if a ray enters {@link #grown}; otherwise, with {@code measure},
     * the smallest further expansion that lets one in (else {@link #MAX_EXPANSION}).
     */
    private double rays(int i, boolean measure) {
        double best = MAX_EXPANSION;
        int eyes = eyeHigh[i] == eyeLow[i] ? 1 : 2;
        for (int e = 0; e < eyes; e++) {
            double ey = eyeBaseY[i] + (e == 0 ? eyeLow[i] : eyeHigh[i]);
            for (int a = 0; a < 3; a++) {
                if (a > 0 && (yaws[a] == yaws[0] || (a == 2 && yaws[2] == yaws[1]))) {
                    continue;
                }
                for (int b = 0; b < 3; b++) {
                    if (b > 0 && (pitches[b] == pitches[0] || (b == 2 && pitches[2] == pitches[1]))) {
                        continue;
                    }
                    // Vanilla table, OptiFine Fast Math (up to 3.2E-3 rad off) and accurate sine, each exact.
                    for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                        LookVector.variant(trig, yaws[a], pitches[b], look);
                        if (!measure) {
                            if (Intersections.rayEntryDistance(eyeX[i], ey, eyeZ[i], look.x, look.y, look.z, grown)
                                    != Intersections.MISS) {
                                return 0.0D;
                            }
                        } else {
                            best = Math.min(best, Intersections.requiredExpansion(eyeX[i], ey, eyeZ[i], look.x,
                                    look.y, look.z, grown, MAX_EXPANSION, 1.0e-3D, scratch));
                        }
                    }
                }
            }
        }
        return best;
    }

    /** ScaffoldC: the hit point lies beyond the block reach from both eye heights. */
    private void judgeReach(PlayerContext player, int i, CheckSettings s) {
        double low = Intersections.pointDistance(eyeX[i], eyeBaseY[i] + eyeLow[i], eyeZ[i], cube);
        double high = Intersections.pointDistance(eyeX[i], eyeBaseY[i] + eyeHigh[i], eyeZ[i], cube);
        double excess = Math.min(low, high) - reach[i] - slack[i] - s.margin;
        if (excess <= 0.0D || !s.enabled) {
            pass(2, s);
            return;
        }
        fail(player, 2, s, excess, String.format("clicked %d,%d,%d from %.2f blocks (reach %.1f)", blockX[i],
                blockY[i], blockZ[i], Math.min(low, high), reach[i]));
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
        buffers[i] = Math.max(0.0D, buffers[i] - s.decay);
    }

    private void fail(PlayerContext player, int i, CheckSettings s, double magnitude, String detail) {
        failures[i]++;
        buffers[i] = Math.min(2.0D * s.threshold,
                buffers[i] + 1.0D + Math.min(1.0D, magnitude / FULL_WEIGHT_AT[i]));
        boolean confirmed = buffers[i] >= s.threshold;
        if (confirmed) {
            violations[i]++;
        }
        sink.onViolation(new Violation(TYPES[i], player.uuid(), player.name(), (int) failures[i], confirmed,
                buffers[i], magnitude, detail, player.latency().medianRttNanos()));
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
        return type == CheckType.SCAFFOLD_A || type == CheckType.SCAFFOLD_B || type == CheckType.SCAFFOLD_C;
    }

    /** Block clicks judged. */
    public long judged() {
        return judged;
    }

    public double buffer(CheckType type) {
        return buffers[index(type)];
    }

    public int violations(CheckType type) {
        return violations[index(type)];
    }

    public long failures(CheckType type) {
        return failures[index(type)];
    }
}
