package com.rajozost.anticheat.core.check.autorespawn;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AutoRespawnChecksTest {

    private static final long TICK = 50_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final AutoRespawnChecks checks = new AutoRespawnChecks(CheckConfig::defaults, violations::add);
    private long now;
    private short id;

    AutoRespawnChecksTest() {
        player.addHealthListener(checks);
        player.addDeathListener(checks);
        player.addTickListener(checks);
        player.addStatusListener(checks);
    }

    private short answered;

    private void transaction() {
        id--;
        player.serverTransaction(now, 0, id, false);
    }

    /** Answers every transaction sent so far, oldest first. */
    private void answer() {
        while (answered > id) {
            answered--;
            player.clientTransaction(now, 0, answered, true);
        }
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            now += TICK;
            player.clientFlying(now, false, 0, 0, 0, false, 0, 0, false);
        }
    }

    /** The server kills the player; the client answers the transaction before the S06 in the next frame. */
    private void die() {
        transaction();
        healthZero();
        transaction();
        now += TICK / 2;
        answer();
    }

    /** {@code S06} health 0, as the bridge reports it. */
    private void healthZero() {
        player.serverHealth(now, 0.0F, 20);
        player.serverSelfDeath(now);
    }

    private void respawn() {
        player.clientStatus(now, ConnectionEvents.STATUS_PERFORM_RESPAWN);
        player.serverHealth(now, 20.0F, 20);
    }

    @Test
    void buttonClickAfterTwentyTicksPasses() {
        for (int i = 0; i < 3; i++) {
            ticks(5);
            die();
            ticks(AutoRespawnChecks.BUTTON_TICKS);
            respawn();
        }
        assertEquals(3, checks.judged());
        assertEquals(AutoRespawnChecks.BUTTON_TICKS, checks.fewestTicks());
        assertTrue(violations.isEmpty());
    }

    @Test
    void instantRespawnFails() {
        ticks(5);
        die();
        ticks(1);
        respawn();
        assertEquals(1, checks.failures());
        assertFalse(violations.get(0).confirmed);
        ticks(30);
        die();
        respawn();
        assertEquals(2, checks.failures());
        assertTrue(violations.get(1).confirmed);
        assertTrue(violations.get(1).detail.contains("0 ticks"));
    }

    @Test
    void ticksCountFromTheStatusPacketBeforeTheHealthSync() {
        // A low-TPS server writes the own S1C health 0 with the world tick and the S06 health 0 a server tick later
        // (replay 0008 from mc-test): the client's death screen opened at the S1C, so the 2 flying packets count.
        for (int i = 0; i < 2; i++) {
            ticks(5);
            transaction();
            player.serverSelfDeath(now);
            transaction();
            now += TICK / 2;
            answer();
            ticks(2);
            transaction();
            healthZero();
            transaction();
            answer();
            ticks(AutoRespawnChecks.BUTTON_TICKS - 2);
            respawn();
        }
        assertEquals(2, checks.judged());
        assertEquals(AutoRespawnChecks.BUTTON_TICKS, checks.fewestTicks());
        assertTrue(violations.isEmpty());
    }

    @Test
    void oneTickEarlyFails() {
        die();
        ticks(AutoRespawnChecks.BUTTON_TICKS - 1);
        respawn();
        assertEquals(1, checks.failures());
    }

    @Test
    void respawnBeforeTheDeathWasProcessedIsNotJudged() {
        transaction();
        healthZero();
        ticks(2);
        respawn(); // the client has not answered the transaction before the S06 (a server-forced respawn, or lag)
        assertEquals(0, checks.judged());
    }

    @Test
    void respawnWithoutDeathIsNotJudged() {
        ticks(10);
        player.clientStatus(now, ConnectionEvents.STATUS_PERFORM_RESPAWN);
        player.clientStatus(now, ConnectionEvents.STATUS_OPEN_INVENTORY);
        assertEquals(0, checks.judged());
    }
    @Test
    void repeatedRespawnRequestOnlyJudgesOneDeath() {
        die();
        ticks(AutoRespawnChecks.BUTTON_TICKS);
        respawn();
        player.clientStatus(now, ConnectionEvents.STATUS_PERFORM_RESPAWN);
        assertEquals(1, checks.judged());
        assertTrue(violations.isEmpty());
    }

    @Test
    void longDeathScreenNeverCountsAsRapidRespawn() {
        die();
        ticks(200);
        respawn();
        assertEquals(1, checks.judged());
        assertEquals(200, checks.fewestTicks());
        assertTrue(violations.isEmpty());
    }
}
