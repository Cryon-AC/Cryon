package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;

import org.junit.jupiter.api.Test;

/**
 * PredictionA, Blindness: 1.8.9 never starts a sprint while the player has Blindness (a sprint already running goes on).
 * Judged only once the client processed the effect, never while a change is in flight, not after a respawn, and not
 * for a start right after a stop the server may still echo back in the player's own metadata.
 */
class SprintBlindTest {

    private static final int BLINDNESS = 15;

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    private int blind;
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A && v.detail.startsWith(InputRule.BLIND.cheat)) {
            blind++;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private long nanos = 1_000_000_000L;
    private short id = -1;

    SprintBlindTest() {
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
    }

    private void transaction(boolean processed) {
        ctx.serverTransaction(nanos, 0, id, false);
        if (processed) {
            ctx.clientTransaction(nanos + 1, 0, id, true);
        }
        id--;
    }

    private void blindness(boolean on, boolean processed) {
        if (on) {
            ctx.serverEntityEffect(nanos, 1, BLINDNESS, 0);
        } else {
            ctx.serverRemoveEntityEffect(nanos, 1, BLINDNESS);
        }
        transaction(processed);
    }

    private void answerAll() {
        for (short i = (short) (id + 1); i < 0; i++) {
            ctx.clientTransaction(nanos, 0, i, true);
        }
    }

    private void ticks(int n) {
        for (int i = 0; i < n; i++) {
            ctx.clientFlying(nanos, true, 0.5, 0.0, 0.5, true, 0.0F, 0.0F, true);
            nanos += 50_000_000L;
        }
    }

    private void start() {
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ticks(5);
    }

    private void stop() {
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_STOP_SPRINTING);
        ticks(1);
    }

    @Test
    void startWhileBlindFails() {
        // Sent right after the join, before the first tick: counts for the new player.
        blindness(true, true);
        ticks(2);
        start();
        assertEquals(1, blind);
    }

    @Test
    void blindnessInFlightIsNotJudged() {
        blindness(true, false);
        ticks(2);
        start();
        assertEquals(0, blind);
        // Processed now; the sprint started before is allowed to go on.
        answerAll();
        ticks(10);
        assertEquals(0, blind);
    }

    @Test
    void removedBlindnessPasses() {
        blindness(true, true);
        ticks(2);
        blindness(false, true);
        ticks(2);
        start();
        assertEquals(0, blind);
    }

    @Test
    void removalInFlightIsNotJudged() {
        blindness(true, true);
        ticks(2);
        blindness(false, false);
        start();
        assertEquals(0, blind);
    }

    @Test
    void startRightAfterStopMayBeTheEcho() {
        start();
        blindness(true, true);
        ticks(2);
        // The server may echo the old sprint state back: the client is sprinting again without a start.
        stop();
        start();
        assertEquals(0, blind);
        // Once the client answered a transaction written after the stop, a start is its own.
        stop();
        transaction(true);
        ticks(1);
        start();
        assertEquals(1, blind);
    }

    @Test
    void respawnClearsBlindness() {
        blindness(true, true);
        ticks(2);
        ctx.serverRespawn(nanos);
        transaction(true);
        ticks(1);
        start();
        assertEquals(0, blind);
    }
}
