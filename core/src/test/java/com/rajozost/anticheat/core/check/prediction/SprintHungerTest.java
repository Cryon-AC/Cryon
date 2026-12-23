package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.movement.InputRule;

import org.junit.jupiter.api.Test;

/**
 * SprintA, hunger: 1.8.9 stops the sprint once the client has food 6 or less. Judged only after the client answered
 * the transaction written after that S06, never while an S06 with more food is in flight, and not after a respawn
 * (new player, 20 food) until its own S06 is processed.
 */
class SprintHungerTest {

    private final ClientHasteTest.World world = new ClientHasteTest.World();
    /** Hunger failures only: the test player stands still, which OmniSprint's rule (no forward move) also fails. */
    private int hunger;
    private final PredictionChecks checks = new PredictionChecks(CheckConfig::defaults, v -> {
        if (v.check == CheckType.PREDICTION_A && v.detail.startsWith(InputRule.HUNGER.cheat)) {
            hunger++;
        }
    });
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private long nanos = 1_000_000_000L;
    private short id = -1;

    SprintHungerTest() {
        ctx.addTickListener(checks);
        ctx.addMotionListener(checks);
        ctx.addItemUseListener(checks);
        ctx.addHealthListener(checks);
        ctx.addTickListener((p, n) -> checks.drain(world));
        ctx.serverJoinGame(0L, 1);
    }

    private void health(int food, boolean processed) {
        ctx.serverHealth(nanos, 20.0F, food);
        ctx.serverTransaction(nanos, 0, id, false);
        if (processed) {
            ctx.clientTransaction(nanos + 1, 0, id, true);
        }
        id--;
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

    @Test
    void sprintWithFoodAboveSixPasses() {
        health(7, true);
        ticks(2);
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ticks(20);
        assertEquals(0, hunger);
    }

    @Test
    void sprintAfterProcessedHungerFails() {
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ticks(5);
        // Food 6 sent; the client has not processed it: still allowed.
        health(6, false);
        ticks(10);
        assertEquals(0, hunger);
        // Processed: the client had to stop the sprint before its next flying packet.
        answerAll();
        ticks(10);
        assertTrue(hunger >= 6, "failures " + hunger);
    }

    @Test
    void stoppedSprintPasses() {
        health(3, true);
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_STOP_SPRINTING);
        ticks(20);
        assertEquals(0, hunger);
    }

    @Test
    void foodInFlightIsNotJudged() {
        health(4, true);
        ticks(2);
        // Eating finished: 10 food sent, not processed yet; the client may already sprint.
        health(10, false);
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ticks(20);
        assertEquals(0, hunger);
    }

    @Test
    void respawnStartsWithFullFood() {
        health(2, true);
        ticks(2);
        ctx.serverRespawn(nanos);
        ctx.serverTransaction(nanos, 0, id, false);
        ctx.clientTransaction(nanos + 1, 0, id, true);
        id--;
        ctx.clientEntityAction(nanos, ConnectionEvents.ACTION_START_SPRINTING);
        ticks(20);
        assertEquals(0, hunger);
    }
}
