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

            TrackedPlayer near = new TrackedPlayer(2, 0, 64 * 32, 0, 0);
            near.setVersion(protocol);
            near.onTeleport(63 * 32, 64 * 32, 0, 0);
            assertFalse(near.degraded(), "protocol " + protocol);
        }
    }

    @Test
    void sharedRulesPerFactCombination() {
        assertTrue(UpdateRules.of(Protocols.V1_8) == UpdateRules.V1_8);
        assertTrue(UpdateRules.of(Protocols.UNKNOWN) == UpdateRules.V1_8);
        assertTrue(UpdateRules.of(Protocols.V1_9) == UpdateRules.of(340));
        assertTrue(UpdateRules.of(Protocols.V1_15) == UpdateRules.of(736));
        assertTrue(UpdateRules.of(Protocols.V1_16_2) == UpdateRules.of(763));
        assertFalse(UpdateRules.of(Protocols.V1_15) == UpdateRules.of(Protocols.V1_16_2));
    }
}
