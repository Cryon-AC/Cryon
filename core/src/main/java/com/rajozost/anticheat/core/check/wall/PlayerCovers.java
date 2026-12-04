package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;

import java.util.ArrayList;
import java.util.List;

/**
 * Other players as cover between an eye and a target box (WallB, InteractB). 1.8.9's {@code getMouseOver} picks the
 * entity whose box (grown by the collision border) the look ray enters before anything else it would select, so a
 * player that takes every line of sight from the eye to the target is what a vanilla client clicks instead.
 *
 * <p>The cover of a player is the part every candidate position shares: its boxes grown by the border, shrunk by each
 * candidate's radius and {@link AttackGeometry#NUMERIC_SLACK}. Players the client may not have, may have removed, or
 * may show elsewhere do not count: spawn not certainly processed, a destroy written, degraded tracking, possibly
 * ridden by the eye's owner, or reported by the platform as unreliable (dead, spectator, sleeping). The ray must enter
 * the cover at least {@link #GAP} before the target. Not thread-safe; one per check, on the network thread.
 */
public final class PlayerCovers {

    /** The ray must enter the cover at least this much earlier along the axis than the target. */
    static final double GAP = 1.0e-3D;
    /** Outcomes of {@link #hiddenBehind}; a cover's entity id (0 or more) means every line is covered. */
    public static final int PASS = -1;
    public static final int SKIP = -2;
    public static final int EYE_INSIDE = -3;

    private final Aabb box = new Aabb();
    private final List<double[]> covers = new ArrayList<>();
    private final List<TrackedPlayer> coverPlayers = new ArrayList<>();
    private final WallGeometry.Blocker blocker = this::cover;
    /** Reused cover boxes: {@link #covers} holds the first ones of a call. Grows to the most players seen at once. */
    private final List<double[]> corePool = new ArrayList<>();
    private final double[] span = new double[6];
    // The current collect call's arguments, read by the one reused visitor (no capturing lambda per call).
    private PlayerContext visitPlayer;
    private int visitExclude;
    private double[] visitEye;
    private EntityWallChecks.Occluders visitOccluders;
    private long visitAcked;
    private boolean visitInside;
    private final java.util.function.Consumer<TrackedPlayer> visitor = this::visit;

    /**
     * The entity id of a player that takes every line of sight from {@code eye} to every box of {@code targets} first,
     * else {@link #PASS} (some line is open), {@link #SKIP} (no player in between, or {@code entityNearEye}) or
     * {@link #EYE_INSIDE} (the eye may be inside some player's box). {@code excludeId} is the target's own entity id,
     * or -1 for a block.
     */
    public int hiddenBehind(PlayerContext player, int excludeId, double[] eye, double[][] targets,
                            EntityWallChecks.Occluders occluders, boolean askEntityNearEye) {
        // Everything between the eye and the target's candidates.
        double[] span = this.span;
        System.arraycopy(eye, 0, span, 0, 6);
        for (double[] t : targets) {
            for (int axis = 0; axis < 3; axis++) {
                span[axis] = Math.min(span[axis], t[axis]);
                span[axis + 3] = Math.max(span[axis + 3], t[axis + 3]);
            }
        }
        if (!collect(player, excludeId, eye, span, occluders)) {
            return EYE_INSIDE;
        }
        if (covers.isEmpty() || (askEntityNearEye && occluders.otherEntityNearEye())) {
            return SKIP;
        }
        int coverIndex = -1;
        for (double[] t : targets) {
            WallGeometry.Proof proof = WallGeometry.prove(eye, t, blocker, false);
            if (proof == null) {
                return PASS;
            }
            coverIndex = (int) proof.codes[0];
        }
        return coverPlayers.get(coverIndex).entityId();
    }

