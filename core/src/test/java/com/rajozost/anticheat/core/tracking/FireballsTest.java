package com.rajozost.anticheat.core.tracking;

import com.rajozost.anticheat.core.version.LowPrecisionVelocity;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The branches of a fireball ({@code FireballOracleTest} compares its flight with vanilla's). */
class FireballsTest {

    private static final int V1_14_4 = 498;
    private static final int V26_4 = 778;

    private final Fireballs fireballs = new Fireballs();

    private void tick(long acked) {
        fireballs.beforePick(acked);
        fireballs.advance();
    }

    private void spawn(int id, long seq) {
        fireballs.onSpawn(id, Fireballs.LARGE, 0, 64 * 32, 0, 0, 0, 800, seq);
    }

    @Test
    void aSpawnIsShownFromItsTransactionOn() {
        spawn(1, 5);
        fireballs.beforePick(4);
        assertFalse(fireballs.get(1).possiblyShown());
        assertFalse(fireballs.get(1).possiblySpawned(4));
        fireballs.beforePick(5);
        assertTrue(fireballs.get(1).possiblyShown());
        assertEquals(1, fireballs.get(1).branchCount(), "spawned or not: one place it can be");
        fireballs.beforePick(6);
        assertEquals(1, fireballs.get(1).branchCount());
    }

    @Test
    void anAmbiguousPacketSplitsPerTickAndATeleportJoinsTheBranches() {
        spawn(1, 1);
        // Three ticks while the spawn may or may not have been applied: spawned before the 1st, 2nd or 3rd.
        tick(1);
        tick(1);
        fireballs.beforePick(1);
        assertEquals(3, fireballs.get(1).branchCount());
        fireballs.advance();
        fireballs.beforePick(2);
        assertEquals(4, fireballs.get(1).branchCount());
        fireballs.onTeleport(1, 320, 64 * 32, 320, 2);
        fireballs.onVelocity(1, 0, 0, 0, 2);
        fireballs.beforePick(3);
        assertEquals(1, fireballs.get(1).branchCount());
        assertEquals(10.0D, fireballs.get(1).branchZ(0));
    }

    @Test
    void tooManyBranchesEndTheJudgementButNotTheRemoval() {
        spawn(1, 1);
        for (int i = 0; i < 2 * Fireballs.MAX_BRANCHES; i++) {
            tick(1);
        }
        assertFalse(fireballs.get(1).judgeable());
        assertFalse(fireballs.get(1).possiblyShown());
        for (int i = 0; i < 3 * Fireballs.MAX_EVENTS; i++) {
            fireballs.onMove(1, 1, 0, 0, 2 + i);
        }
        fireballs.onDestroy(1, 90);
        tick(90);
        assertNotNull(fireballs.get(1));
        tick(91);
        assertNull(fireballs.get(1));
        assertFalse(fireballs.any());
    }

    @Test
    void aDestroyedFireballFreesItsSlot() {
        for (int round = 0; round < 5; round++) {
            for (int i = 0; i < Fireballs.MAX_FIREBALLS; i++) {
                spawn(100 + i, round * 10L);
            }
            spawn(999, round * 10L);
            assertNull(fireballs.get(999), "bounded");
            tick(round * 10L + 1);
            for (int i = 0; i < Fireballs.MAX_FIREBALLS; i++) {
                assertNotNull(fireballs.get(100 + i));
                fireballs.onDestroy(100 + i, round * 10L + 1);
            }
            tick(round * 10L + 2);
            assertFalse(fireballs.any());
        }
    }

    @Test
    void aTeleportThisCloseIsIgnored() {
        spawn(1, 1);
        tick(2);
        tick(2);
        tick(2);
        // 0.095 + 0.18525 after three ticks: 0.28025; 9/32 is within 1/32 of it.
        fireballs.onTeleport(1, 0, 64 * 32, 9, 2);
        fireballs.beforePick(3);
        assertEquals(0.28025D, fireballs.get(1).branchZ(0), 1.0E-6);
        fireballs.onMove(1, 0, 0, 0, 3);
        fireballs.beforePick(4);
        assertEquals(9 / 32.0D, fireballs.get(1).branchZ(0), "a relative move always sets the position");
    }

    // ---- newer releases ----------------------------------------------------------------------------------------------

    private Aabb box(int id, int branch) {
        return fireballs.get(id).branchBox(branch, new Aabb());
    }

    /** Where the furthest state is after {@code ticks} ticks from a spawn with 0.1 along z. */
    private double flown(int protocol, int ticks) {
        fireballs.setVersion(protocol);
        spawn(1, 1);
        for (int i = 0; i < ticks; i++) {
            tick(2);
        }
        fireballs.beforePick(2);
        return box(1, 0).maxZ - 0.5D;
    }

    @Test
    void eachReleaseFliesItItsOwnWay() {
        // Up to 1.20.6: from rest, moves before it speeds up.
        assertEquals(0.0D + 0.095D + 0.18525D, flown(Protocols.V1_20_5, 3), 1.0E-6);
        assertEquals(flown(Protocols.V1_8, 20), flown(Protocols.V1_9, 20));
        // 1.21: starts with the packet's speed. 1.21.2: speeds up before it moves.
        assertEquals(0.1D + 0.19D + 0.2755D, flown(Protocols.V1_21, 3), 1.0E-6);
        assertEquals(0.19D + 0.2755D + 0.356725D, flown(Protocols.V1_21_2, 3), 1.0E-6);
        assertEquals(flown(Protocols.V1_21_2, 20), flown(V26_4, 20), 1.0E-2);
    }

    @Test
    void aStoppedFireballOfA1212ClientIsStillInItsBox() {
        flown(Protocols.V1_21_2, 10);
        assertEquals(1, fireballs.get(1).branchCount());
        assertEquals(-0.5D, box(1, 0).minZ, "it may have met a block on its first tick");
        fireballs.onMove(1, 0, 0, 96, 2);
        fireballs.beforePick(3);
        assertEquals(2.5D, box(1, 0).minZ, "a packet puts it somewhere certain");
        assertEquals(3.5D, box(1, 0).maxZ);
        flown(Protocols.V1_21, 10);
        assertTrue(box(1, 0).minZ > 2.0D, "older clients fly it through everything");
    }

    @Test
    void onlyThe18ClientLiftsItOutOfABlock() {
        for (int protocol : new int[]{Protocols.V1_8, Protocols.V1_9, Protocols.V1_21_2}) {
            fireballs.setVersion(protocol);
            spawn(1, 1);
            fireballs.onMove(1, 32, 0, 0, 1);
            fireballs.beforePick(2);
            assertEquals(protocol == Protocols.V1_8 ? 65.0D + Fireballs.MAX_LIFT : 65.0D, box(1, 0).maxY);
        }
    }

    @Test
    void aRotationPacketMovesItUpTo1144() {
        for (int protocol : new int[]{Protocols.V1_8, V1_14_4, Protocols.V1_15, Protocols.V1_21}) {
            double flown = flown(protocol, 5);
            fireballs.onRotation(1, 2);
            fireballs.beforePick(3);
            assertEquals(protocol < Protocols.V1_15 ? 0.0D : flown, box(1, 0).maxZ - 0.5D);
        }
    }

    @Test
    void aCloseTeleportIsIgnoredUpTo1161() {
        for (int protocol : new int[]{Protocols.V1_16, Protocols.V1_16_2}) {
            double flown = flown(protocol, 3);
            fireballs.onTeleport(1, 0, 64 * 32, 9, 2);
            fireballs.beforePick(3);
            assertEquals(protocol == Protocols.V1_16 ? flown : 9 / 32.0D, box(1, 0).maxZ - 0.5D);
            assertEquals(0.0D, fireballs.get(1).branchRadius(0));
        }
    }

    @Test
    void withoutSpeedItStandsFrom116On() {
        for (int protocol : new int[]{Protocols.V1_9, Protocols.V1_16, Protocols.V1_21, Protocols.V1_21_2}) {
            fireballs.setVersion(protocol);
            fireballs.onSpawn(1, Fireballs.LARGE, 0, 64 * 32, 0, 0, 0, 0, 1);
            tick(2);
            tick(2);
            fireballs.beforePick(2);
            assertEquals(protocol >= Protocols.V1_16, fireballs.get(1).possiblyShown());
            if (protocol >= Protocols.V1_16) {
                assertEquals(0.5D, box(1, 0).maxZ);
            }
        }
    }

    @Test
    void a1219ClientReadsItsSpeedWithLessPrecision() {
        fireballs.setVersion(Protocols.V1_21_9);
        spawn(1, 1);
        fireballs.onVelocity(1, 8000, 3080, 0, 1);
        tick(2);
        fireballs.beforePick(2);
        double x = LowPrecisionVelocity.component(1.0D, 1.0D);
        double y = LowPrecisionVelocity.component(0.385D, 1.0D);
        double grown = (1.0D + 0.1D / Math.sqrt(x * x + y * y)) * (double) 0.95F;
        assertEquals(64.0D + y * grown, box(1, 0).maxY - 1.0D, 1.0E-12);
        assertTrue(Math.abs(y - 0.385D) > 1.0E-6);
    }

    @Test
    void ticksThatMayHaveBeenSkippedLeaveItAnywhereBetween() {
        double tick = SkippedTicks.TICK_NANOS;
        fireballs.setVersion(Protocols.V1_12);
        spawn(1, 1);
        for (int i = 0; i < 3; i++) {
            fireballs.beforePick(2, 0, 0.0D);
            fireballs.advance();
            fireballs.settleClock(0.0D, 0.0D);
        }
        // Up to three more ticks: the motions 0.27099, 0.35244 and 0.42982 of the 4th to 6th.
        fireballs.beforePick(2, 3, 3.0D * tick);
        assertEquals(0.28025D, box(1, 0).minZ + 0.5D, 1.0E-5);
        assertEquals(0.28025D + 0.27099D + 0.35244D + 0.42982D, box(1, 0).maxZ - 0.5D, 1.0E-4);
        // The same packets seen again allow no further tick: the clock has paid for them.
        fireballs.beforePick(2, 3, 3.0D * tick);
        assertEquals(0.28025D + 0.27099D + 0.35244D + 0.42982D, box(1, 0).maxZ - 0.5D, 1.0E-4);
    }

    @Test
    void aHitMayComeBeforeOrAfterThePacketsOfItsSpan() {
        fireballs.setVersion(Protocols.V1_12);
        spawn(1, 1);
        tick(2);
        fireballs.onTeleport(1, 320, 64 * 32, 0, 2);
        fireballs.beforePick(3, 2, 2.0D * SkippedTicks.TICK_NANOS);
        assertEquals(2, fireballs.get(1).branchCount());
        assertEquals(9.5D, box(1, 0).minX);
        assertEquals(-0.5D, box(1, 1).minX, "in a skipped tick before the teleport");
        assertEquals(0.0D, fireballs.get(1).branchRadius(1));
        fireballs.beforePick(3, 0, 0.0D);
        assertEquals(1, fireballs.get(1).branchCount());
    }

    @Test
    void aUseThatMayHaveBeenATickMovesItOrNot() {
        fireballs.setVersion(Protocols.V1_21_2);
        spawn(1, 1);
        fireballs.beforePick(2);
        fireballs.optionalTick(Double.POSITIVE_INFINITY);
        assertEquals(-0.5D, box(1, 0).minZ);
        assertEquals(0.5D + 0.19D, box(1, 0).maxZ, 1.0E-6);
    }

    @Test
    void theReleaseNamedLateForgetsWhatWasShownBefore() {
        spawn(1, 1);
        fireballs.setVersion(Protocols.V1_21_2);
        assertNull(fireballs.get(1));
        assertFalse(fireballs.any());
    }
}
