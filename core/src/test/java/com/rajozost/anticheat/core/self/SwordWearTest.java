package com.rajozost.anticheat.core.self;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Only the wear of the sword in hand waits, only in a fight, and never longer than the block or a second without one. */
class SwordWearTest {

    private static final int DIAMOND = 276;
    private static final long MS = 1_000_000L;
    private static final long TAG = 77L;

    private final SwordWear wear = new SwordWear();

    @BeforeEach
    void swordInHand() {
        wear.holds(0, DIAMOND, 1, 10, TAG);
        wear.attacked();
    }

    private boolean waits(long ms, int damage) {
        return wear.waits(ms * MS, 0, 0, DIAMOND, 1, damage, TAG);
    }

    private boolean due(long ms) {
        return wear.due(ms * MS);
    }

    @Test
    void waitsForTheEndOfTheBlock() {
        assertTrue(waits(0, 11));
        wear.used();
        assertFalse(due(5_000));
        assertTrue(waits(5_000, 12), "a newer one takes its place");
        wear.stopped();
        assertTrue(due(5_001));
        wear.sent();
        assertFalse(due(9_000));
    }

    /** The block follows the hit, so it may start after the packet; without one the client gets it soon. */
    @Test
    void waitsASecondForABlock() {
        assertTrue(waits(0, 11));
        assertFalse(due(999));
        assertTrue(waits(600, 12));
        assertTrue(due(1_000), "counted from the oldest");
    }

    @Test
    void anAttackEndsTheBlock() {
        assertTrue(waits(0, 11));
        wear.used();
        wear.attacked();
        assertTrue(due(1_000));
    }

    @Test
    void windowsNeverMeetAWaitingPacket() {
        assertTrue(waits(0, 11));
        wear.window();
        assertTrue(due(1));
        wear.sent();
        assertFalse(waits(50, 12), "the window is open");
        wear.attacked();
        assertTrue(waits(100, 13));
    }

    @Test
    void anyOtherChangeGoesOutAtOnce() {
        assertFalse(wear.waits(0, 0, 0, DIAMOND, 1, 11, TAG + 1), "renamed");
        assertFalse(wear.waits(0, 0, 0, 267, 1, 12, TAG + 1), "another sword");
        assertFalse(wear.waits(0, 0, 0, -1, 0, 0, 0L), "gone");
        assertFalse(wear.waits(0, 0, 0, DIAMOND, 1, 11, TAG), "a new one");
        assertFalse(wear.waits(0, 0, 0, DIAMOND, 1, 11, TAG), "ItemUseFix writes an equal one to end the use");
        assertFalse(wear.waits(0, 0, 0, DIAMOND, 1, 3, TAG), "repaired");
        assertFalse(wear.waits(0, 0, 0, DIAMOND, 2, 4, TAG));
        assertFalse(wear.waits(0, 0, 1, DIAMOND, 2, 5, TAG), "not in hand");
        assertFalse(wear.waits(0, 0, -1, DIAMOND, 2, 6, TAG), "the slot in hand is not known");
    }

    /** What goes out is newer than what waits for the same slot. */
    @Test
    void neverAnOlderStackAfterANewerOne() {
        assertTrue(waits(0, 11));
        assertFalse(waits(10, 11), "an equal one ends the use");
        assertFalse(due(60_000));
        assertTrue(waits(20, 12));
        wear.rewritten();
        assertFalse(due(60_000));
        assertFalse(waits(30, 13), "not known what the client holds");
        assertTrue(waits(40, 14));
    }

    @Test
    void anotherSlotLeavesItWaiting() {
        assertTrue(waits(0, 11));
        assertFalse(wear.waits(0, 4, 0, 5, 64, 0, 0L));
        assertTrue(due(1_000));
    }

    @Test
    void aSwordNearItsEndIsNeverKeptBack() {
        wear.holds(0, DIAMOND, 1, 1_519, TAG);
        assertTrue(waits(0, 1_521));
        assertFalse(waits(0, 1_522));
        wear.holds(0, 283, 1, 0, TAG);
        assertFalse(wear.waits(0, 0, 0, 283, 1, 1, TAG), "gold");
        wear.holds(0, 278, 1, 0, TAG);
        assertFalse(wear.waits(0, 0, 0, 278, 1, 1, TAG), "a pickaxe");
    }

    @Test
    void nothingWaitsOutsideAFight() {
        SwordWear calm = new SwordWear();
        calm.holds(0, DIAMOND, 1, 10, TAG);
        assertFalse(calm.waits(0, 0, 0, DIAMOND, 1, 12, TAG));
        assertFalse(calm.due(60_000 * MS));
    }
}
