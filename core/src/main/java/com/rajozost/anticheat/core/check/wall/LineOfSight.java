package com.rajozost.anticheat.core.check.wall;

/**
 * Rotation-free proofs that full blocks hide a target box from an eye box ({@link WallGeometry}), for checks outside
 * this package (InteractA). Main thread only, like the {@link BlockView} it reads.
 */
public final class LineOfSight {

    /** The walls that stop every line from the eye to the target: one solid layer per target part. */
    public static final class Proof {
        final WallGeometry.Proof proof;

        Proof(WallGeometry.Proof proof) {
            this.proof = proof;
        }

        /** The first wall, e.g. "x = 3" with its direction, for alerts. */
        public String describe() {
            return WallGeometry.describe(proof.codes[0]) + (proof.size > 1 ? " and " + (proof.size - 1)
                    + " more planes" : "");
        }
    }

    private LineOfSight() {
    }

    /**
     * Splits {@code target} into parts until each has a layer of solid blocks between it and every point of
     * {@code eye} ({@code minX, minY, minZ, maxX, maxY, maxZ}), or returns null.
     */
    public static Proof hiddenByBlocks(double[] eye, double[] target, BlockView blocks, long ackedSequence) {
        WallGeometry.Proof p = WallGeometry.prove(eye, target,
                (e, part) -> WallGeometry.blockingPlane(e, part, blocks, ackedSequence), true);
        return p == null ? null : new Proof(p);
    }

    /** True if every wall of {@code proof} is still solid. */
    public static boolean holds(double[] eye, Proof proof, BlockView blocks, long ackedSequence) {
        return WallGeometry.holds(eye, proof.proof, blocks, ackedSequence);
    }
}
