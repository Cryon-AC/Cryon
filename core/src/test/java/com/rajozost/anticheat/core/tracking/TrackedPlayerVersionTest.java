package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The entity view per client release (docs/CLIENT-1.9.md "Other entities", docs/CLIENT-1.7.md). */
class TrackedPlayerVersionTest {

    private static double[] xs(TrackedPlayer p) {
        double[] out = new double[p.branchCount()];
        for (int i = 0; i < out.length; i++) {
            out[i] = p.branchX(i);
        }
        Arrays.sort(out);
        return out;
    }

    private static TrackedPlayer movingTo3(int protocol) {
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.setVersion(protocol);
        p.onRelativeMove(96, 0, 0, 0); // 3 blocks
        p.tick(1);
        assertArrayEquals(new double[]{1.0}, xs(p), 1e-12);
        return p;
    }

    @Test
    void legacyTeleportTargetsTheLiftedHeightAndHasNoNearRule() {
        // 1.7.10 setPositionAndRotation2(x, y / 32 + 0.015625, z, ..., 3), never the near rule.
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.setVersion(Protocols.V1_7_6);
        p.onTeleport(0, 64 * 32, 0, 0);
        p.tick(1);
        assertEquals(64.0 + 0.015625 / 3.0, p.branchY(0), 1e-12);
        p.tick(1);
        p.tick(1);
        assertEquals(64.015625, p.branchY(0), 0);
        // A relative move afterwards targets y / 32 again.
        p.onRelativeMove(0, 0, 0, 1);
        p.tick(2);
        assertEquals(64.015625 - 0.015625 / 3.0, p.branchY(0), 1e-12);

        TrackedPlayer q = new TrackedPlayer(2, 64, 0, 0, 0);
        q.setVersion(Protocols.V1_7_6);
        q.onRelativeMove(-1, 0, 0, 0);
        q.tick(1);
        double before = q.branchX(0);
        q.onTeleport(64, 0, 0, 1); // within 1/32: 1.8 stays, 1.7 moves on
        q.tick(2);
        assertEquals(before + (2.0 - before) / 3.0, q.branchX(0), 1e-15);
    }

    @Test
    void nearTeleportMovesFrom1162() {
        for (int protocol : new int[]{Protocols.V1_8, 578, 736, Protocols.V1_16_2, 763, Protocols.V1_21_11}) {
            TrackedPlayer q = new TrackedPlayer(2, 64, 0, 0, 0);
            q.setVersion(protocol);
            q.onRelativeMove(-1, 0, 0, 0);
            q.tick(1);
            double before = q.branchX(0);
            q.onTeleport(64, 0, 0, 1);
            q.tick(2);
            if (protocol < Protocols.V1_16_2) {
                assertEquals(before, q.branchX(0), 0, "protocol " + protocol);
            } else {
                assertNotEquals(before, q.branchX(0), "protocol " + protocol);
                assertEquals(before + (2.0 - before) / 3.0, q.branchX(0), 1e-15, "protocol " + protocol);
            }
        }
    }

    @Test
    void rotationOnlyRestartsTowardsTheServerPositionUpTo1144() {
        TrackedPlayer p = movingTo3(340);
        p.onRotation(1);
        p.tick(2);
        assertArrayEquals(new double[]{1.0 + 2.0 / 3.0}, xs(p), 1e-12);
    }

    @Test
    void rotationOnlyStopsTheEntityOn115To1201And1215To1218() {
        for (int protocol : new int[]{Protocols.V1_15, 754, 763, Protocols.V1_21_5, 772}) {
            TrackedPlayer p = movingTo3(protocol);
            p.onRotation(1);
            for (int i = 0; i < 4; i++) {
                p.tick(2);
                assertArrayEquals(new double[]{1.0}, xs(p), 0, "protocol " + protocol);
            }
            // The next move starts from where it stopped.
            p.onRelativeMove(32, 0, 0, 2);
            p.tick(3);
            assertArrayEquals(new double[]{1.0 + 3.0 / 3.0}, xs(p), 1e-12, "protocol " + protocol);
        }
    }

