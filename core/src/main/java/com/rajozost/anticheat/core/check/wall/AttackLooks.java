package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * The look rays one attack's mouse-over may have used, for proofs along the look (WallE, KillAuraL): the yaw of the
 * previous, the attack's own and the last tick-ending packet, each with the three pitches, in every trig
 * implementation (Fast Math included), duplicates removed; and the eye box grown by the float rounding between those
 * implementations, as WallC's. Reused scratch, no allocation; one instance per check, network thread only.
 */
public final class AttackLooks {

    private final double[][] dirs = new double[9 * LookVector.TRIG_VARIANTS][3];
    private final double[] beamEye = new double[6];
    private final Vec3 look = new Vec3();
    private int count;

    /** {@link #fill(int, float, float, float, float, float, float)} with 1.8.9's look formula. */
    public int fill(float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw, float tickPitch) {
        return fill(LookVector.FORMULA_LEGACY, prevYaw, prevPitch, curYaw, curPitch, tickYaw, tickPitch);
    }

    /**
     * Fills the directions (yaws previous, attack, tick; pitches attack, previous, tick) by the release's look
     * {@code formula} ({@code LookVector.FORMULA_LEGACY} and on); returns how many.
     */
    public int fill(int formula, float prevYaw, float prevPitch, float curYaw, float curPitch, float tickYaw,
                    float tickPitch) {
        int n = 0;
        for (int y = 0; y < 3; y++) {
            float yaw = y == 0 ? prevYaw : y == 1 ? curYaw : tickYaw;
            for (int p = 0; p < 3; p++) {
                float pitch = p == 0 ? curPitch : p == 1 ? prevPitch : tickPitch;
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(formula, trig, yaw, pitch, look);
                    boolean known = false;
                    for (int i = 0; i < n && !known; i++) {
                        known = dirs[i][0] == look.x && dirs[i][1] == look.y && dirs[i][2] == look.z;
                    }
                    if (!known) {
                        dirs[n][0] = look.x;
                        dirs[n][1] = look.y;
                        dirs[n][2] = look.z;
                        n++;
                    }
                }
            }
        }
        count = n;
        return n;
    }

    /**
     * {@link PlayerCovers#hiddenAlong} for the directions of the last {@link #fill}: the entity id of a player whose
     * near face every look ray from {@code eye} (grown by the trig rounding slack) that reaches a box of
     * {@code targets} within {@code reach} crosses first, else {@link PlayerCovers#PASS} or
     * {@link PlayerCovers#NOT_AIMED}. Uses the covers of {@code covers}' last {@link PlayerCovers#hiddenBehind}.
     */
    public int coveredAlong(PlayerCovers covers, double[] eye, double[][] targets, double reach) {
        double far = 0.0D;
        for (double[] t : targets) {
            far = Math.max(far, WallGeometry.maxDistance(eye, t));
        }
        double slack = WallChecks.TRIG_ROUNDING_RAD * far + WallChecks.BEAM_SLACK;
        for (int i = 0; i < 3; i++) {
            beamEye[i] = eye[i] - slack;
            beamEye[i + 3] = eye[i + 3] + slack;
        }
        return covers.hiddenAlong(beamEye, targets, dirs, count, reach);
    }
}
