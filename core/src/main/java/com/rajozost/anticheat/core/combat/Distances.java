package com.rajozost.anticheat.core.combat;

/** What {@link AttackGeometry} measured from some of the eyes the client may have had ({@link AttackResult#standUp}). */
final class Distances {

    double ray;
    double point;
    double expansion;
    double reachExpansion;
    private double vanillaRay;
    private double freshRay;
    private double freshPoint;

    /** The eyes measured so far; no fresh view yet. */
    void keep(AttackResult r) {
        ray = r.minRayDistance;
        vanillaRay = r.vanillaRayDistance;
        point = r.minPointDistance;
        expansion = r.requiredExpansion;
        reachExpansion = r.reachExpansion;
        fresh(Double.NaN, Double.NaN);
    }

    void fresh(double ray, double point) {
        freshRay = ray;
        freshPoint = point;
    }

    /** The nearest of these and {@code r}'s, which has no fresh view of its own. */
    void nearer(AttackResult r) {
        ray = Math.min(ray, r.minRayDistance);
        vanillaRay = Math.min(vanillaRay, r.vanillaRayDistance);
        point = Math.min(point, r.minPointDistance);
        expansion = Math.min(expansion, r.requiredExpansion);
        reachExpansion = Math.min(reachExpansion, r.reachExpansion);
        // No fresh view (NaN) stays none.
        fresh(Math.min(freshRay, r.minRayDistance), Math.min(freshPoint, r.minPointDistance));
    }

    void restore(AttackResult r) {
        r.minRayDistance = ray;
        r.vanillaRayDistance = vanillaRay;
        r.minPointDistance = point;
        r.requiredExpansion = expansion;
        r.reachExpansion = reachExpansion;
        r.freshRayDistance = freshRay;
        r.freshPointDistance = freshPoint;
    }

    void copyFrom(Distances d) {
        ray = d.ray;
        vanillaRay = d.vanillaRay;
        point = d.point;
        expansion = d.expansion;
        reachExpansion = d.reachExpansion;
        fresh(d.freshRay, d.freshPoint);
    }
}