    /**
     * Fills {@link #covers} with the box every candidate position of each other player shares, for players that may
     * stand between the eye and the target. False if the eye may be inside some player's box.
     */
    private boolean collect(PlayerContext player, int excludeId, double[] eye, double[] span,
                            EntityWallChecks.Occluders occluders) {
        covers.clear();
        coverPlayers.clear();
        visitPlayer = player;
        visitExclude = excludeId;
        visitEye = eye;
        visitOccluders = occluders;
        visitAcked = player.latency().ackedSequence();
        visitInside = false;
        player.entities().forEach(visitor);
        visitPlayer = null;
        visitEye = null;
        visitOccluders = null;
        return !visitInside;
    }

    private void visit(TrackedPlayer p) {
        if (visitInside) {
            return;
        }
        double[] eye = visitEye;
        int used = covers.size();
        double[] core;
        if (used < corePool.size()) {
            core = corePool.get(used);
        } else {
            core = new double[6];
            corePool.add(core);
        }
        core[0] = Double.NEGATIVE_INFINITY;
        core[1] = Double.NEGATIVE_INFINITY;
        core[2] = Double.NEGATIVE_INFINITY;
        core[3] = Double.POSITIVE_INFINITY;
        core[4] = Double.POSITIVE_INFINITY;
        core[5] = Double.POSITIVE_INFINITY;
        for (int c = 0; c < p.branchCount(); c++) {
            double r = p.branchRadius(c);
            // Any box the client may show, whether or not it has the entity: the eye must be outside all.
            p.branchBox(c, box).expand(r + Aabb.COLLISION_BORDER + AttackGeometry.NUMERIC_SLACK);
            if (overlaps(eye, box)) {
                visitInside = true;
                return;
            }
            p.branchBox(c, box).expand(Aabb.COLLISION_BORDER - r - AttackGeometry.NUMERIC_SLACK);
            core[0] = Math.max(core[0], box.minX);
            core[1] = Math.max(core[1], box.minY);
            core[2] = Math.max(core[2], box.minZ);
            core[3] = Math.min(core[3], box.maxX);
            core[4] = Math.min(core[4], box.maxY);
            core[5] = Math.min(core[5], box.maxZ);
        }
        int id = p.entityId();
        if (id == visitExclude || p.branchCount() == 0 || !p.spawnedOnClient(visitAcked) || p.destroyWritten()
                || p.degraded() || visitPlayer.riding().possiblyRiding(id, visitAcked)
                || visitOccluders.unreliable(id)) {
            return;
        }
        for (int axis = 0; axis < 3; axis++) {
            if (core[axis] >= core[axis + 3] || core[axis + 3] <= span[axis] || core[axis] >= span[axis + 3]) {
                return;
            }
        }
        covers.add(core);
        coverPlayers.add(p);
    }

    private static boolean overlaps(double[] eye, Aabb b) {
        return eye[0] <= b.maxX && eye[3] >= b.minX && eye[1] <= b.maxY && eye[4] >= b.minY
                && eye[2] <= b.maxZ && eye[5] >= b.minZ;
    }

    /** Index of a cover that takes every line from the eye to {@code part} before it, or {@link WallGeometry#NONE}. */
    private long cover(double[] eye, double[] part) {
        for (int i = 0; i < covers.size(); i++) {
            double[] o = covers.get(i);
            for (int axis = 0; axis < 3; axis++) {
                // Eye before the plane, part after it: the plane anywhere in the cover between them.
                double low = Math.max(eye[axis + 3], o[axis]);
                double high = Math.min(part[axis] - GAP, o[axis + 3]);
                if (low <= high && (WallGeometry.crossesInside(eye, part, axis, low, o)
                        || WallGeometry.crossesInside(eye, part, axis, high, o))) {
                    return i;
                }
                // Part before the plane, eye after it.
                low = Math.max(part[axis + 3] + GAP, o[axis]);
                high = Math.min(eye[axis], o[axis + 3]);
                if (low <= high && (WallGeometry.crossesInside(eye, part, axis, high, o)
                        || WallGeometry.crossesInside(eye, part, axis, low, o))) {
                    return i;
                }
            }
        }
        return WallGeometry.NONE;
    }
}
