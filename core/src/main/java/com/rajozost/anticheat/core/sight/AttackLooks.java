package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.geometry.LookVector;
import com.rajozost.anticheat.geometry.Vec3;

/**
 * The look rays one attack's mouse-over may have used, for proofs along the look (WallC, WallD, WallE): the yaw of the
 * previous, the attack's own and the last tick-ending packet, each with the three pitches, in every trig
 * implementation (vanilla's table, OptiFine's Fast Math, up to 3.2E-3 rad off, and accurate sine), duplicates removed;
 * and the eye box grown by the float rounding between those implementations. Reused scratch, no allocation; one instance per check, network thread only.
 */
public final class AttackLooks {

    /** Grows the eye box for float error beyond the look direction's angular tolerance. */
    static final double BEAM_SLACK = 1.0e-3D;
    /** Angular difference between accurate sine implementations rounded to float (a few float ulps), rounded up. */
    static final double TRIG_ROUNDING_RAD = 1.0e-6D;

    private final double[][] dirs = new double[9 * LookVector.TRIG_VARIANTS][3];
    private final double[] beamEye = new double[6];
    private final Vec3 look = new Vec3();
    private int count;

    /**
     * Fills the directions (yaws previous, attack, tick; pitches attack, previous, tick) by the release's formula, or the
     * attack's alone if it is certain ({@link AttackResult#oneLook}).
     */
    public void fill(AttackResult a) {
        int n = 0;
        int rotations = a.oneLook ? 1 : 3;
        for (int y = 0; y < rotations; y++) {
            float yaw = y == 1 || a.oneLook ? a.curYaw : y == 0 ? a.prevYaw : a.tickYaw;
            for (int p = 0; p < rotations; p++) {
                float pitch = p == 0 ? a.curPitch : p == 1 ? a.prevPitch : a.tickPitch;
                for (int trig = 0; trig < LookVector.TRIG_VARIANTS; trig++) {
                    LookVector.variant(a.lookFormula, trig, yaw, pitch, look);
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
    }

    /** The directions of the last {@link #fill}, to keep. */
    public double[][] copy() {
        double[][] out = new double[count][];
        for (int i = 0; i < count; i++) {
            out[i] = dirs[i].clone();
        }
        return out;
    }

    /**
     * {@code eye} grown for float rounding: every trig implementation is tried exactly; what is left is float rounding
     * of other accurate sines. Along a ray an angular error moves the point by at most the angle times the distance to
     * the {@code targets}, which growing the eye box covers.
     */
    public static double[] beamEye(double[] eye, double[][] targets, double[] out) {
        double far = 0.0D;
        for (double[] t : targets) {
            far = Math.max(far, WallGeometry.maxDistance(eye, t));
        }
        double slack = TRIG_ROUNDING_RAD * far + BEAM_SLACK;
        for (int i = 0; i < 3; i++) {
            out[i] = eye[i] - slack;
            out[i + 3] = eye[i + 3] + slack;
        }
        return out;
    }

    /**
     * {@link PlayerCovers#hiddenAlong} for the directions of the last {@link #fill}: the entity id of a player whose
     * near face every look ray from {@code eye} (grown by the trig rounding slack) that reaches a box of
     * {@code targets} within {@code reach} crosses first, else {@link PlayerCovers#PASS} or
     * {@link PlayerCovers#NOT_AIMED}. Uses the covers of {@code covers}' last {@link PlayerCovers#hiddenBehind}.
     */
    public int coveredAlong(PlayerCovers covers, double[] eye, double[][] targets, double reach) {
        return covers.hiddenAlong(beamEye(eye, targets, beamEye), targets, dirs, count, reach);
    }
}
