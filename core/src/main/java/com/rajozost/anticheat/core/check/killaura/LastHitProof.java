package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.wall.AttackBoxes;
import com.rajozost.anticheat.core.check.wall.AttackLooks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.PlayerCovers;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;

/**
 * Whether a vanilla client can have picked the copy of a guard: against every position it may show the copy and the guard
 * at, from every eye it may have, and along every look of the tick once that is known.
 */
final class LastHitProof {

    private final EntityWallChecks.Occluders occluders;
    private final PlayerCovers covers = new PlayerCovers();
    private final AttackLooks looks = new AttackLooks();
    private final Aabb box = new Aabb();
    private final double[] eye = new double[6];
    /** What every box the client may show the guard at shares. */
    private final double[] cover = new double[6];
    private int coveredBy;

    LastHitProof(EntityWallChecks.Occluders occluders) {
        this.occluders = occluders;
    }

    /** The entity id of the player in front, after {@link LastHitVerdict#HIDDEN} or {@link LastHitVerdict#AIMED}. */
    int coveredBy() {
        return coveredBy;
    }

    /** {@link LastHitVerdict#HIDDEN} if no look can pick the copy, else OPEN, or UNJUDGED where that cannot be told. */
    LastHitVerdict anyLook(PlayerContext player, TrackedPlayer copy, int guardId, AttackResult pick) {
        return anyLook(player, copy, guardId, pick, AttackBoxes.targetBoxes(copy, box, pick.targetBorder()));
    }

    /** As {@link #anyLook}, with the looks of the hit's tick. */
    LastHitVerdict tickLook(PlayerContext player, TrackedPlayer copy, int guardId, AttackResult pick) {
        double[][] targets = AttackBoxes.targetBoxes(copy, box, pick.targetBorder());
        LastHitVerdict verdict = anyLook(player, copy, guardId, pick, targets);
        if (verdict != LastHitVerdict.OPEN) {
            return verdict;
        }
        looks.fill(pick);
        int outcome = looks.coveredAlong(covers, eye, targets, pick.lookLimit() + AttackGeometry.NUMERIC_SLACK);
        if (outcome == PlayerCovers.PASS) {
            return LastHitVerdict.OPEN;
        }
        coveredBy = outcome;
        return outcome == PlayerCovers.NOT_AIMED ? LastHitVerdict.MISSED : LastHitVerdict.AIMED;
    }

    private LastHitVerdict anyLook(PlayerContext player, TrackedPlayer copy, int guardId, AttackResult pick,
                                   double[][] targets) {
        covers.setPick(pick);
        AttackBoxes.eyeBox(pick, pick.eyeSlack, eye);
        int outcome = behindGuard(player, guardId, pick, targets);
        if (outcome == PlayerCovers.PASS) {
            // Another player, or the guard along one axis, may still take every line; also fills the covers.
            outcome = covers.hiddenBehind(player, copy.entityId(), eye, targets, occluders, true);
        }
        if (outcome == PlayerCovers.PASS) {
            return LastHitVerdict.OPEN;
        }
        if (outcome < 0) {
            return LastHitVerdict.UNJUDGED;
        }
        coveredBy = outcome;
        return LastHitVerdict.HIDDEN;
    }

    /**
     * {@code guardId} if the guard takes every line from {@link #eye} to every box of {@code targets} first, whatever the
     * angle (WallB's planes need a gap along an axis, which a copy half a block behind does not leave), {@link
     * PlayerCovers#EYE_INSIDE}, or {@link PlayerCovers#PASS}. For a target point t the eyes that see it through the convex
     * {@link #cover} form a convex set, and for an eye the points it covers do too: the corners of both boxes prove all of
     * them.
     */
    private int behindGuard(PlayerContext player, int guardId, AttackResult pick, double[][] targets) {
        TrackedPlayer guard = player.entities().get(guardId);
        long acked = player.latency().ackedSequence();
        if (pick.itemPick || guard == null || guard.branchCount() == 0 || !guard.spawnedOnClient(acked)
                || guard.destroyWritten() || guard.degraded() || player.riding().possiblyRiding(guardId, acked)
                || occluders.unreliable(guardId)) {
            return PlayerCovers.PASS;
        }
        if (!shareCover(guard, pick.pickBorder)) {
            return PlayerCovers.EYE_INSIDE;
        }
        for (int axis = 0; axis < 3; axis++) {
            if (cover[axis] >= cover[axis + 3]) {
                return PlayerCovers.PASS;
            }
        }
        for (double[] target : targets) {
            for (int corners = 0; corners < 64; corners++) {
                if (!crossesCover(target, corners)) {
                    return PlayerCovers.PASS;
                }
            }
        }
        return guardId;
    }

    /** Fills {@link #cover}; false if the eye may be inside the guard. */
    private boolean shareCover(TrackedPlayer guard, double border) {
        for (int axis = 0; axis < 3; axis++) {
            cover[axis] = Double.NEGATIVE_INFINITY;
            cover[axis + 3] = Double.POSITIVE_INFINITY;
        }
        for (int b = 0; b < guard.branchCount(); b++) {
            double r = guard.branchRadius(b);
            guard.branchBox(b, box).expand(r + border + AttackGeometry.NUMERIC_SLACK);
            if (eye[0] <= box.maxX && eye[3] >= box.minX && eye[1] <= box.maxY && eye[4] >= box.minY
                    && eye[2] <= box.maxZ && eye[5] >= box.minZ) {
                return false;
            }
            guard.certainBox(b, box).expand(border - r - AttackGeometry.NUMERIC_SLACK);
            cover[0] = Math.max(cover[0], box.minX);
            cover[1] = Math.max(cover[1], box.minY);
            cover[2] = Math.max(cover[2], box.minZ);
            cover[3] = Math.min(cover[3], box.maxX);
            cover[4] = Math.min(cover[4], box.maxY);
            cover[5] = Math.min(cover[5], box.maxZ);
        }
        return true;
    }

    /** Whether the line between a corner of the eye box and one of {@code target} (three bits each) meets the cover. */
    private boolean crossesCover(double[] target, int corners) {
        double lo = 0.0D;
        double hi = 1.0D;
        for (int axis = 0; axis < 3; axis++) {
            double from = eye[(corners >> axis & 1) == 0 ? axis : axis + 3];
            double way = target[(corners >> axis + 3 & 1) == 0 ? axis : axis + 3] - from;
            if (Math.abs(way) < 1.0E-12D) {
                if (from < cover[axis] || from > cover[axis + 3]) {
                    return false;
                }
                continue;
            }
            double a = (cover[axis] - from) / way;
            double b = (cover[axis + 3] - from) / way;
            lo = Math.max(lo, Math.min(a, b));
            hi = Math.min(hi, Math.max(a, b));
        }
        return lo <= hi;
    }
}
