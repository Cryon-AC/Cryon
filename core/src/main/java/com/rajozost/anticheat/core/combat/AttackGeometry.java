package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * Evaluates where an attack could legitimately have come from. Allocation-free; one instance per player context.
 *
 * <h2>Interpretations</h2>
 * The 1.8.9 client picks its target in {@code EntityRenderer.getMouseOver(1.0F)} at the start of the tick in which the
 * click is processed ({@code Minecraft.runTick}):
 * <ul>
 *   <li>Eye: the player's position at the end of the previous tick, i.e. the last reported position, plus 1.62 (1.54
 *       when sneaking). If that packet omitted the position, the true position is within 0.03 of the last one.</li>
 *   <li>Yaw: vanilla uses {@code rotationYawHead}, which is only updated during the tick, so it is the yaw sent in the
 *       previous tick. Clients with a "mouse delay fix" use the current yaw, which is sent in the flying packet that
 *       ends this tick. Both are candidates.</li>
 *   <li>Pitch: the live pitch, which is the one sent at the end of this tick. The previous pitch is also a candidate
 *       to stay favourable to modified clients.</li>
 *   <li>Target: every candidate client-side position from {@link TrackedPlayer}, with the box expanded by the
 *       collision border (0.1).</li>
 * </ul>
 * Distances are measured exactly like the client: from the eye to where the ray enters the expanded box, 0 if the eye
 * is inside. Position uncertainty and trig/float error are covered by expanding the box further, which can only
 * shorten distances (favourable to the player).
 */
public final class AttackGeometry {

    /** Slack for float rounding and non-vanilla trig at reach distances (about 1 mrad at 4 blocks). Provisional. */
    public static final double NUMERIC_SLACK = 0.005D;
    private static final double MAX_EXPANSION = 3.0D;
    private static final double EXPANSION_PRECISION = 1.0e-4D;

    private final Aabb box = new Aabb();
    private final Aabb tight = new Aabb();
    private final Aabb scratch = new Aabb();
    private final Aabb grown = new Aabb();
    private final Vec3 look = new Vec3();
    private final float[] yaws = new float[3];
    private final float[] pitches = new float[3];
    private final double[] eyeHeights = new double[2];