    @Test
    void rotationOnlyRestartsTowardsTheRunningTargetFrom1202() {
        for (int protocol : new int[]{Protocols.V1_20_2, Protocols.V1_21_2, Protocols.V1_21_9, Protocols.V1_21_11}) {
            TrackedPlayer p = movingTo3(protocol);
            p.onRotation(1);
            p.tick(2);
            assertArrayEquals(new double[]{1.0 + (1.0 / 3.0) * 2.0}, xs(p), 1e-12, "protocol " + protocol);
            p.tick(2);
            p.tick(2);
            assertArrayEquals(new double[]{3.0}, xs(p), 0, "protocol " + protocol);
            // At rest it stays: the target is where it stands.
            p.onRotation(2);
            p.tick(3);
            assertArrayEquals(new double[]{3.0}, xs(p), 0, "protocol " + protocol);
        }
    }

    @Test
    void interpolationRoundsByFractionFrom1202() {
        // 6/32 towards 1/32: p + (t - p) / 3 and p + (1 / 3) * (t - p) differ in the last bit.
        double divided = 6.0 / 32.0 + (1.0 / 32.0 - 6.0 / 32.0) / 3.0;
        double fraction = 6.0 / 32.0 + (1.0 / 3.0) * (1.0 / 32.0 - 6.0 / 32.0);
        assertNotEquals(divided, fraction);
        for (int protocol : new int[]{Protocols.V1_8, 763, Protocols.V1_20_2, Protocols.V1_21_11}) {
            TrackedPlayer p = new TrackedPlayer(1, 6, 0, 0, 0);
            p.setVersion(protocol);
            p.onRelativeMove(-5, 0, 0, 0);
            p.tick(1);
            assertEquals(protocol >= Protocols.V1_20_2 ? fraction : divided, p.branchX(0), 0, "protocol " + protocol);
        }
    }

    @Test
    void restatedTargetKeepsTheStepsOrRestartsThemFrom1219() {
        TrackedPlayer p = movingTo3(Protocols.V1_21_9);
        p.onRelativeMove(0, 0, 0, 1); // without rotation: nothing; with a new one: 3 new steps
        p.tick(2);
        assertArrayEquals(new double[]{1.0 + (1.0 / 3.0) * 2.0, 2.0}, xs(p), 1e-12);

        TrackedPlayer old = movingTo3(Protocols.V1_21_5);
        old.onRelativeMove(0, 0, 0, 1);
        old.tick(2);
        assertArrayEquals(new double[]{1.0 + (1.0 / 3.0) * 2.0}, xs(old), 1e-12);
    }

    @Test
    void viaRotationAfterANearTeleportMovesThe19To1144Client() {
        TrackedPlayer q = new TrackedPlayer(2, 64, 0, 0, 0);
        q.setVersion(340);
        q.onRelativeMove(-1, 0, 0, 0);
        q.tick(1);
        double before = q.branchX(0);
        q.onTeleport(64, 0, 0, 1); // near: stays, unless ViaVersion's rotation-only packet follows
        q.tick(2);
        assertArrayEquals(new double[]{before, before + (2.0 - before) / 3.0}, xs(q), 1e-15);

        TrackedPlayer r = new TrackedPlayer(3, 64, 0, 0, 0);
        r.setVersion(Protocols.V1_15);
        r.onRelativeMove(-1, 0, 0, 0);
        r.tick(1);
        r.onTeleport(64, 0, 0, 1);
        r.tick(2);
        assertEquals(1, r.branchCount());
    }

