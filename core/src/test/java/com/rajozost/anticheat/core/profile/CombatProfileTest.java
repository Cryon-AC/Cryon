package com.rajozost.anticheat.core.profile;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** CombatProfile fed by a real context: reach and aim of hits, clicks while fighting, and the outcome buckets. */
class CombatProfileTest {

    private static final int NEAR = 7;
    private static final int FAR = 8;

    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final CombatProfile profile = new CombatProfile();
    private long t = 10;

    CombatProfileTest() {
        ctx.addListeners(profile);
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverTransaction(2, 0, (short) -1, false);
        // NEAR: 2 blocks ahead (+x), dead centre. FAR: 3 blocks ahead, 0.25 to the side.
        ctx.serverSpawnPlayer(2, NEAR, 80, 64 * 32, 16);
        ctx.serverSpawnPlayer(2, FAR, 112, 64 * 32, 24);
        ctx.serverTransaction(2, 0, (short) -2, false);
        ctx.clientTransaction(3, 0, (short) -1, true);
        ctx.clientTransaction(3, 0, (short) -2, true);
        tick();
        tick();
    }

    private void tick() {
        ctx.clientFlying(t++, true, 0.5, 64, 0.5, true, -90F, 0F, true);
    }

    private void attack(int id) {
        ctx.clientSwing(t++);
        ctx.clientAttack(t++, id);
    }

    @Test
    void nothingBeforeAFight() {
        ctx.clientSwing(t++);
        tick();
        ProfileTotals s = profile.snapshot();
        assertEquals(0, s.hits);
        assertEquals(0, s.combatClicks, "a click before any attack is not a combat click");
        assertArrayEquals(new long[CombatProfile.DISTANCES], s.distanceClicks);
        assertEquals(0.0D, profile.maxRayWithin());
    }

    @Test
    void hitAndMissAreCountedInTheirBuckets() {
        attack(NEAR);
        tick();
        ctx.clientSwing(t++); // a miss: no attack, aimed at the player nearest the crosshair
        tick();
        tick(); // no click
        ProfileTotals s = profile.snapshot();
        assertEquals(1, s.hits);
        assertEquals(1, s.reach[0], "1.6 blocks to the box");
        assertEquals(1, s.aim[0], "aimed at the centre");
        assertEquals(2, s.combatClicks);
        assertEquals(1, s.combatAttacks);
        assertEquals(1L, s.sessions);
        assertArrayEquals(new long[]{2, 0, 0}, s.distanceClicks);
        assertArrayEquals(new long[]{1, 0, 0}, s.distanceHits);
        assertArrayEquals(new long[]{2, 0}, s.angleClicks);
        assertArrayEquals(new long[]{1, 0}, s.angleHits);
        assertArrayEquals(new long[]{2, 0}, s.speedClicks, "a standing opponent is slow");
        // 1.7 to the box, less the 0.1 collision border every hit box gets.
        assertEquals(1.6D, profile.maxRayWithin(), 1e-5);
        assertEquals(1.6D, profile.maxPointWithin(), 1e-5);
    }

    @Test
    void aFastOpponentGoesToTheFastBucket() {
        attack(NEAR);
        tick();
        // The opponent backs off 0.25 blocks a tick, in the crosshair (faster than FAST), the player keeps clicking.
        for (int i = 0; i < 3; i++) {
            ctx.serverTransaction(t++, 0, (short) -(3 + i), false);
            ctx.serverEntityRelativeMove(t++, NEAR, 8, 0, 0, true);
            ctx.serverTransaction(t++, 0, (short) -(13 + i), false);
            ctx.clientTransaction(t++, 0, (short) -(3 + i), true);
            ctx.clientTransaction(t++, 0, (short) -(13 + i), true);
            ctx.clientSwing(t++);
            tick();
        }
        ProfileTotals s = profile.snapshot();
        assertEquals(4, s.combatClicks);
        // The client interpolates a relative move over three ticks: its view moves 0.083, 0.139, then 0.176 blocks a
        // tick, so only the last click is at a fast opponent (the attack tick's opponent stood still).
        assertArrayEquals(new long[]{3, 1}, s.speedClicks, java.util.Arrays.toString(s.speedClicks));
    }

    @Test
    void creativeHitsAreNotProfiled() {
        ctx.serverGameMode(t++, 1);
        ctx.serverTransaction(t++, 0, (short) -3, false);
        ctx.clientTransaction(t++, 0, (short) -3, true);
        tick();
        attack(NEAR);
        tick();
        assertEquals(0, profile.snapshot().hits);
    }

    @Test
    void combatClicksStopAfterTheCombatWindow() {
        attack(NEAR);
        tick();
        for (int i = 0; i < CombatProfile.COMBAT_TICKS + 5; i++) {
            tick();
        }
        long before = profile.snapshot().combatClicks;
        ctx.clientSwing(t++);
        tick();
        assertEquals(before, profile.snapshot().combatClicks, "a click long after the fight is not a combat click");
    }
}
