package com.rajozost.anticheat.core.combat;

import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.core.latency.SyncedValue;
import com.rajozost.anticheat.core.self.SelfState;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.SwimPose;
import org.junit.jupiter.api.Test;

import java.util.Random;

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
    private static final int V1_21_11 = 774;

    /** Attacker eye base at the origin, target feet at (x, y, z) in 1/32 blocks. */
    private static PickView view(boolean exact, boolean sneaking, boolean sneakUncertain) {
        return new PickView().at(0.0D, 0.0D, 0.0D, exact).sneaking(sneaking, sneakUncertain);
    }

    private static AttackResult evaluate(int protocol, int x, int y, int z, boolean sneaking, boolean exact,
                                         float prevYaw, float prevPitch, float curYaw, float curPitch) {
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(protocol, true);
        geometry.eyes().setPose(false, false);
        AttackResult r = new AttackResult();
        geometry.evaluate(view(exact, sneaking, false).looking(prevYaw, prevPitch, curYaw, curPitch, prevYaw, prevPitch),
                new TrackedPlayer(2, x, y, z, 0), AttackResult.SURVIVAL_REACH, r);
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
                evaluate(V1_13_2, 0, -48, 80, true, true, 0F, 30F, 0F, 30F).minPointDistance, 1.0e-5D);
        assertEquals(Math.hypot(front, (double) 1.27F - top) - 0.03D,
                evaluate(V1_14_4, 0, -48, 80, true, true, 0F, 30F, 0F, 30F).minPointDistance, 1.0e-5D);
    }

    /** A 1.13+ client that may sprint may swim (eye 0.4); a 1.14+ one that may fly may stand while shift is down. */
    @Test
    void swimmingAndFlyingPoses() {
        TrackedPlayer below = new TrackedPlayer(2, 0, -64, 80, 0); // top at -0.2
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_4, true);
        geometry.eyes().setPose(false, false);
        double standing = geometry.minPointDistance(view(true, false, false), below);
        geometry.eyes().setPose(true, false);
        double swimming = geometry.minPointDistance(view(true, false, false), below);
        assertEquals(Math.hypot(2.2D, (double) 0.4F + 0.2D), swimming, 1.0e-5D);
        assertTrue(swimming < standing);

        // 1.12.2 cannot swim: sprinting changes nothing.
        geometry.setVersion(V1_12_2, true);
        geometry.eyes().setPose(true, false);
        double sprinting = geometry.minPointDistance(view(true, false, false), below);
        assertEquals(standing(geometry, below), sprinting, 0.0D);

        AttackResult crouched = new AttackResult();
        AttackResult flying = new AttackResult();
        geometry.setVersion(V1_21_4, true);
        geometry.eyes().setPose(false, false);
        geometry.evaluate(view(true, true, false).looking(0F, 0F, 0F, 0F, 0F, 0F),
                new TrackedPlayer(2, 0, 64, 80, 0), AttackResult.SURVIVAL_REACH, crouched);
        geometry.eyes().setPose(false, true);
        geometry.evaluate(view(true, true, false).looking(0F, 0F, 0F, 0F, 0F, 0F),
                new TrackedPlayer(2, 0, 64, 80, 0), AttackResult.SURVIVAL_REACH, flying);
        // Target from 2.0 up: the crouching eye (1.27) looks under it, the standing one (1.62) too, but closer.
        assertTrue(flying.minPointDistance < crouched.minPointDistance);
    }

    /**
     * While a modern server changes the client's {@code scale}, it has one or the other: every pose measures as the closer
     * of the two alone, and no eye of one pose counts as another's.
     */
    @Test
    void twoScalesMeasureAsTheCloserOfEach() {
        Random random = new Random(7);
        double[] eyes = new double[EyeHeights.MAX];
        int lower = 0;
        for (int i = 0; i < 20000; i++) {
            int protocol = i % 2 == 0 ? V1_21_4 : V1_21_11;
            double scale = 0.5D + random.nextInt(4) * 0.5D;
            boolean sneaking = random.nextInt(3) == 0;
            boolean sprint = !sneaking && random.nextBoolean();
            boolean known = random.nextInt(4) != 0;
            float pitch = random.nextFloat() * 180F - 90F;
            float yaw = random.nextFloat() * 40F - 20F;
            TrackedPlayer target = new TrackedPlayer(2, random.nextInt(33) - 16, random.nextInt(193) - 96,
                    40 + random.nextInt(80), 0);
            SyncedValue one = new SyncedValue(1.0D);
            SyncedValue other = new SyncedValue(scale);
            SyncedValue both = new SyncedValue(1.0D);
            both.set(scale, 5L);
            for (int lowest = SwimPose.OWN; lowest <= SwimPose.LYING; lowest++) {
                AttackResult a = scaled(protocol, one, sneaking, sprint, known, yaw, pitch, target);
                AttackResult b = scaled(protocol, other, sneaking, sprint, known, yaw, pitch, target);
                AttackResult r = scaled(protocol, both, sneaking, sprint, known, yaw, pitch, target);
                String what = protocol + ", scale " + scale + ", down to " + lowest;
                assertEquals(Math.min(a.eyeLow, b.eyeLow), r.eyeLow, what);
                assertEquals(Math.max(a.eyeHigh, b.eyeHigh), r.eyeHigh, what);
                assertEquals(Math.min(a.eyeLowUpright, b.eyeLowUpright), r.eyeLowUpright, what);
                assertEquals(Math.min(a.eyeLowest, b.eyeLowest), r.eyeLowest, what);
                a.standUp(lowest);
                b.standUp(lowest);
                r.standUp(lowest);
                double closer = Math.min(a.minRayDistance, b.minRayDistance);
                if (closer > AttackResult.SURVIVAL_REACH || lowest == SwimPose.OWN) {
                    // Within reach one of the two alone was not asked for its lower eyes.
                    assertEquals(closer, r.minRayDistance, what);
                } else {
                    assertTrue(r.minRayDistance <= AttackResult.SURVIVAL_REACH, what);
                    lower += lowest == SwimPose.CROUCHED ? 1 : 0;
                }
            }
        }
        assertTrue(lower > 100, "hits in reach " + lower);
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_4, true);
        geometry.eyes().setPose(true, true);
        SyncedValue many = new SyncedValue(1.0D);
        for (int i = 0; i < 40; i++) {
            many.set(1.0D + i * 0.1D, i);
        }
        geometry.eyes().setScale(many);
        assertTrue(geometry.eyes().copy(true, true, eyes) > 3);
    }

    private static AttackResult scaled(int protocol, SyncedValue scale, boolean sneaking, boolean sprint, boolean known,
                                       float yaw, float pitch, TrackedPlayer target) {
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(protocol, true);
        geometry.eyes().setPose(sprint, false);
        geometry.eyes().setWorldKnown(known);
        geometry.eyes().setScale(scale);
        AttackResult r = new AttackResult();
        geometry.evaluate(view(true, sneaking, false).looking(yaw, pitch, yaw, pitch, yaw, pitch),
                target,
                AttackResult.SURVIVAL_REACH, r);
        return r;
    }

    private static double standing(AttackGeometry geometry, TrackedPlayer target) {
        geometry.eyes().setPose(false, false);
        return geometry.minPointDistance(view(true, false, false), target);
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

    /**
     * 1.21.11+ with an item (ViaVersion's attack range): the hit point may be 3.1F from the eye, so a front face at
     * 3.04375 is within reach (2.94375 after the margin) and one at 3.1375 is not; 1.21.4 has no such pick.
     */
    @Test
    void itemPickReachesTheHitPointLimit() {
        assertEquals(3.04375D - ItemPick.MARGIN, ahead(V1_21_11, 0, 107).minRayDistance, 1.0e-5D);
        assertEquals(3.04375D, ahead(V1_21_4, 0, 107).minRayDistance, 1.0e-5D);
        assertEquals(0.0D, ahead(V1_21_11, 0, 107).reachExpansion);
        assertEquals(3.1375D - ItemPick.MARGIN, ahead(V1_21_11, 0, 110).minRayDistance, 1.0e-5D);
        assertTrue(ahead(V1_21_11, 0, 110).reachExpansion > 0.03D);
        assertEquals(3.1F, (float) ItemPick.LIMIT);
        assertEquals(3.04375D - ItemPick.MARGIN, ahead(V1_21_11, 0, 107).minPointDistance, 1.0e-5D);
    }

    /**
     * Box edge 0.04375 beside the ray: a miss for 1.21.4, an item pick for 1.21.11 (the box grown by 0.1), whose hit
     * point lies on the real box towards its centre: from the grown box's entry (0, 1.62, 2.1) a quarter of the way to
     * the centre (0.34375, 0.9, 2.5), where it crosses the front face.
     */
    @Test
    void itemPickHitsTheMarginTowardsTheCentre() {
        assertEquals(Double.POSITIVE_INFINITY, ahead(V1_21_4, 11, 80).minRayDistance);
        AttackResult r = ahead(V1_21_11, 11, 80);
        assertEquals(0.0D, r.requiredExpansion);
        double px = 0.25D * 0.34375D;
        double py = 0.25D * (0.9D - (double) 1.62F);
        assertEquals(Math.sqrt(px * px + py * py + 2.2D * 2.2D) - ItemPick.MARGIN, r.minRayDistance,
                1.0e-5D);
        // 0.11 beside it: outside the margin too.
        assertTrue(ahead(V1_21_11, 13, 80).requiredExpansion > 0.0D);
    }

    /**
     * The item pick aims with the head yaw (the previous tick's) and the current pitch, the normal pick with the
     * current rotation: either may have hit.
     */
    @Test
    void itemPickAimsWithTheHeadYaw() {
        assertTrue(evaluate(V1_21_11, 0, 0, 80, false, true, 0F, 0F, 90F, 0F).minRayDistance < 3.0D);
        assertTrue(evaluate(V1_21_11, 0, 0, 80, false, true, 90F, 0F, 0F, 0F).minRayDistance < 3.0D);
        assertEquals(Double.POSITIVE_INFINITY,
                evaluate(V1_21_11, 0, 0, 80, false, true, 0F, 0F, 90F, -60F).minRayDistance);
    }

    /**
     * A right click is sent while the real box is within the entity reach, whichever pick found it: no margin. An
     * attack's nearest point may be the margin farther.
     */
    @Test
    void rightClicksKeepTheRealReach() {
        TrackedPlayer target = new TrackedPlayer(2, 0, 0, 107, 0);
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_11, true);
        geometry.eyes().setPose(false, false);
        double attack = geometry.minPointDistance(view(true, false, false), target);
        double click = geometry.interactPointDistance(view(true, false, false), target);
        assertEquals(ItemPick.MARGIN, click - attack, 1.0e-9D);
        geometry.setVersion(V1_21_4, true);
        assertEquals(geometry.minPointDistance(view(true, false, false), target),
                geometry.interactPointDistance(view(true, false, false), target), 0.0D);
    }

    /**
     * The current rotation certainly picks a target straight ahead at 2.2, but the head yaw only touches the margin:
     * a 1.21.11 client holding an item may have taken that hit point instead, so the pick is not certain; 1.21.4 is.
     */
    @Test
    void itemPickMakesTheCrosshairUncertain() {
        TrackedPlayer target = new TrackedPlayer(2, 0, 0, 80, 0);
        float yaw = (float) -Math.toDegrees(Math.atan2(0.35D, 2.2D));
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_4, true);
        geometry.eyes().setPose(false, false);
        assertTrue(geometry.certainlyPicked(view(true, false, false).looking(yaw, 0F, 0F, 0F, yaw, 0F), target,
                AttackResult.SURVIVAL_REACH));
        geometry.setVersion(V1_21_11, true);
        assertFalse(geometry.certainlyPicked(view(true, false, false).looking(yaw, 0F, 0F, 0F, yaw, 0F), target,
                AttackResult.SURVIVAL_REACH));
        // Both looks on the box: certain.
        assertTrue(geometry.certainlyPicked(view(true, false, false).looking(0F, 0F, 0F, 0F, 0F, 0F), target,
                AttackResult.SURVIVAL_REACH));
    }

    /** The client's hit point on one box ({@code AttackRange.getClosesetHit}), every ray length from 3 up. */
    @Test
    void itemHitDistanceIsTheClientsHitPoint() {
        Aabb real = new Aabb().setPlayer(0.0D, 0.0D, 3.35D);
        Aabb scratch = new Aabb();
        // Face-on at 3.05: the exact hit (a ray of 3.05 or longer).
        assertEquals(real.minZ, ItemPick.hitDistance(0.0D, 1.0D, 0.0D, 0.0D, 0.0D, 1.0D, real, scratch),
                1.0e-12D);
        // The eye in the box: a hit at the eye.
        assertEquals(0.0D, ItemPick.hitDistance(0.0D, 1.0D, 3.35D, 0.0D, 0.0D, 1.0D, real, scratch));
        // Beside the box by more than the margin: nothing.
        assertEquals(Double.POSITIVE_INFINITY,
                ItemPick.hitDistance(0.45D, 1.0D, 0.0D, 0.0D, 0.0D, 1.0D, real, scratch));
    }

    /** A scale on its way: the eye may be that of each scale, of the low pose at each as well. */
    @Test
    void eyeFactsAtTwoScales() {
        AttackGeometry geometry = new AttackGeometry();
        geometry.setVersion(V1_21_11, true);
        SyncedValue scale = new SyncedValue(1.0D);
        scale.set(1.5D, 4L);
        geometry.eyes().setScale(scale);
        geometry.eyes().setPose(true, false);
        AttackResult r = new AttackResult();
        assertEquals(4, geometry.eyeFacts(new PickView().at(0.0D, 0.0D, 0.0D, true), r));
        assertEquals(0.4D, r.eyeLow, 1.0e-6D);
        assertEquals(1.62D, r.eyeLowUpright, 1.0e-6D);
        assertEquals(1.5D * 1.62D, r.eyeHigh, 1.0e-6D);
        assertEquals(1.5D, r.scale);
    }

    @Test
    void hitPointOutsideTheReleasesBox() {
        assertEquals(0.0D, HitPoints.outside(0.35F, 1.0F, 0.0F, 0.0D, (double) 0.1F,
                Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT));
        assertEquals(0.05D, HitPoints.outside(0.35F, 1.0F, 0.0F, 0.0D, 0.0D,
                Aabb.PLAYER_HALF_WIDTH, Aabb.PLAYER_HEIGHT),
                1.0e-4D);
    }
}