    @Test
    void farPositionSyncSnapsFrom1212() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_11}) {
            TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
            p.setVersion(protocol);
            p.onTeleport(65 * 32, 64 * 32, 0, 0);
            assertEquals(protocol >= Protocols.V1_21_2, p.degraded(), "protocol " + protocol);
            // Shown there before the client's next tick; that tick settles it.
            p.tick(1);
            assertFalse(p.degraded(), "protocol " + protocol);
            assertArrayEquals(new double[]{protocol >= Protocols.V1_21_2 ? 65.0 : 65.0 / 3.0}, xs(p), 1e-12);

            TrackedPlayer near = new TrackedPlayer(2, 0, 64 * 32, 0, 0);
            near.setVersion(protocol);
            near.onTeleport(63 * 32, 64 * 32, 0, 0);
            assertFalse(near.degraded(), "protocol " + protocol);
        }
    }

    @Test
    void farPositionSyncKeepsTheStepsLeft() {
        // InterpolationHandler.interpolate: on to the old target, from 1.21.5 on to the one moved along, if it has room.
        for (int protocol : new int[]{Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11}) {
            TrackedPlayer p = movingTo3(protocol);
            p.onTeleport(100 * 32, 0, 0, 1);
            p.tick(2);
            double old = 100.0 + 0.5 * (3.0 - 100.0);
            double along = 100.0 + 0.5 * (3.0 - 1.0);
            assertArrayEquals(protocol < Protocols.V1_21_5 ? new double[]{old} : new double[]{old, along}, xs(p), 1e-12,
                    "protocol " + protocol);
        }

        // 26.4: the way itself goes along, or the entity is back on it.
        TrackedPlayer p = new TrackedPlayer(1, 0, 0, 0, 0);
        p.setVersion(Protocols.V26_4);
        p.onRelativeMove(96, 0, 0, 0);
        p.tick(1);
        p.onTeleport(100 * 32, 0, 0, 1);
        p.tick(2);
        assertArrayEquals(new double[]{2.0, 101.0}, xs(p), 1e-6);
    }

    @Test
    void steppedMovesUseFloatFractionsAndLandOnTheTarget() {
        // 26.4: advanceByWeight / weight = 1F / 3F, then a half, then exactly the target.
        TrackedPlayer p = new TrackedPlayer(1, 6, 0, 0, 0);
        p.setVersion(Protocols.V26_4);
        p.onRelativeMove(-5, 0, 0, 0);
        p.tick(1);
        double x1 = 6.0 / 32.0 + (double) (1.0F / 3.0F) * (1.0 / 32.0 - 6.0 / 32.0);
        assertEquals(x1, p.branchX(0), 0);
        p.tick(1);
        double x2 = x1 + 0.5 * (1.0 / 32.0 - x1);
        assertEquals(x2, p.branchX(0), 0);
        p.tick(1);
        assertEquals(1.0 / 32.0, p.branchX(0), 0);
    }

    @Test
    void steppedRotationOnlySpeedsUpTheRestOfTheWay() {
        float third = 1.0F / 3.0F;
        // A player (update interval 2): from 3 steps left (3, 2, 3) moves 5/9 of the way, then lands.
        TrackedPlayer p = new TrackedPlayer(1, 0, 64 * 32, 0, 0);
        p.setVersion(Protocols.V26_4);
        p.onRelativeMove(96, 0, 0, 0);
        p.onRotation(0);
        p.tick(1);
        assertEquals((double) ((5.0F / 3.0F) / 3.0F) * 3.0, p.branchX(0), 0);
        p.tick(1);
        assertEquals(3.0, p.branchX(0), 0);

        // From 2 steps left (2, 2, 3): 2/3 of the way, then lands.
        TrackedPlayer q = new TrackedPlayer(2, 0, 64 * 32, 0, 0);
        q.setVersion(Protocols.V26_4);
        q.onRelativeMove(96, 0, 0, 0);
        q.tick(1);
        double x1 = (double) third * 3.0;
        assertEquals(x1, q.branchX(0), 0);
        q.onRotation(1);
        q.tick(2);
        assertEquals(x1 + (double) ((4.0F / 3.0F) / 2.0F) * (3.0 - x1), q.branchX(0), 0);
        q.tick(2);
        assertEquals(3.0, q.branchX(0), 0);

        // Two at once from 3 steps left (3, 4, 3): 7/9.
        TrackedPlayer t = new TrackedPlayer(3, 0, 64 * 32, 0, 0);
        t.setVersion(Protocols.V26_4);
        t.onRelativeMove(96, 0, 0, 0);
        t.onRotation(0);
        t.onRotation(0);
        t.tick(1);
        assertEquals((double) ((7.0F / 3.0F) / 3.0F) * 3.0, t.branchX(0), 0);

        // A mob (update interval 3): (3, 3, 3) moves 2/3; a second one lands it at once.
        TrackedPlayer m = new TrackedPlayer(4, 54, 0, 64 * 32, 0, 0);
        m.setVersion(Protocols.V26_4);
        m.onRelativeMove(96, 0, 0, 0);
        m.onRotation(0);
        m.tick(1);
        assertEquals((double) ((6.0F / 3.0F) / 3.0F) * 3.0, m.branchX(0), 0);
        TrackedPlayer n = new TrackedPlayer(5, 54, 0, 64 * 32, 0, 0);
        n.setVersion(Protocols.V26_4);
        n.onRelativeMove(96, 0, 0, 0);
        n.onRotation(0);
        n.onRotation(0);
        n.tick(1);
        assertEquals(3.0, n.branchX(0), 0);

        // At rest it stays.
        p.onRotation(1);
        p.tick(2);
        assertEquals(3.0, p.branchX(0), 0);
    }

    @Test
    void mobBoxesAreTheViewersRelease() {
        // A cow: 0.9 by 1.3 on 1.7 and 1.8, 1.4 from 1.9. A villager 1.8 then 1.95; an iron golem 2.9 then 2.7.
        int[][] cases = {
                // type, protocol, width * 100, height * 100
                {92, Protocols.V1_7_6, 90, 130}, {92, Protocols.V1_8, 90, 130}, {92, 340, 90, 140}, {92, 778, 90, 140},
                {120, Protocols.V1_7_6, 60, 180}, {120, Protocols.V1_8, 60, 180}, {120, 107, 60, 195},
                {99, Protocols.V1_8, 140, 290}, {99, 774, 140, 270},
                {54, Protocols.V1_7_6, 60, 180}, {54, Protocols.V1_8, 60, 195}, {54, 774, 60, 195},
                {51, Protocols.V1_7_6, 72, 234}, {51, 498, 70, 240},
                {101, Protocols.V1_7_6, 30, 70}, {101, Protocols.V1_8, 60, 70}, {101, 774, 40, 50},
                {101, Protocols.V26_1, 49, 60},
        };
        for (int[] c : cases) {
            TrackedPlayer m = new TrackedPlayer(1, c[0], 0, 0, 0, 0);
            m.setVersion(c[1]);
            String at = MobSizes.name(c[0]) + " on " + Protocols.name(c[1]);
            assertEquals(c[2] / 200.0, m.halfWidth(), 1e-6, at);
            assertEquals(c[3] / 100.0, m.height(), 1e-6, at);
        }
        // ViaRewind shows an endermite to 1.7 as a squid, which moves on its own: not tracked there.
        assertFalse(MobSizes.tracked(67, Protocols.V1_7_6));
        assertTrue(MobSizes.tracked(67, Protocols.V1_8));
        assertTrue(MobSizes.tracked(67, 340));
        // A player's box does not depend on the release here (the crouching pose is separate).
        TrackedPlayer p = new TrackedPlayer(2, 0, 0, 0, 0);
        p.setVersion(774);
        assertEquals(0.3, p.halfWidth(), 1e-6);
    }

    @Test
    void sharedRulesPerFactCombination() {
        assertTrue(UpdateRules.of(Protocols.V1_8) == UpdateRules.V1_8);
        assertTrue(UpdateRules.of(Protocols.UNKNOWN) == UpdateRules.V1_8);
        assertTrue(UpdateRules.of(Protocols.V1_9) == UpdateRules.of(340));
        assertTrue(UpdateRules.of(Protocols.V1_15) == UpdateRules.of(736));
        assertTrue(UpdateRules.of(Protocols.V1_16_2) == UpdateRules.of(763));
        assertFalse(UpdateRules.of(Protocols.V1_15) == UpdateRules.of(Protocols.V1_16_2));
        assertTrue(UpdateRules.of(Protocols.V26_1) == UpdateRules.of(Protocols.V1_21_11));
        assertTrue(UpdateRules.of(776) == UpdateRules.of(Protocols.V1_21_11));
        assertFalse(UpdateRules.of(Protocols.V26_3) == UpdateRules.of(Protocols.V1_21_11));
        assertTrue(UpdateRules.of(Protocols.V26_4) == UpdateRules.of(779));
        assertFalse(UpdateRules.of(Protocols.V26_4) == UpdateRules.of(Protocols.V26_3));
    }
}
