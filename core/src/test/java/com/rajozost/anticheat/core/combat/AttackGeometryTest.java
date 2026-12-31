package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AttackGeometryTest {

    /** Target 2.5 blocks straight ahead (+z, yaw 0), feet level with the attacker. */
    private static TrackedPlayer target() {
        return new TrackedPlayer(2, 0, 0, 80, 0);
    }

    private static PickView view(boolean exact, boolean sneaking, boolean sneakUncertain) {
        return new PickView().at(0.0D, 0.0D, 0.0D, exact).sneaking(sneaking, sneakUncertain);
    }

    private static AttackResult evaluate(float prevYaw, float prevPitch, float curYaw, float curPitch) {
        AttackResult r = new AttackResult();
        new AttackGeometry().evaluate(view(true, false, false).looking(prevYaw, prevPitch, curYaw, curPitch, prevYaw, prevPitch),
                target(), AttackResult.SURVIVAL_REACH, r);
        return r;
    }

    /**
     * Review 2026-12-06 (B2): the current yaw with the previous pitch is a rotation no client held. Head yaw 90
     * (vanilla) and current yaw 0 (mouse-delay fix), both with the live pitch -60, miss; only the mix would hit.
     */
    @Test
    void mixedRotationsAreNotTried() {
        AttackResult r = evaluate(90.0F, 0.0F, 0.0F, -60.0F);
        assertEquals(Double.POSITIVE_INFINITY, r.minRayDistance);
        assertTrue(r.requiredExpansion > 0.0D);
    }

    @Test
    void realRotationsStillHit() {
        assertTrue(evaluate(0.0F, -60.0F, 0.0F, 0.0F).minRayDistance <= AttackResult.SURVIVAL_REACH); // vanilla
        assertTrue(evaluate(90.0F, 0.0F, 0.0F, 0.0F).minRayDistance <= AttackResult.SURVIVAL_REACH); // delay fix
    }

    /**
     * Review 2026-12-20 (S1): the arrival-time and hit-point distances took the nearer of both eye heights even when the
     * sneak state was known. A target 3 blocks ahead and a block lower: the standing eye (1.62) is 0.02 farther from
     * its top edge than the sneaking one (1.54).
     */
    @Test
    void pointDistancesUseTheSneakStatesEye() {
        TrackedPlayer below = new TrackedPlayer(2, 0, -32, 96, 0);
        AttackGeometry g = new AttackGeometry();
        double standing = g.minPointDistance(view(true, false, false), below);
        double sneaking = g.minPointDistance(view(true, true, false), below);
        double either = g.minPointDistance(view(true, false, true), below);
        assertEquals(Math.hypot(2.6D, 1.62D - 0.9D), standing, 1.0e-3D);
        assertEquals(Math.hypot(2.6D, 1.54D - 0.9D), sneaking, 1.0e-3D);
        assertEquals(sneaking, either, 1.0e-12D);
        assertTrue(standing - sneaking > 0.015D);
        // The hit point on the top front edge of that box.
        double hitStanding = g.hitPoints().distance(view(true, false, false), below, 0.0F, 1.9F, -0.4F, 0.0D);
        double hitSneaking = g.hitPoints().distance(view(true, true, false), below, 0.0F, 1.9F, -0.4F, 0.0D);
        assertTrue(hitStanding - hitSneaking > 0.015D, hitStanding + " vs " + hitSneaking);
    }

    /** Review 2026-12-20 (S2): no client computes a hit point that is not a number; it is never within reach. */
    @Test
    void nonFiniteHitPointsAreInfinitelyFar() {
        AttackGeometry g = new AttackGeometry();
        assertEquals(Double.POSITIVE_INFINITY,
                g.hitPoints().distance(view(true, false, false), target(), Float.NaN, 1.0F, 0.0F, 0.0D));
        assertEquals(Double.POSITIVE_INFINITY, HitPoints.outside(0.0F, Float.NaN, 0.0F, 0.0D, 0.1D,
                Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT));
        assertEquals(Double.POSITIVE_INFINITY,
                HitPoints.outside(Float.POSITIVE_INFINITY, 1.0F, 0.0F, 0.0D, 0.1D,
                        Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT));
    }

    /** The look vectors of the last rotations are reused: a second attack's rotations never see the first's. */
    @Test
    void reusedLooksMatchAFreshGeometry() {
        AttackGeometry shared = new AttackGeometry();
        float[][] rotations = {{0.0F, 0.0F, 0.0F, 0.0F}, {90.0F, 0.0F, 0.0F, -60.0F}, {0.0F, 0.0F, 0.0F, 0.0F},
                {-0.0F, 0.0F, 0.0F, 0.0F}, {12.5F, 3.0F, 14.0F, 2.5F}};
        for (float[] rot : rotations) {
            AttackResult reused = new AttackResult();
            AttackResult fresh = new AttackResult();
            shared.evaluate(view(true, false, false).looking(rot[0], rot[1], rot[2], rot[3], rot[0], rot[1]),
                target(), AttackResult.SURVIVAL_REACH, reused);
            new AttackGeometry().evaluate(view(true, false, false).looking(rot[0], rot[1], rot[2], rot[3], rot[0], rot[1]),
                target(), AttackResult.SURVIVAL_REACH, fresh);
            assertEquals(fresh.minRayDistance, reused.minRayDistance);
            assertEquals(fresh.vanillaRayDistance, reused.vanillaRayDistance);
            assertEquals(fresh.requiredExpansion, reused.requiredExpansion);
            assertEquals(fresh.reachInterpretations, reused.reachInterpretations);
            assertEquals(fresh.combinations, reused.combinations);
        }
    }

    /** 2026-12-20: a box moved towards the attacker (box-moving reach) explains a point outside it on that side only. */
    @Test
    void movedEntryFindsTheMoveTowardsTheAttacker() {
        double half = 0.4 + 1e-5;
        // Attacker at +x: the point moved away from it (-x) re-enters the vanilla box after 0.14.
        assertEquals(0.14, HitPoints.movedEntry(0.54, 1.0, 0.1, -1, 0, 0, 0.0, 0.0, half, -0.1, 1.9), 1e-4);
        // Above the top: no horizontal move reaches it.
        assertEquals(Double.POSITIVE_INFINITY,
                HitPoints.movedEntry(0.2, 1.95, 0.0, -1, 0, 0, 0.1, 0.0, half, -0.1, 1.9));
        // Beside the box, at right angles to the move: only the direction slack reaches it, after out / slack.
        assertEquals(0.3, HitPoints.movedEntry(0.0, 1.0, 0.43, -1, 0, 0, 0.1, 0.0, half, -0.1, 1.9), 1e-3);
        // Behind the box (the side away from the attacker): never.
        assertEquals(Double.POSITIVE_INFINITY,
                HitPoints.movedEntry(-0.5, 1.0, 0.0, -1, 0, 0, 0.1, 0.0, half, -0.1, 1.9));
        assertEquals(0, HitPoints.outsideAxis(0.5F, 1.0F, 0.1F, 0.1, 0.3, 1.8));
        assertEquals(1, HitPoints.outsideAxis(0.1F, 1.95F, 0.1F, 0.1, 0.3, 1.8));
        assertEquals(2, HitPoints.outsideAxis(0.1F, 1.0F, -0.45F, 0.1, 0.3, 1.8));
    }
}
