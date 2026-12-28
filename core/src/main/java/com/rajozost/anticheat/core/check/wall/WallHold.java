package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sight.WallGeometry;

/** An attack whose wall stood on one drain, waiting for the drain that confirms it. Main thread only. */
final class WallHold {
    /** WallA, WallC or WallD (WallD's proofs count ray shapes: {@code BlockCache.shapes}). */
    final CheckType type;
    final WallQuery query;
    /** The eye box of the proofs. */
    final double[] eye;
    /** The look direction of each proof, or null for rotation-free ones (one per target candidate). */
    final double[][] dirs;
    final WallGeometry.Proof[] proofs;
    /** The mark queued on the drain after the first proof, or 0 until then. */
    long mark;

    WallHold(CheckType type, WallQuery query, double[] eye, double[][] dirs, WallGeometry.Proof[] proofs) {
        this.type = type;
        this.query = query;
        this.eye = eye;
        this.dirs = dirs;
        this.proofs = proofs;
    }
}
