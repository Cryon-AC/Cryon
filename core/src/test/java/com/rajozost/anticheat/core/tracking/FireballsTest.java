package com.rajozost.anticheat.core.tracking;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The branches of a fireball ({@code FireballOracleTest} compares its flight with vanilla's). */
class FireballsTest {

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
}
