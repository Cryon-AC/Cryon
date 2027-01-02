package com.rajozost.anticheat.core.check.timer;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.version.Protocols;

import org.junit.jupiter.api.Test;

import java.util.UUID;

/**
 * A 1.21.2+ client whose tick ends are read is put back to one place again and again (it is stuck in a block). Its first
 * tick there sends just what it answers the next teleport with. TimerA and TimerB still count each tick once.
 */
class TimerPutBackTest {

    private static final long TICK = 50_000_000L;
    private static final double Y = 64.9375D;

    private final PlayerContext player = new PlayerContext(new UUID(0L, 1L), "t");
    private final TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
    private long now = TICK;
    private int sent;
    private int answered;
    private int done;

    TimerPutBackTest() {
        player.clientVersion(0L, Protocols.V1_21_11);
        player.clientTickEnd(0L);
        player.serverJoinGame(0L, 1);
        player.addListeners(timer);
        transaction();
        answer();
        tick(64.0D, 30.0F);
        tick(64.0D, 30.0F);
    }

    @Test
    void aTickAtTheTeleportsPlaceIsOne() {
        putBackTwice(30.0F);
    }

    @Test
    void soItIsWhereThePlayerTurnedInBetween() {
        putBackTwice(31.5F);
    }

    private void putBackTwice(float second) {
        putBack(30.0F);
        transaction();
        answerTeleport(30.0F);
        answer();
        putBack(30.0F);
        putBack(second);
        transaction();
        tick(Y, 30.0F);
        answerTeleport(30.0F);
        answerTeleport(second);
        answer();
        tick(Y - 0.0784D, 30.0F);
        assertEquals(done - 1, timer.evaluatedTicks(), "all but the first, which starts the clock");
        assertEquals(0L, player.unansweredTeleports());
    }

    private void putBack(float yaw) {
        player.serverPlayerPosLook(now, 0.5D, Y, 0.5D, yaw, 0.0F, 0);
    }

    private void transaction() {
        player.serverTransaction(now, 0, (short) --sent, false);
    }

    private void answer() {
        player.clientTransaction(now, 0, (short) --answered, true);
    }

    private void answerTeleport(float yaw) {
        player.clientFlying(now, true, 0.5D, Y, 0.5D, true, yaw, 0.0F, false);
    }

    /** As the platform reports it: a tick without a movement packet of its own gets one ({@code ClientTicks}). */
    private void tick(double y, float yaw) {
        now += TICK;
        player.clientFlying(now, true, 0.5D, y, 0.5D, true, yaw, 0.0F, false);
        if (player.ends().moves() == 0) {
            player.clientFlying(now, false, 0.0D, 0.0D, 0.0D, false, 0.0F, 0.0F, player.self().tickGround());
        }
        player.clientTickDone(now);
        done++;
    }
}
