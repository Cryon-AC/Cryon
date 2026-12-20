package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The release's facts in {@link AttackGeometry} (docs/CLIENT-1.9.md); 1.8 keeps its own. */
class AttackGeometryVersionTest {

    private static final int V1_8 = 47;
    private static final int V1_9 = 107;
    private static final int V1_12_2 = 340;
    private static final int V1_13_2 = 404;
    private static final int V1_14_4 = 498;
    private static final int V1_18_1 = 757;
    private static final int V1_21_4 = 769;

    /** Attacker eye base at the origin, target feet at (x, y, z) in 1/32 blocks. */
    private static AttackResult evaluate(int protocol, int x, int y, int z, boolean sneaking, boolean exact,
                                         float prevYaw, float prevPitch, float curYaw, float curPitch) {
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(protocol, true);
        geometry.setPose(false, false);
        AttackResult r = new AttackResult();
        geometry.evaluate(0.0D, 0.0D, 0.0D, exact, sneaking, false, prevYaw, prevPitch, curYaw, curPitch, prevYaw,
                prevPitch, new TrackedPlayer(2, x, y, z, 0), AttackResult.SURVIVAL_REACH, r);
        return r;
    }

    private static AttackResult ahead(int protocol, int x, int z) {
        return evaluate(protocol, x, 0, z, false, true, 0F, 0F, 0F, 0F);
    }

    /**
     * Box edge 0.04 beside the ray: inside 1.8's 0.1 border, a miss for 1.9+ (pick radius 0). A 1.9 eye is never exact
     * (idle ticks), so its box grows by the 0.03 omission.
     */
    @Test
    void onlyOldClientsHitTheBorder() {
        int x = 11; // feet at 0.34375, box from 0.04375
        assertEquals(0.0D, ahead(V1_8, x, 80).requiredExpansion);
        assertEquals(Double.POSITIVE_INFINITY, ahead(V1_9, x, 80).minRayDistance);
        assertEquals(0.04375D - 0.03D, ahead(V1_9, x, 80).requiredExpansion, 2.0e-4D);
        assertEquals(0.04375D, ahead(V1_21_4, x, 80).requiredExpansion, 2.0e-4D);
    }

    /** Front face at 3.04375: 2.94375 with 1.8's border, beyond reach without it. */
    @Test
    void reachIsMeasuredToTheReleasesBox() {
        int z = 107; // feet at 3.34375
        assertEquals(2.94375D, ahead(V1_8, 0, z).minRayDistance, 1.0e-5D);
        assertEquals(3.04375D, ahead(V1_21_4, 0, z).minRayDistance, 1.0e-5D);
        assertTrue(ahead(V1_21_4, 0, z).reachExpansion > 0.04D);
        assertEquals(0.0D, ahead(V1_8, 0, z).reachExpansion);
    }

    /**
     * Target 1.5 below and 2.5 ahead: the sneaking eye is 1.54 up to 1.13, the crouching pose's 1.27 from 1.14 (both
     * skip idle ticks: less the 0.03 omission).
     */
    @Test
    void crouchingEyeFrom114() {
        double top = -1.5D + 1.8D;
        double front = 2.5D - 0.3D;
        assertEquals(Math.hypot(front, SelfState.EYE_HEIGHT_SNEAKING - top) - 0.03D,
                evaluate(V1_13_2, 0, -48, 80, true, true, 0F, 30F, 0F, 30F).minPointDistance, 1.0e-6D);
        assertEquals(Math.hypot(front, (double) 1.27F - top) - 0.03D,
                evaluate(V1_14_4, 0, -48, 80, true, true, 0F, 30F, 0F, 30F).minPointDistance, 1.0e-6D);
    }

    /** A 1.13+ client that may sprint may swim (eye 0.4); a 1.14+ one that may fly may stand while shift is down. */
    @Test
    void swimmingAndFlyingPoses() {
        TrackedPlayer below = new TrackedPlayer(2, 0, -64, 80, 0); // top at -0.2
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_4, true);
        geometry.setPose(false, false);
        double standing = geometry.minPointDistance(0.0D, 0.0D, 0.0D, true, false, false, below);
        geometry.setPose(true, false);
        double swimming = geometry.minPointDistance(0.0D, 0.0D, 0.0D, true, false, false, below);
        assertEquals(Math.hypot(2.2D, (double) 0.4F + 0.2D), swimming, 1.0e-5D);
        assertTrue(swimming < standing);

