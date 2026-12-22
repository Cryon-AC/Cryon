package com.rajozost.anticheat.core.check.horsejump;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.self.InputKeys;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HorseJumpChecksTest {

    private static final long TICK = 50_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final HorseJumpChecks checks = new HorseJumpChecks(CheckConfig::defaults, violations::add);

    /** The 1.8.9 client on a saddled horse: its jump counter and the packets one tick sends. */
    private boolean wasJump;
    private int counter;
    private float power;
    private long now;
    /** 1.21.2+: the keys go out in their own packet when they change; steer packets are not the client's. */
    private boolean keyed;

    HorseJumpChecksTest() {
        player.addVehicleListener(checks);
        player.addTickListener(checks);
    }

    /** One riding tick with the jump key {@code jump}; {@code cheatBoost} replaces the power sent (-1: vanilla). */
    private void ride(boolean jump, int cheatBoost) {
        now += TICK;
        if (counter < 0) {
            counter++;
            if (counter == 0) {
                power = 0.0F;
            }
        }
        if (wasJump && !jump) {
            counter = -10;
            player.clientRidingJump(now, cheatBoost >= 0 ? cheatBoost : HorseJumpChecks.boost(power));
        } else if (!wasJump && jump) {
            counter = 0;
            power = 0.0F;
        } else if (wasJump) {
            counter++;
            power = HorseJumpChecks.power(counter);
        }
        if (keyed) {
            if (jump != wasJump) {
                player.clientInput(now, InputKeys.FORWARD | (jump ? InputKeys.JUMP : 0));
                player.clientSteerVehicle(now, 0, 0.98F, jump, false);
            }
            player.clientFlying(now, false, 0, 0, 0, true, 0, 0, false);
        } else {
            player.clientFlying(now, false, 0, 0, 0, true, 0, 0, false);
            player.clientSteerVehicle(now, 0, 0.98F, jump, false);
        }
        wasJump = jump;
    }

    /** A 1.21.2+ client on a horse (entity 9), its keys reported or not. */
    private void modern(boolean reported) {
        keyed = true;
        player.clientVersion(now, 769);
        if (reported) {
            player.clientInput(now, InputKeys.STATE);
        }
        player.serverJoinGame(now, 1);
        attach(9);
    }

    private void attach(int vehicle) {
        player.serverAttachEntity(now, 1, vehicle);
        transaction = (short) (transaction <= -20000 ? -1 : transaction - 1);
        player.serverTransaction(now, 0, transaction, false);
        player.clientTransaction(now, 0, transaction, true);
    }

    private void ride(boolean jump) {
        ride(jump, -1);
    }

    private void hold(int ticks) {
        for (int i = 0; i < ticks; i++) {
            ride(true);
        }
    }

    private short transaction;

    private void walk() {
        now += TICK;
        player.clientFlying(now, true, 0, 70, 0, true, 0, 0, true);
    }

    @Test
    void validPowersAreTheCounterOnes() {
        for (int b = 0; b <= 100; b += 10) {
            assertTrue(HorseJumpChecks.validBoost(b), "boost " + b);
        }
        assertTrue(HorseJumpChecks.validBoost(90));
        assertTrue(HorseJumpChecks.validBoost(86));
        assertTrue(HorseJumpChecks.validBoost(80));
        assertFalse(HorseJumpChecks.validBoost(95));
        assertFalse(HorseJumpChecks.validBoost(55));
        assertFalse(HorseJumpChecks.validBoost(101));
        assertFalse(HorseJumpChecks.validBoost(-1));
    }

    @Test
    void everyVanillaChargePasses() {
        Random random = new Random(189);
        ride(false);
        for (int i = 0; i < 20_000; i++) {
            if (random.nextInt(400) == 0) {
                walk(); // dismounted for a tick: the history is unknown again
                wasJump = random.nextBoolean();
                counter = random.nextInt(20) - 10;
            }
            boolean jump = wasJump ? random.nextInt(25) != 0 : random.nextInt(6) == 0;
            ride(jump);
        }
        assertTrue(checks.judged() > 500, "judged " + checks.judged());
        assertTrue(violations.isEmpty(), () -> violations.get(0).detail);
    }

    @Test
    void tapAtFullPowerFails() {
        ride(false);
        ride(true);
        ride(false, 100); // a one-tick tap charges 0
        assertEquals(1, checks.failures());
        assertFalse(violations.get(0).confirmed);
        ride(false);
        ride(true);
        hold(2);
        ride(false, 100); // charged 20
        assertEquals(2, checks.failures());
        assertTrue(violations.get(1).confirmed);
    }

    @Test
    void modernChargeIsReadFromTheInputPackets() {
        modern(true);
        Random random = new Random(121);
        ride(false);
        for (int i = 0; i < 20_000; i++) {
            if (random.nextInt(400) == 0) {
                attach(-1);
                walk();
                attach(9);
            }
            boolean jump = wasJump ? random.nextInt(25) != 0 : random.nextInt(6) == 0;
            ride(jump);
        }
        assertTrue(checks.judged() > 500, "judged " + checks.judged());
        assertTrue(violations.isEmpty(), () -> violations.get(0).detail);
        ride(false);
        for (int i = 0; i < 12; i++) {
            ride(false);
        }
        ride(true);
        ride(false, 100);
        assertEquals(1, checks.failures());
        ride(false);
        ride(false, -1);
        player.clientRidingJump(now, 100);
        ride(false);
        assertEquals(2, checks.failures());
        assertTrue(violations.get(1).confirmed);
    }

    @Test
    void modernWithoutKeysOnlyJudgesThePower() {
        modern(false);
        ride(false);
        ride(true);
        ride(false, 100);
        assertEquals(0, checks.failures());
        ride(true);
        ride(false, 55);
        assertEquals(1, checks.failures());
    }

    @Test
    void fullChargePasses() {
        ride(false);
        ride(true);
        hold(9);
        ride(false);
        ride(false);
        ride(true);
        hold(40);
        ride(false);
        assertEquals(2, checks.judged());
        assertTrue(violations.isEmpty());
    }

    @Test
    void powerNoKeyGivesFails() {
        ride(false);
        ride(true);
        hold(4);
        ride(false, 55);
        assertEquals(1, checks.failures());
        assertTrue(violations.get(0).detail.contains("no held jump key"));
    }

    @Test
    void jumpWithoutReleaseFails() {
        ride(false);
        ride(false);
        now += TICK;
        player.clientRidingJump(now, 0);
        player.clientFlying(now, false, 0, 0, 0, true, 0, 0, false);
        player.clientSteerVehicle(now, 0, 0, false, false);
        assertEquals(1, checks.failures());
        assertTrue(violations.get(0).detail.contains("without holding"));
    }

    @Test
    void releaseBeforeAnyPressIsNotJudgedOnPower() {
        // Mounted while holding the key: the press is unseen, so only the release itself is checked.
        wasJump = true;
        counter = 30;
        power = HorseJumpChecks.power(30);
        ride(true);
        hold(3);
        ride(false);
        assertEquals(1, checks.judged());
        assertTrue(violations.isEmpty());
    }
}
