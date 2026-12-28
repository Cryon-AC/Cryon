package com.rajozost.anticheat.core.sight;

import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;

/** Where the attacker's eye and the target's box may have been for an attack: what a line of sight runs between. */
public final class AttackBoxes {

    public static final double EYE_SLACK = 1.0e-3D;
    /**
     * Largest gap between the eye box and a target candidate that is judged: creative's entity reach plus a block. A
     * hit from further away lands on no candidate, and the work per judged attack stays bounded.
     */
    static final double MAX_JUDGED_GAP = AttackResult.CREATIVE_REACH + 1.0D;

    private AttackBoxes() {
    }

    /** True if every candidate box lies within {@link #MAX_JUDGED_GAP} of the eye box (false for non-finite ones). */
    public static boolean withinReach(double[] eye, double[][] targets) {
        for (double[] t : targets) {
            double gx = Math.max(0.0D, Math.max(t[0] - eye[3], eye[0] - t[3]));
            double gy = Math.max(0.0D, Math.max(t[1] - eye[4], eye[1] - t[4]));
            double gz = Math.max(0.0D, Math.max(t[2] - eye[5], eye[2] - t[5]));
            if (!(gx * gx + gy * gy + gz * gz <= MAX_JUDGED_GAP * MAX_JUDGED_GAP)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Every point the attacker's eye could have been at for the mouse-over: the last reported position (within the
     * omission radius if the packet left it out) at both eye heights while sneaking may have changed.
     */
    public static double[] eyeBox(SelfState self) {
        return eyeBox(self, self.positionExact());
    }

    private static double[] eyeBox(SelfState self, boolean exact) {
        double slack = (exact ? 0.0D : SelfState.OMITTED_POSITION_RADIUS) + EYE_SLACK;
        boolean sneakUncertain = self.eyeHeightUncertain();
        double lowEye = sneakUncertain || self.sneaking() ? SelfState.EYE_HEIGHT_SNEAKING : SelfState.EYE_HEIGHT;
        double highEye = sneakUncertain || !self.sneaking() ? SelfState.EYE_HEIGHT : SelfState.EYE_HEIGHT_SNEAKING;
        return new double[]{self.baseX() - slack, self.baseY() + lowEye - slack, self.baseZ() - slack,
                self.baseX() + slack, self.baseY() + highEye + slack, self.baseZ() + slack};
    }

    /**
     * Every point the attacker's eye could have been at for {@code a}'s mouse-over, as the attack geometry took them
     * (the release's eye heights and movement threshold), written into {@code out} (min x, y, z, max x, y, z).
     * {@code omission} is {@link AttackResult#eyeSlack}, or 0 to take the reported position as exact.
     */
    public static double[] eyeBox(AttackResult a, double omission, double[] out) {
        double slack = omission + EYE_SLACK;
        out[0] = a.eyeX - slack;
        out[1] = a.eyeY + a.eyeLow - slack;
        out[2] = a.eyeZ - slack;
        out[3] = a.eyeX + slack;
        out[4] = a.eyeY + a.eyeHigh + slack;
        out[5] = a.eyeZ + slack;
        return out;
    }

    /** Each candidate box at which the client may have shown {@code target}, grown by its release's pick border. */
    public static double[][] targetBoxes(TrackedPlayer target, Aabb scratch, double border) {
        return targetBoxes(target, scratch, border, new double[target.branchCount() + 1][][]);
    }

    /**
     * As {@link #targetBoxes(TrackedPlayer, Aabb, double)}, into arrays reused per candidate count: {@code bySize} has
     * {@link TrackedPlayer#MAX_BRANCHES} + 1 slots and is filled on first use of each count.
     */
    public static double[][] targetBoxes(TrackedPlayer target, Aabb scratch, double border, double[][][] bySize) {
        int n = target.branchCount();
        double[][] targets = bySize[n];
        if (targets == null) {
            targets = new double[n][6];
            bySize[n] = targets;
        }
        for (int c = 0; c < n; c++) {
            target.branchBox(c, scratch).expand(target.branchRadius(c) + border + AttackGeometry.NUMERIC_SLACK);
            double[] t = targets[c];
            t[0] = scratch.minX;
            t[1] = scratch.minY;
            t[2] = scratch.minZ;
            t[3] = scratch.maxX;
            t[4] = scratch.maxY;
            t[5] = scratch.maxZ;
        }
        return targets;
    }
}