    /**
     * Rotation-free lower bound on the distance from the attacker's eye to {@code target}'s hitbox, over both eye
     * heights and every target candidate, including the omission slack and {@link #NUMERIC_SLACK}. Usable when the
     * attack arrives, before the rotation of its tick is known: no legitimate hit can be farther than the reach limit
     * plus this.
     */
    public double minPointDistance(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                   TrackedPlayer target) {
        double slack = (positionExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + NUMERIC_SLACK;
        double best = Double.POSITIVE_INFINITY;
        for (int c = 0; c < target.branchCount(); c++) {
            // The border grows the box, not the distance: near an edge or corner the grown box is closer than
            // (distance to the tight box - border).
            target.branchBox(c, tight).expand(target.branchRadius(c) + Aabb.COLLISION_BORDER);
            double low = Intersections.pointDistance(eyeBaseX, eyeBaseY + SelfState.EYE_HEIGHT_SNEAKING, eyeBaseZ,
                    tight);
            double high = Intersections.pointDistance(eyeBaseX, eyeBaseY + SelfState.EYE_HEIGHT, eyeBaseZ, tight);
            best = Math.min(best, Math.min(low, high) - slack);
        }
        return Math.max(0.0D, best);
    }

    /**
     * Fills {@code out} for an attack on {@code target}.
     *
     * @param prevYaw   yaw reported at the end of the previous tick (vanilla interpretation)
     * @param prevPitch pitch reported at the end of the previous tick
     * @param curYaw    yaw reported at the end of the attack's tick
     * @param curPitch  pitch reported at the end of the attack's tick
     * @param tickYaw   yaw of the previous tick-ending packet when a teleport answer replaced {@code prevYaw} since
     *                  (the head yaw the client still aims with, client reference T6); equal to {@code prevYaw}
     *                  otherwise
     * @param tickPitch the same for pitch
     * @param reachLimit the client's entity reach (3.0, or 6.0 while it may be in creative)
     */
    public void evaluate(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                         boolean sneaking, boolean sneakUncertain,
                         float prevYaw, float prevPitch, float curYaw, float curPitch,
                         float tickYaw, float tickPitch, TrackedPlayer target, double reachLimit,
                         AttackResult out) {
        out.reset();
        out.reachLimit = reachLimit;
        out.attackerPositionApproximate = !positionExact;
        out.lowResolution = target.lowResolution();
        out.prevYaw = prevYaw;
        out.prevPitch = prevPitch;
        out.curYaw = curYaw;
        out.curPitch = curPitch;
        out.tickYaw = tickYaw;
        out.tickPitch = tickPitch;

        double positionSlack = positionExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS;
        double expansion = Aabb.COLLISION_BORDER + positionSlack + NUMERIC_SLACK;

        int eyeCount;
        if (sneakUncertain) {
            eyeHeights[0] = SelfState.EYE_HEIGHT;
            eyeHeights[1] = SelfState.EYE_HEIGHT_SNEAKING;
            eyeCount = 2;
        } else {
            eyeHeights[0] = sneaking ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT;
            eyeCount = 1;
        }
        int yawCount = rotations(prevYaw, curYaw, tickYaw, yaws);
        int pitchCount = rotations(curPitch, prevPitch, tickPitch, pitches);

        int candidates = target.branchCount();
        out.targetCandidates = candidates;
        double bestExpansion = Double.POSITIVE_INFINITY;
        double bestReachExpansion = Double.POSITIVE_INFINITY;

        for (int c = 0; c < candidates; c++) {
            // A merged candidate stands for every position within its radius: grow the box by it.
            double branchRadius = target.branchRadius(c);
            target.branchBox(c, tight).expand(branchRadius);
            box.copyFrom(tight).expand(expansion);
            grown.copyFrom(tight).expand(Aabb.COLLISION_BORDER);

            for (int e = 0; e < eyeCount; e++) {
                double ex = eyeBaseX;
                double ey = eyeBaseY + eyeHeights[e];
                double ez = eyeBaseZ;

                // Distance to the box the ray tests (grown by the border), not the tight distance minus the border.
                double point = Intersections.pointDistance(ex, ey, ez, grown) - positionSlack;
                if (point < out.minPointDistance) {
                    out.minPointDistance = Math.max(0.0D, point);
                }

                for (int y = 0; y < yawCount; y++) {
                    for (int p = 0; p < pitchCount; p++) {
                        LookVector.vanilla(yaws[y], pitches[p], look);
                        double d = Intersections.rayEntryDistance(ex, ey, ez, look.x, look.y, look.z, box);
                        out.combinations++;
                        if (d < out.minRayDistance) {
                            out.minRayDistance = d;
                        }
                        if (y == 0 && p == 0 && d < out.vanillaRayDistance) {
                            out.vanillaRayDistance = d;
                        }
                        if (d <= reachLimit) {
                            bestReachExpansion = 0.0D;
                        } else if (bestReachExpansion != 0.0D) {
                            double need = Intersections.requiredExpansionWithin(ex, ey, ez, look.x, look.y, look.z,
                                    box, reachLimit, MAX_EXPANSION, EXPANSION_PRECISION, scratch);
                            if (need < bestReachExpansion) {
                                bestReachExpansion = need;
                            }
                        }
                        if (d == Intersections.MISS) {
                            if (bestExpansion == 0.0D) {
                                continue;
                            }
                            double need = Intersections.requiredExpansion(ex, ey, ez, look.x, look.y, look.z,
                                    box, MAX_EXPANSION, EXPANSION_PRECISION, scratch);
                            if (need < bestExpansion) {
                                bestExpansion = need;
                            }
                        } else {
                            bestExpansion = 0.0D;
                        }
                    }
                }
            }
        }
        out.requiredExpansion = bestExpansion == Double.POSITIVE_INFINITY ? 0.0D : bestExpansion;
        out.reachExpansion = bestReachExpansion == Double.POSITIVE_INFINITY ? 0.0D : bestReachExpansion;
    }

    /** Fills {@code out} with the distinct candidates first, second, third; returns how many. */
    private static int rotations(float first, float second, float third, float[] out) {
        out[0] = first;
        out[1] = second;
        int n = first == second ? 1 : 2;
        if (third != first && third != second) {
            out[n++] = third;
        }
        return n;
    }

    /**
     * The shortest legitimate ray entry distance (same eyes and rotations as {@link #evaluate}) to the boxes of the
     * given points (x, y, z, radius, see {@link TrackedPlayer#freshView}), each grown by the collision border, the
     * position slack, {@link #NUMERIC_SLACK} and its radius. {@link Intersections#MISS} when no ray touches any.
     */
    public double rayDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                      boolean sneaking, boolean sneakUncertain,
                                      float prevYaw, float prevPitch, float curYaw, float curPitch,
                                      float tickYaw, float tickPitch, double[] points, int offset, int count) {
        double expansion = Aabb.COLLISION_BORDER + (positionExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS)
                + NUMERIC_SLACK;
        int yawCount = rotations(prevYaw, curYaw, tickYaw, yaws);
        int pitchCount = rotations(curPitch, prevPitch, tickPitch, pitches);
        double best = Intersections.MISS;
        for (int e = 0; e < (sneakUncertain ? 2 : 1); e++) {
            double eyeHeight = sneakUncertain ? (e == 0 ? SelfState.EYE_HEIGHT : SelfState.EYE_HEIGHT_SNEAKING)
                    : (sneaking ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT);
            double ey = eyeBaseY + eyeHeight;
            for (int y = 0; y < yawCount; y++) {
                for (int p = 0; p < pitchCount; p++) {
                    LookVector.vanilla(yaws[y], pitches[p], look);
                    for (int i = 0; i < count; i++) {
                        int o = offset + 4 * i;
                        box.setPlayer(points[o], points[o + 1], points[o + 2]).expand(expansion + points[o + 3]);
                        double d = Intersections.rayEntryDistance(eyeBaseX, ey, eyeBaseZ, look.x, look.y, look.z, box);
                        if (d < best) {
                            best = d;
                        }
                    }
                }
            }
        }
        return best;
    }

    /** Nearest point of the boxes of the given points from either eye height (as {@link #minPointDistance}). */
    public double pointDistanceToPoints(double eyeBaseX, double eyeBaseY, double eyeBaseZ, boolean positionExact,
                                        double[] points, int offset, int count) {
        double slack = (positionExact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + NUMERIC_SLACK;
        double best = Double.POSITIVE_INFINITY;
        for (int i = 0; i < count; i++) {
            int o = offset + 4 * i;
            tight.setPlayer(points[o], points[o + 1], points[o + 2]).expand(points[o + 3] + Aabb.COLLISION_BORDER);
            double low = Intersections.pointDistance(eyeBaseX, eyeBaseY + SelfState.EYE_HEIGHT_SNEAKING, eyeBaseZ,
                    tight);
            double high = Intersections.pointDistance(eyeBaseX, eyeBaseY + SelfState.EYE_HEIGHT, eyeBaseZ, tight);
            best = Math.min(best, Math.min(low, high) - slack);
        }
        return Math.max(0.0D, best);
    }
}
