package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.sight.AttackLooks;
import com.rajozost.anticheat.core.sight.BlockView;
import com.rajozost.anticheat.core.sight.BlockWalls;
import com.rajozost.anticheat.core.sight.WallGeometry;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;

import java.util.ArrayList;

/**
 * WallA's and WallC's proof for one attack: every line of sight, or every ray along the look, ends in a wall. Main
 * thread.
 */
final class WallProofs {

    /** No look direction reaches a target candidate (ReachA's or HitboxA's attack): WallC does not judge it. */
    static final int NOT_AIMED = 0;
    /** Some line or ray is open, or creative's block trace may end before the wall. */
    static final int OPEN = 1;
    static final int PROVEN = 2;
    /**
     * How far 1.8.9 traces blocks for the mouse-over in creative ({@code PlayerControllerMP.getBlockReachDistance}).
     * Survival's 4.5 lies beyond its 3.0 entity reach, so there every wall in front of a reachable target counts.
     */
    static final double CREATIVE_BLOCK_REACH = 5.0D;
    /** Where {@link #openLine}'s second line meets the target, as a share of its height. */
    private static final double OPEN_LINE_TOP = 0.9D;

    /** What the last {@link #prove} returned. */
    private int result;
    /** The last proofs, the look direction of each (WallC), and the eye box. */
    private final ArrayList<WallGeometry.Proof> proofs = new ArrayList<>();
    private final ArrayList<double[]> proofDirs = new ArrayList<>();
    private final double[] beamEye = new double[6];
    private final WallGeometry.Scratch splits = new WallGeometry.Scratch();
    private final BlockWalls walls = new BlockWalls();
    private final Aabb beamBox = new Aabb();

    /**
     * {@link #PROVEN}, {@link #OPEN} or {@link #NOT_AIMED} for {@code q}'s lines of sight, or {@code aimed} for its
     * looks; the proofs stay until {@link #drop}.
     */
    int prove(WallQuery q, BlockView view, boolean aimed) {
        drop();
        try {
            return result = aimed ? raysStopped(q, view) : linesStopped(q, view);
        } finally {
            walls.set(null, null, 0L);
        }
    }

    /** WallA's walls for every target candidate into {@link #proofs}. */
    private int linesStopped(WallQuery q, BlockView view) {
        walls.set(null, view, q.ackedSequence);
        for (double[] target : q.targets) {
            if (tooFar(q, q.eye, target) || openLine(q.eye, target)) {
                return OPEN;
            }
        }
        for (double[] target : q.targets) {
            if (!stopped(q.eye, target)) {
                return OPEN;
            }
        }
        return PROVEN;
    }

    /**
     * WallC: every look direction and target candidate whose rays reach the target within reach needs its own proof,
     * into {@link #proofs} and {@link #proofDirs}, from {@link #beamEye}.
     */
    private int raysStopped(WallQuery q, BlockView view) {
        double[] eye = AttackLooks.beamEye(q.eye, q.targets, beamEye);
        double reach = q.reach + AttackGeometry.NUMERIC_SLACK;
        for (double[] dir : q.looks) {
            walls.set(dir, view, q.ackedSequence);
            for (double[] target : q.targets) {
                if (!WallGeometry.reaches(eye, target, dir, reach, beamBox)) {
                    continue;
                }
                if (tooFar(q, eye, target) || openRay(eye, target, dir, reach) || !stopped(eye, target)) {
                    return OPEN;
                }
                proofDirs.add(dir);
            }
        }
        return proofs.isEmpty() ? NOT_AIMED : PROVEN;
    }

    private boolean stopped(double[] eye, double[] target) {
        WallGeometry.Proof proof = WallGeometry.prove(eye, target, walls, true, splits);
        return proof != null && proofs.add(proof);
    }

    /** Creative: the client's block trace may have ended before the wall. */
    private static boolean tooFar(WallQuery q, double[] eye, double[] target) {
        return q.creative && WallGeometry.maxDistance(eye, target) >= CREATIVE_BLOCK_REACH;
    }

    /**
     * True if a line from the eye box's centre to the target's middle or near its top meets nothing the proofs count
     * ({@link BlockWalls#clear}): then no proof exists, and the search is skipped. Most attacks see their target.
     */
    private boolean openLine(double[] eye, double[] target) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        double tx = (target[0] + target[3]) * 0.5D;
        double tz = (target[2] + target[5]) * 0.5D;
        return walls.clear(ex, ey, ez, tx, (target[1] + target[4]) * 0.5D, tz)
                || walls.clear(ex, ey, ez, tx, target[1] + OPEN_LINE_TOP * (target[4] - target[1]), tz);
    }

    /**
     * True if the ray along {@code dir} from the eye box's centre enters {@code target} within {@code reach} and meets
     * nothing the proofs count on the way ({@link BlockWalls#clear}): then no beam proof exists.
     */
    private boolean openRay(double[] eye, double[] target, double[] dir, double reach) {
        double ex = (eye[0] + eye[3]) * 0.5D;
        double ey = (eye[1] + eye[4]) * 0.5D;
        double ez = (eye[2] + eye[5]) * 0.5D;
        beamBox.set(target[0], target[1], target[2], target[3], target[4], target[5]);
        double t = Intersections.rayEntryDistance(ex, ey, ez, dir[0], dir[1], dir[2], beamBox);
        return t <= reach && walls.clear(ex, ey, ez, ex + dir[0] * t, ey + dir[1] * t, ez + dir[2] * t);
    }

    /** Lets the last attack's proofs go: up to 32 candidates times 64 parts a look, else held until the next attack. */
    void drop() {
        proofs.clear();
        proofDirs.clear();
    }

    /** What the last {@link #prove} returned. */
    int result() {
        return result;
    }

    /** The last proofs, held for a later drain. */
    WallHold hold(CheckType type, WallQuery q, boolean aimed) {
        return new WallHold(type, q, aimed ? beamEye.clone() : q.eye, aimed ? proofDirs.toArray(new double[0][]) : null,
                proofs.toArray(new WallGeometry.Proof[0]));
    }

    /** True if every wall of {@code h} still stands in {@code view}. */
    boolean stands(WallHold h, BlockView view) {
        boolean stands = true;
        for (int i = 0; i < h.proofs.length && stands; i++) {
            double[] dir = h.dirs == null ? null : h.dirs[i];
            stands = walls.set(dir, view, h.query.ackedSequence).holds(h.eye, h.proofs[i]);
        }
        walls.set(null, null, 0L);
        return stands;
    }
}