        // 1.12.2 cannot swim: sprinting changes nothing.
        geometry.setVersion(V1_12_2, true);
        geometry.setPose(true, false);
        double sprinting = geometry.minPointDistance(0.0D, 0.0D, 0.0D, true, false, false, below);
        assertEquals(standing(geometry, below), sprinting, 0.0D);

        AttackResult crouched = new AttackResult();
        AttackResult flying = new AttackResult();
        geometry.setVersion(V1_21_4, true);
        geometry.setPose(false, false);
        geometry.evaluate(0.0D, 0.0D, 0.0D, true, true, false, 0F, 0F, 0F, 0F, 0F, 0F,
                new TrackedPlayer(2, 0, 64, 80, 0), AttackResult.SURVIVAL_REACH, crouched);
        geometry.setPose(false, true);
        geometry.evaluate(0.0D, 0.0D, 0.0D, true, true, false, 0F, 0F, 0F, 0F, 0F, 0F,
                new TrackedPlayer(2, 0, 64, 80, 0), AttackResult.SURVIVAL_REACH, flying);
        // Target from 2.0 up: the crouching eye (1.27) looks under it, the standing one (1.62) too, but closer.
        assertTrue(flying.minPointDistance < crouched.minPointDistance);
    }

    private static double standing(AttackGeometry geometry, TrackedPlayer target) {
        geometry.setPose(false, false);
        return geometry.minPointDistance(0.0D, 0.0D, 0.0D, true, false, false, target);
    }

    /**
     * Previous yaw 0 on the target, current yaw 90 away from it: 1.8 and 1.9-1.10 aim with the head yaw (the previous),
     * 1.11+ with the current rotation. 1.11-1.21.1 may have attacked in a tick without a flying packet, aimed with the
     * previous rotation whole; 1.21.2+ end every tick with one.
     */
    @Test
    void pickRotationPerRelease() {
        assertTrue(evaluate(V1_8, 0, 0, 80, false, true, 0F, 0F, 90F, 0F).minRayDistance < 3.0D);
        assertTrue(evaluate(V1_9, 0, 0, 80, false, true, 0F, 0F, 90F, 0F).minRayDistance < 3.0D);
        assertTrue(evaluate(V1_12_2, 0, 0, 80, false, true, 0F, 0F, 90F, 0F).minRayDistance < 3.0D);
        assertEquals(Double.POSITIVE_INFINITY,
                evaluate(V1_21_4, 0, 0, 80, false, true, 0F, 0F, 90F, 0F).minRayDistance);
        assertTrue(evaluate(V1_21_4, 0, 0, 80, false, true, 90F, 0F, 0F, 0F).minRayDistance < 3.0D);
        // 1.8: never the previous pitch (mixedRotationsAreNotTried); 1.12.2 may hold the previous rotation whole.
        assertEquals(Double.POSITIVE_INFINITY,
                evaluate(V1_8, 0, 0, 80, false, true, 0F, 0F, 90F, -60F).minRayDistance);
        assertTrue(evaluate(V1_12_2, 0, 0, 80, false, true, 0F, 0F, 90F, -60F).minRayDistance < 3.0D);
    }

    /** 1.9-1.21.1 eyes are never exact; an omitted position is within 0.03 up to 1.18.1, 2.0E-4 from 1.18.2. */
    @Test
    void omissionPerRelease() {
        assertFalse(ahead(V1_8, 0, 80).attackerPositionApproximate);
        assertTrue(ahead(V1_12_2, 0, 80).attackerPositionApproximate);
        assertFalse(ahead(V1_21_4, 0, 80).attackerPositionApproximate);
        int z = 107;
        assertEquals(3.04375D - 0.03D,
                evaluate(V1_18_1, 0, 0, z, false, true, 0F, 0F, 0F, 0F).minRayDistance, 1.0e-5D);
        assertEquals(3.04375D - 2.0E-4D,
                evaluate(V1_21_4, 0, 0, z, false, false, 0F, 0F, 0F, 0F).minRayDistance, 1.0e-5D);
    }

    @Test
    void hitPointOutsideTheReleasesBox() {
        assertEquals(0.0D, AttackGeometry.hitPointOutsidePlayerBox(0.35F, 1.0F, 0.0F, (double) 0.1F,
                Aabb.PLAYER_HEIGHT));
        assertEquals(0.05D, AttackGeometry.hitPointOutsidePlayerBox(0.35F, 1.0F, 0.0F, 0.0D, Aabb.PLAYER_HEIGHT),
                1.0e-4D);
    }
}
