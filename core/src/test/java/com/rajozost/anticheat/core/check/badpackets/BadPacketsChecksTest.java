package com.rajozost.anticheat.core.check.badpackets;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BadPacketsChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final BadPacketsChecks checks = new BadPacketsChecks(CheckConfig::defaults, violations::add);

    BadPacketsChecksTest() {
        player.addListeners(checks);
    }

    private void click(long ms, int window, int action) {
        player.clientClickAction(ms * MS, action);
        player.clientWindowClick(ms * MS, window, 10, 0, 0);
    }

    /** A teleport after transaction {@code id}, which the client then answers (so it has processed the teleport). */
    private void teleport(int id, double x, float yaw, float pitch, int flags) {
        player.serverTransaction(id * -50L * MS, 0, (short) id, false);
        player.serverPlayerPosLook(id * -50L * MS, x, 70, 5, yaw, pitch, flags);
    }

    private void teleportAnswer(int id, double x, float yaw, float pitch) {
        answer(id);
        player.clientFlying(id * -50L * MS + 40 * MS, true, x, 70, 5, true, yaw, pitch, false);
    }

    private void send(int from, int to) {
        for (int id = from; id >= to; id--) {
            player.serverTransaction(-id * 50 * MS, 0, (short) id, false);
        }
    }

    private void answer(int id) {
        player.clientTransaction(-id * 50 * MS + 30 * MS, 0, (short) id, true);
    }

    @Test
    void answersInOrderPass() {
        send(-1, -500);
        for (int id = -1; id >= -500; id--) {
            answer(id);
        }
        assertEquals(500, checks.judged(CheckType.BADPACKETS_A));
        assertTrue(violations.isEmpty());
    }

    @Test
    void skippedAnswersFail() {
        send(-1, -20);
        answer(-1);
        answer(-4); // -2 and -3 dropped
        assertEquals(1, checks.failures(CheckType.BADPACKETS_A));
        assertFalse(violations.get(0).confirmed);
        assertEquals(2.0D, violations.get(0).magnitude, 0.0D);
        answer(-5);
        answer(-9); // -6 to -8 dropped
        assertEquals(2, checks.failures(CheckType.BADPACKETS_A));
        assertTrue(violations.get(1).confirmed);
    }

    @Test
    void oneSkippedAnswerEveryTenSecondsConfirmsA() {
        send(-1, -500);
        for (int id = -1; id >= -500; id--) {
            if (id % 200 != 0) {
                answer(id);
            }
        }
        assertEquals(2, checks.failures(CheckType.BADPACKETS_A));
        assertEquals(1, checks.violations(CheckType.BADPACKETS_A));
    }

    /**
     * Two ticks, then transactions every 50 ms on a 30 ms line; the client answers in the frames {@code frameMs} apart and
     * sends no flying packet.
     */
    private void silentFor(long ms, long frameMs) {
        player.clientFlying(MS, true, 1, 70, 1, true, 0, 0, true);
        player.clientFlying(51 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        silence(100, ms, frameMs);
    }

    private void silence(long from, long ms, long frameMs) {
        int id = (int) (-from / 50);
        int answered = id;
        for (long t = from; t < from + ms; t += 10) {
            if (t % 50 == 0) {
                player.serverTransaction(t * MS, 0, (short) id--, false);
            }
            if (t % frameMs == 0) {
                // Read what was written 30 ms ago or earlier.
                while (answered > id && -answered * 50L + 30 <= t) {
                    player.clientTransaction(t * MS + MS, 0, (short) answered--, true);
                }
            }
        }
    }

    @Test
    void answeringFramesWithoutMovementPacketsFailY() {
        silentFor(3000, 10);
        assertEquals(4, checks.failures(CheckType.BADPACKETS_Y));
        assertTrue(checks.violations(CheckType.BADPACKETS_Y) > 0);
    }

    @Test
    void longFramesProveNoTicksY() {
        silentFor(6000, 600);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
    }

    @Test
    void oneFrozenFrameIsNoSilenceY() {
        player.clientFlying(MS, true, 1, 70, 1, true, 0, 0, true);
        player.clientFlying(51 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        send(-2, -100);
        for (int id = -2; id >= -100; id--) {
            player.clientTransaction(5000 * MS, 0, (short) id, true); // the first frame after a 5 s freeze
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
    }

    @Test
    void aDeadPlayerStopsTickingY() {
        player.clientFlying(MS, true, 1, 70, 1, true, 0, 0, true);
        player.serverSelfDeath(20 * MS);
        player.clientFlying(51 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        silence(100, 5000, 10);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
    }

    @Test
    void notJudgedUntilTheFirstTickAfterATeleportY() {
        player.clientFlying(MS, true, 1, 70, 1, true, 0, 0, true);
        player.clientFlying(51 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        player.serverPlayerPosLook(60 * MS, 500, 70, 500, 0, 0, 0);
        player.clientFlying(90 * MS, true, 500, 70, 500, true, 0, 0, false);
        silence(100, 5000, 10);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
    }

    @Test
    void aCameraOnAnotherEntitySendsNoneY() {
        player.serverJoinGame(0, 7);
        player.clientFlying(MS, true, 1, 70, 1, true, 0, 0, true);
        player.clientFlying(51 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        player.serverCamera(60 * MS, 99);
        silence(100, 5000, 10);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
    }

    /** A proxy names a 1.21.11 client that still loads its world: what it sends until its first tick is dropped. */
    @Test
    void aClientNamedWhileItLoadsItsWorldIsNoSilenceY() {
        player.clientFlying(MS, false, 0, 0, 0, false, 0, 0, true);
        player.clientFlying(51 * MS, false, 0, 0, 0, false, 0, 0, true);
        player.clientVersion(80 * MS, Protocols.V1_21_11);
        silence(100, 8000, 10);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Y));
        // Once it ticks, 2.5 s without a packet fail as for every client that skips idle ticks.
        player.clientFlying(8200 * MS, true, 1, 70, 1, true, 0, 0, true);
        player.clientFlying(8250 * MS, true, 1.1D, 70, 1, false, 0, 0, true);
        silence(8300, 6000, 10);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_Y));
    }

    /** Transactions from 0 ms, answered until 2 s, ticks throughout, a keep-alive every 2 s that is always answered. */
    private void stopAnswering(long untilMs) {
        int id = -1;
        for (long t = 0; t < untilMs; t += 50, id--) {
            player.serverTransaction(t * MS, 0, (short) id, false);
            if (t % 2000 == 1000) {
                player.serverKeepAlive(t * MS + MS, t);
                player.clientKeepAlive(t * MS + 15 * MS, t);
            }
            if (t < 2000) {
                player.clientTransaction(t * MS + 20 * MS, 0, (short) id, true);
            }
            player.clientFlying(t * MS + 25 * MS, true, t / 1000.0D, 0, 0, false, 0, 0, true);
        }
    }

    @Test
    void aFrameIsLeftToAnswerB() {
        stopAnswering(3900); // the keep-alive of 3 s, then 19 ticks
        assertEquals(0, checks.failures(CheckType.BADPACKETS_B));
    }

    @Test
    void stoppedTransactionsFailAgainB() {
        stopAnswering(9100);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_B));
        assertEquals(1, checks.violations(CheckType.BADPACKETS_B));
    }

    @Test
    void ignoredTeleportWithADroppedAnswerFailsM() {
        teleport(-1, 5, 90.0F, 10.0F, 0);
        teleportAnswer(-1, 5, 90.0F, 10.0F);
        teleport(-2, 5, 90.0F, 10.0F, 0);
        player.serverTransaction(-110 * MS, 0, (short) -3, false);
        player.serverTransaction(-105 * MS, 0, (short) -4, false);
        answer(-4);
        player.clientFlying(-100 * MS, true, 1, 70, 5, true, 12.0F, 10.0F, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_M));
        assertEquals(1, checks.failures(CheckType.BADPACKETS_A));
    }

    @Test
    void repeatedOrMadeUpAnswersFail() {
        send(-1, -5);
        answer(-1);
        answer(-1); // twice
        answer(-30000); // never sent
        assertEquals(2, checks.failures(CheckType.BADPACKETS_A));
        assertEquals(1, checks.violations(CheckType.BADPACKETS_A));
    }

    /** One client tick every 50 ms from {@code from} to {@code to}, with the server writing one transaction per tick. */
    private void tickAndSend(long fromMs, long toMs, int[] nextId) {
        for (long t = fromMs; t < toMs; t += 50) {
            player.serverTransaction(t * MS, 0, (short) nextId[0]--, false);
            player.clientFlying(t * MS + 20 * MS, true, t / 1000.0D, 0, 0, false, 0, 0, true); // walking: 0.05 a tick
        }
    }

    @Test
    void transactionsCancelledWhileTickingFailB() {
        int[] next = {-1};
        // A connection with a 20 ms round trip: every transaction answered before the next tick.
        for (long t = 0; t < 2000; t += 50) {
            player.serverTransaction(t * MS, 0, (short) next[0], false);
            player.clientTransaction(t * MS + 20 * MS, 0, (short) next[0]--, true);
            player.clientFlying(t * MS + 25 * MS, true, t / 1000.0D, 0, 0, false, 0, 0, true); // walking: 0.05 a tick
        }
        // Then the client stops answering, but keeps ticking.
        tickAndSend(2000, 14000, next);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_B), "one failure per unanswered transaction");
        assertTrue(violations.get(violations.size() - 1).magnitude > 10000.0D);
    }

    @Test
    void slowDownlinkDoesNotFailB() {
        int[] next = {-1};
        for (long t = 0; t < 2000; t += 50) {
            player.serverTransaction(t * MS, 0, (short) next[0], false);
            player.clientTransaction(t * MS + 20 * MS, 0, (short) next[0]--, true);
            player.clientFlying(t * MS + 25 * MS, true, t / 1000.0D, 0, 0, false, 0, 0, true); // walking: 0.05 a tick
        }
        // Chunk data queues the transactions of 4 s behind it (or TCP retransmits them) while the uplink stays smooth;
        // then they all arrive.
        int first = next[0];
        tickAndSend(2000, 6000, next);
        for (int id = first; id > next[0]; id--) {
            player.clientTransaction(6010 * MS, 0, (short) id, true);
        }
        tickAndSend(6000, 8000, next);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_B));
    }

    @Test
    void frozenClientDoesNotFailB() {
        int[] next = {-1};
        for (long t = 0; t < 2000; t += 50) {
            player.serverTransaction(t * MS, 0, (short) next[0], false);
            player.clientTransaction(t * MS + 20 * MS, 0, (short) next[0]--, true);
            player.clientFlying(t * MS + 25 * MS, true, t / 1000.0D, 0, 0, false, 0, 0, true); // walking: 0.05 a tick
        }
        // 3 s without ticks or answers (a freeze), then everything at once, answers first.
        int first = next[0];
        for (long t = 2000; t < 5000; t += 50) {
            player.serverTransaction(t * MS, 0, (short) next[0]--, false);
        }
        for (int id = first; id > next[0]; id--) {
            player.clientTransaction(5000 * MS, 0, (short) id, true);
        }
        tickAndSend(5010, 6000, next);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_B));
    }

    // ---- BadPacketsC/D/E -------------------------------------------------------------------------------------------

    private void tick(boolean pos, boolean look, float yaw, float pitch) {
        player.clientFlying(0, pos, 1, 64, 1, look, yaw, pitch, true);
    }

    @Test
    void vanillaMovementPasses() {
        for (int i = 0; i < 400; i++) {
            // Position every 20 ticks when standing still, a new rotation in most ticks.
            tick(i % 20 == 0, i % 3 != 0, i * 0.15F, (i % 50) - 25.0F);
        }
        assertTrue(violations.isEmpty(), violations.toString());
        assertEquals(400, checks.judged(CheckType.BADPACKETS_C));
    }

    @Test
    void positionOmittedForTwentyOneTicksFailsE() {
        tick(true, false, 0, 0);
        for (int i = 0; i < 20; i++) {
            tick(false, false, 0, 0);
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_E));
        tick(false, false, 0, 0);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_E));
        for (int i = 0; i < 21; i++) {
            tick(false, false, 0, 0);
        }
        assertEquals(2, checks.failures(CheckType.BADPACKETS_E));
        assertTrue(violations.get(1).confirmed);
    }

    private void at(double x, double y, double z, boolean onGround) {
        player.clientFlying(0, true, x, y, z, false, 0, 0, onGround);
    }

    @Test
    void positionWithoutMovingFailsL() {
        at(1, 64, 1, true);
        at(1, 64, 1.0301, true); // moved more than 0.03: vanilla sends it
        assertEquals(0, checks.failures(CheckType.BADPACKETS_L));
        at(1, 64, 1.0301, true); // NoFall-style resend of the same position
        assertEquals(1, checks.failures(CheckType.BADPACKETS_L));
        at(1, 64.00001, 1.0301, false); // packet Criticals offset
        assertEquals(2, checks.failures(CheckType.BADPACKETS_L));
        assertTrue(violations.get(1).confirmed);
        assertEquals(3, checks.judged(CheckType.BADPACKETS_L));
    }

    @Test
    void heartbeatPositionPassesL() {
        at(5, 64, 5, true);
        for (int i = 0; i < 19; i++) {
            tick(false, false, 0, 0);
        }
        at(5, 64, 5, true); // positionUpdateTicks reached 20
        at(5, 64, 5.02, true);
        at(5, 64, 5.06, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_L));
        assertEquals("BadPacketsL", violations.get(0).check.id());
    }

    @Test
    void unchangedRotationFailsD() {
        tick(false, true, 10.0F, 5.0F);
        tick(false, true, 11.0F, 5.0F);
        tick(false, true, 11.0F, 5.0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_D));
    }

    @Test
    void wrappedYawFailsV() {
        tick(false, true, 178.0F, 5.0F);
        tick(false, true, 179.5F, 5.0F);
        tick(false, true, -179.0F, 5.0F); // 181.5 sent as -178.5: a turn of -358.5
        assertEquals(1, checks.failures(CheckType.BADPACKETS_V));
        // Two whole turns: an accumulated yaw of 731 sent as 12 after a quiet tick.
        tick(false, true, 730.0F, 5.0F); // a 909 degree turn is no whole turn
        tick(false, true, 731.0F, 5.0F);
        tick(false, true, 12.0F, 5.0F);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_V));
    }

    @Test
    void wrapFromAccumulatedYawFailsV() {
        tick(false, true, 500.0F, 5.0F);
        tick(false, true, 501.0F, 5.0F);
        tick(false, true, 142.0F, 5.0F); // 502 sent as 142
        assertEquals(1, checks.failures(CheckType.BADPACKETS_V));
    }

    @Test
    void humanTurnsPassV() {
        // A fast flick: big turns in a row, and a 340 degree spin out of a fast tick.
        tick(false, true, 0.0F, 5.0F);
        tick(false, true, 60.0F, 5.0F);
        tick(false, true, 400.0F, 5.0F);
        // A 200 degree turn from a quiet tick is no whole turn.
        tick(false, true, 401.0F, 5.0F);
        tick(false, true, 601.0F, 5.0F);
        // A tick without a look in between keeps the quiet baseline.
        tick(false, false, 0, 0);
        tick(false, true, 602.0F, 5.0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_V));
        assertEquals(4, checks.judged(CheckType.BADPACKETS_V));
    }

    @Test
    void aTurnMadeWhileTheGameHungPassesV() {
        long[] at = {1, 51, 101, 400, 400, 400, 451, 501};
        float[] yaw = {487.0F, 488.0F, 487.6F, 488.0F, 488.0F, 488.0F, 122.4F, 122.6F};
        for (int i = 0; i < at.length; i++) {
            // The ticks a hung frame owes come at once, all before its mouse movement: the next one gets a whole turn.
            boolean look = i < 4 || i > 5;
            player.clientFlying(at[i] * MS, true, 1 + 0.1D * i, 70, 1, look, yaw[i], 5.0F, true);
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_V));
        player.clientFlying(551 * MS, true, 2, 70, 1, true, 123.0F, 5.0F, true);
        player.clientFlying(601 * MS, true, 2.1D, 70, 1, true, 482.5F, 5.0F, true);
        player.clientFlying(651 * MS, true, 2.2D, 70, 1, true, 122.6F, 5.0F, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_V)); // out of a fast tick
        player.clientFlying(701 * MS, true, 2.3D, 70, 1, true, 122.9F, 5.0F, true);
        player.clientFlying(751 * MS, true, 2.4D, 70, 1, true, -237.0F, 5.0F, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_V));
    }

    @Test
    void teleportRotationPassesV() {
        tick(true, true, 900.0F, 5.0F);
        tick(true, true, 901.0F, 5.0F);
        player.serverTransaction(0, 0, (short) -1, false);
        player.serverPlayerPosLook(0, 5, 70, 5, 181.0F, 5.0F, 0);
        answer(-1);
        player.clientFlying(40 * MS, true, 5, 70, 5, true, 181.0F, 5.0F, false); // yaw % 360 set by the teleport
        tick(true, true, 182.0F, 5.0F);
        tick(true, true, 183.0F, 5.0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_V));
    }

    @Test
    void teleportResetsRotationBaseline() {
        tick(true, true, 10.0F, 5.0F);
        player.serverPlayerPosLook(0, 5, 70, 5, 10.0F, 5.0F, 0);
        // Not yet processed: the answer arrives after the client acknowledged the transaction before the teleport.
        tick(true, true, 10.0F, 5.0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_D));
    }

    @Test
    void pitchBeyondNinetyFailsC() {
        tick(false, true, 0, 80.0F);
        tick(false, true, 0, 91.0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void pitchBeyondNinetyFromTheStartFailsC() {
        tick(false, true, 0, 120.0F);
        tick(false, true, 5, 150.0F); // a Derp that was on from the join: every look counts
        tick(false, true, 10, -170.0F);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void teleportPitchBeyondNinetyPasses() {
        teleport(-1, 5, 90.0F, 100.0F, 0);
        teleportAnswer(-1, 5, 90.0F, 100.0F);
        player.serverTransaction(-30 * MS, 0, (short) -2, false);
        answer(-2); // the teleport is certainly applied: the ticks after it are judged
        player.clientFlying(-10 * MS, true, 5, 70, 5, true, 90.0F, 100.0F, true); // reported before a frame clamps it
        player.clientFlying(40 * MS, true, 5, 70, 5, true, 91.0F, 90.0F, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_C));
        player.clientFlying(90 * MS, true, 5, 70, 5, true, 92.0F, 100.5F, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void repeatedOrInvalidSlotFails() {
        player.clientHeldItemChange(0, 3);
        player.clientHeldItemChange(0, 4);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_D));
        player.clientHeldItemChange(0, 4);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_D));
        player.clientHeldItemChange(0, 9);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void attackOnItselfFailsC() {
        player.serverJoinGame(0, 7);
        tick(true, true, 0, 0);
        player.clientSwing(0);
        player.clientAttack(0, 7);
        tick(false, true, 1, 0);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void rightClickOnItselfFailsC() {
        player.serverJoinGame(0, 7);
        tick(true, true, 0, 0);
        player.clientInteractEntity(0, 7, true, 0.1F, 1.2F, 0.3F);
        player.clientInteractEntity(0, 7, false, 0F, 0F, 0F);
        tick(false, true, 1, 0);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
        player.clientInteractEntity(0, 8, false, 0F, 0F, 0F);
        tick(false, true, 2, 0);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void twoSprintActionsInOneTickFailF() {
        tick(true, true, 0F, 0F);
        player.clientEntityAction(0, ConnectionEvents.ACTION_STOP_SPRINTING);
        tick(true, false, 0F, 0F);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SNEAKING);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_F));
        player.clientEntityAction(0, ConnectionEvents.ACTION_STOP_SPRINTING);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_F));
    }

    private void block() {
        player.traceItemUse(0, ConnectionEvents.USE_BLOCK);
        player.clientBlockPlace(0, ConnectionEvents.PLACE_FACE_USE_ITEM);
    }

    @Test
    void blockingStopsSprintInItsTickPassesG() {
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, true, 0F, 0F);
        block();
        player.clientEntityAction(0, ConnectionEvents.ACTION_STOP_SPRINTING);
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        player.clientDigging(0, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_G));
        assertEquals(2, checks.judged(CheckType.BADPACKETS_G));
    }

    @Test
    void slotChangeEndsBlockSilentlyPassesG() {
        tick(true, true, 0F, 0F);
        block();
        tick(true, false, 0F, 0F);
        // Scrolling away ends the use in the client's tick; its C09 is sent at the start of the next one.
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        player.clientHeldItemChange(0, 3);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_G));
    }

    /** An {@code S09} to the slot in hand may take back a switch of the client's own, which ended the block. */
    @Test
    void theServersSlotMayHideASwitchFromG() {
        player.clientHeldItemChange(0, 0);
        tick(true, true, 0F, 0F);
        block();
        tick(true, false, 0F, 0F);
        player.serverHeldItemChange(0, 0);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_G));
    }

    /** A block that begins while the durability packet of the last hit is on its way ends with that packet. */
    @Test
    void blockBehindASlotPacketIsJudgedByGUntilTheClientHasIt() {
        player.clientHeldItemChange(0, 0);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, true, 0F, 0F);
        player.serverTransaction(0, 0, (short) -7, false);
        player.serverSetSlot(0, 0, 36);
        block();
        player.clientEntityAction(0, ConnectionEvents.ACTION_STOP_SPRINTING);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.judged(CheckType.BADPACKETS_G));
        // The packet arrives: the block ends without a release, and the sprint starts again.
        player.serverTransaction(0, 0, (short) -8, false);
        player.clientTransaction(0, 0, (short) -7, true);
        player.clientTransaction(0, 0, (short) -8, true);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_G));
        // The same with the sprint back before the packet: the release is missing.
        player.serverTransaction(0, 0, (short) -9, false);
        player.serverSetSlot(0, 0, 36);
        block();
        player.clientEntityAction(0, ConnectionEvents.ACTION_STOP_SPRINTING);
        tick(true, false, 0F, 0F);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_G));
    }

    @Test
    void sprintKeptWhileBlockingFailsGOncePerBlock() {
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, true, 0F, 0F);
        block();
        for (int i = 0; i < 10; i++) {
            tick(true, false, 0F, 0F);
        }
        assertEquals(1, checks.failures(CheckType.BADPACKETS_G));
        player.clientDigging(0, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        tick(true, false, 0F, 0F);
        block();
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_G));
    }

    @Test
    void clickThatCannotMoveTheSwordKeepsTheBlockForG() {
        // Review 2026-12-20: any window click counted as a silent end of the block.
        player.clientHeldItemChange(0, 0);
        player.clientEntityAction(0, ConnectionEvents.ACTION_START_SPRINTING);
        tick(true, true, 0F, 0F);
        block();
        tick(true, false, 0F, 0F);
        player.clientWindowClick(0, 7, 12, 0, 0); // a window the server never opened
        tick(true, false, 0F, 0F);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_G));
    }

    @Test
    void attackWithInventoryOpenFailsH() {
        tick(true, true, 0F, 0F);
        player.clientSwing(0);
        player.clientAttack(0, 5);
        player.clientStatus(0, ConnectionEvents.STATUS_OPEN_INVENTORY);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_H));
        player.clientSwing(0);
        player.clientAttack(0, 5);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_H));
        // Not again until the window is proven open again.
        player.clientSwing(0);
        tick(true, false, 0F, 0F);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_H));
        player.clientWindowClick(0, 0, 36, 0, 0);
        player.clientSwing(0);
        tick(true, false, 0F, 0F);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_H));
        player.clientCloseWindow(0, 0);
        player.clientSwing(0);
        tick(true, false, 0F, 0F);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_H));
    }

    @Test
    void clickInFlightAfterServerCloseDoesNotProveH() {
        player.serverOpenWindow(0, 3);
        player.serverTransaction(0, 0, (short) -1, false);
        player.clientTransaction(0, 0, (short) -1, true);
        player.clientWindowClick(0, 3, 0, 0, 0);
        tick(true, true, 0F, 0F);
        // The server closes the chest; a click sent before the client processed that arrives after it.
        player.serverCloseWindow(0, 3);
        player.serverTransaction(0, 0, (short) -2, false);
        player.clientWindowClick(0, 3, 1, 0, 0);
        player.clientTransaction(0, 0, (short) -2, true);
        player.clientSwing(0);
        player.clientAttack(0, 5);
        tick(true, false, 0F, 0F);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_H));
    }

    @Test
    void releaseWithoutUseFails() {
        player.clientBlockPlace(0, ConnectionEvents.PLACE_FACE_USE_ITEM);
        player.clientDigging(1, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_I));
        player.clientDigging(2, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_I));
        player.clientBlockPlace(3, ConnectionEvents.PLACE_FACE_USE_ITEM);
        player.clientDigging(4, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_I));
        assertEquals(3, checks.judged(CheckType.BADPACKETS_I));
    }

    @Test
    void firstReleaseOfAMidSessionTraceIsNotJudged() {
        player.clientDigging(1, ConnectionEvents.DIG_RELEASE_USE_ITEM);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_I));
        assertEquals(0, checks.judged(CheckType.BADPACKETS_I));
    }

    @Test
    void teleportAnsweredWithTheServerRotationPasses() {
        teleport(-1, 5, 400.0F, -30.0F, 0);
        teleportAnswer(-1, 5, 40.0F, -30.0F); // setPositionAndRotation stores yaw % 360
        assertEquals(1, checks.judged(CheckType.BADPACKETS_J));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_J));
    }

    /**
     * A spawn plugin teleports in PlayerJoinEvent before the session exists: the client's answer (C06 at the spot, in
     * the teleport's rotation) and its next tick (same spot and rotation: the answer does not set lastReported*) look
     * like two ticks. Neither is a repeat: until the client answers the session's first transaction it may apply
     * teleports the session never saw. After that the rules hold again.
     */
    @Test
    void unseenJoinTeleportIsNoRepeat() {
        player.serverJoinGame(0, 7);
        player.clientFlying(1 * MS, true, 8.5, 64.902, 8.5, false, 0F, 0F, false); // world spawn, terrain loading
        player.clientFlying(2 * MS, true, -200.5, 4, -200.5, true, 135F, 10F, false); // answer to the unseen S08
        player.clientFlying(3 * MS, true, -200.5, 4, -200.5, true, 135F, 10F, false); // next tick
        player.serverPlayerPosLook(4 * MS, -200.5, 4, -200.5, 135F, 10F, 0); // the join S08
        player.clientFlying(5 * MS, true, -200.5, 3.902, -200.5, false, 0F, 0F, false);
        player.clientFlying(6 * MS, true, -200.5, 4, -200.5, true, 135F, 10F, false); // its answer
        player.serverTransaction(7 * MS, 0, (short) -1, false);
        player.clientTransaction(8 * MS, 0, (short) -1, true);
        player.clientFlying(9 * MS, true, -200.5, 4, -200.5, false, 0F, 0F, false);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_D));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_L));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_M));
        player.clientFlying(10 * MS, true, -200.4, 4, -200.5, true, 136F, 10F, false);
        player.clientFlying(11 * MS, true, -200.4, 4, -200.5, true, 136F, 10F, false); // now a repeat
        assertEquals(1, checks.failures(CheckType.BADPACKETS_D));
        assertEquals(1, checks.failures(CheckType.BADPACKETS_L));
    }

    @Test
    void ignoredTeleportFailsM() {
        teleport(-1, 5, 90.0F, 10.0F, 0);
        teleportAnswer(-1, 5, 90.0F, 10.0F); // answered: passes
        teleport(-2, 6, 90.0F, 10.0F, 0);
        player.serverTransaction(-110 * MS, 0, (short) -3, false); // written after the second S08
        answer(-2);
        answer(-3); // the client processed the S08 but never sent its C06
        assertEquals(0, checks.failures(CheckType.BADPACKETS_M));
        player.clientFlying(-100 * MS, true, 1, 70, 5, true, 12.0F, 10.0F, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_M));
        assertEquals(1, player.unansweredTeleports());
        player.clientFlying(-50 * MS, true, 2, 70, 5, true, 13.0F, 10.0F, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_M), "one failure per ignored teleport");
    }

    @Test
    void setbackBurstLostWithSkippedTransactionsIsNoEvidence() {
        teleport(-1, 5, 90.0F, 10.0F, 0);
        teleportAnswer(-1, 5, 90.0F, 10.0F);
        player.serverTransaction(-112 * MS, 0, (short) -2, false);
        for (int i = 0; i < 5; i++) {
            player.serverPlayerPosLook(-111 * MS, 5, 70, 5, 90.0F, 10.0F, 0); // stuck in a block, back to the same place
        }
        player.serverTransaction(-110 * MS, 0, (short) -3, false);
        player.serverTransaction(-105 * MS, 0, (short) -4, false);
        answer(-4);
        player.clientFlying(-100 * MS, true, 1, 70, 5, true, 12.0F, 10.0F, true);
        assertEquals(5, player.unansweredTeleports());
        assertEquals(0, checks.failures(CheckType.BADPACKETS_M));
        assertEquals(1, checks.failures(CheckType.BADPACKETS_A));
        assertEquals(0.0D, checks.buffer(CheckType.BADPACKETS_A), 0.0D);
    }

    @Test
    void attackWhileDeadFailsN() {
        player.serverTransaction(-500 * MS, 0, (short) -1, false);
        player.serverSelfDeath(-500 * MS);
        player.serverTransaction(-450 * MS, 0, (short) -2, false);
        answer(-1);
        player.clientAttack(-440 * MS, 7); // the death is not certainly processed yet
        player.clientFlying(-430 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_N));
        answer(-2); // processed the death: the death screen is open
        player.clientSwing(-420 * MS);
        player.clientAttack(-420 * MS, 7);
        player.clientFlying(-400 * MS, true, 2, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_N), "one failure per tick");
        assertTrue(violations.get(violations.size() - 1).detail.startsWith("swung its arm while dead"));
        player.serverTransaction(-350 * MS, 0, (short) -3, false);
        player.serverRespawn(-350 * MS);
        player.serverTransaction(-300 * MS, 0, (short) -4, false);
        answer(-3);
        answer(-4); // respawned
        player.clientAttack(-280 * MS, 7);
        player.clientFlying(-260 * MS, true, 3, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_N));
    }

    @Test
    void steeringOnlyWithKeyValuesPassesP() {
        float sneak = (float) (1.0D * 0.3D) * 0.98F;
        float[][] legit = {{0, 0}, {0, 0.98F}, {0.98F, -0.98F}, {-0.98F, 0.98F}, {sneak, -sneak}, {0, -sneak}};
        long t = -500;
        for (float[] v : legit) {
            player.clientSteerVehicle(t++ * MS, v[0], v[1], false, false);
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_P));
        assertEquals(legit.length, checks.judged(CheckType.BADPACKETS_P));
        assertTrue(RidingRules.validSteer(0.2F * 0.98F), "item slowdown is allowed");
        assertFalse(RidingRules.validSteer(1.0F), "full input without the 0.98 factor");
        assertFalse(RidingRules.validSteer(0.5F * 0.98F), "half input");
    }

    @Test
    void scaledOrBrokenSteeringFailsP() {
        player.clientSteerVehicle(-500 * MS, 0, 1.96F, false, false); // vehicle speed x2
        player.clientSteerVehicle(-499 * MS, Float.NaN, 0.98F, false, false);
        player.clientSteerVehicle(-498 * MS, 0.5F, 0, false, false); // analog value
        assertEquals(3, checks.failures(CheckType.BADPACKETS_P));
        assertTrue(checks.violations(CheckType.BADPACKETS_P) > 0, "confirmed from the second failure");
    }

    @Test
    void digStoppedWithoutStartFailsX() {
        // The first stop only learns the state (a trace may begin mid-dig).
        player.clientDigging(-700 * MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(-690 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_X));
        // Vanilla: START, ABORT; START, FINISH; clickBlock's ABORT before a new START.
        player.clientDigging(-680 * MS, ConnectionEvents.DIG_START);
        player.clientFlying(-670 * MS, true, 1, 70, 5, true, 0, 0, true);
        player.clientDigging(-660 * MS, ConnectionEvents.DIG_ABORT);
        player.clientDigging(-659 * MS, ConnectionEvents.DIG_START);
        player.clientFlying(-650 * MS, true, 1, 70, 5, true, 0, 0, true);
        player.clientDigging(-640 * MS, ConnectionEvents.DIG_FINISH);
        player.clientFlying(-630 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_X));
        // A second FINISH without a START (a rebreak), then ABORT spam, once per tick.
        player.clientDigging(-625 * MS, ConnectionEvents.DIG_FINISH);
        player.clientFlying(-624 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_X));
        player.clientDigging(-620 * MS, ConnectionEvents.DIG_ABORT);
        player.clientDigging(-619 * MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(-610 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_X));
        assertTrue(checks.violations(CheckType.BADPACKETS_X) > 0, "confirmed from the second failure");
    }

    /**
     * onPlayerDamageBlock asks isHittingPosition, not isHittingBlock: with the button held, a crosshair that left the
     * block (ABORT) and came back digs on without a new START.
     */
    @Test
    void digResumedAfterAnAbortPassesX() {
        long t = -900 * MS;
        for (int dig = 0; dig < 5; dig++) {
            player.clientDigging(t += MS, ConnectionEvents.DIG_START);
            player.clientFlying(t += MS, true, 1, 70, 5, true, 0, 0, true);
            player.clientDigging(t += MS, ConnectionEvents.DIG_ABORT);
            player.clientFlying(t += MS, true, 1, 70, 5, true, 0, 0, true);
            player.clientDigging(t += MS, ConnectionEvents.DIG_FINISH);
            player.clientFlying(t += MS, true, 1, 70, 5, true, 0, 0, true);
        }
        assertEquals(0, checks.failures(CheckType.BADPACKETS_X));
        // isHittingBlock stays false while it digs on: another ABORT needs a START.
        player.clientDigging(t += MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(t + MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_X));
    }

    /** A refused break puts the block back: 1.14+ clients keep the block after a FINISH and dig on without a START. */
    @Test
    void secondFinishIsJudgedOnlyWhereTheClientForgetsTheBlockX() {
        player.clientVersion(-950 * MS, 768);
        player.clientDigging(-900 * MS, ConnectionEvents.DIG_START);
        player.clientDigging(-890 * MS, ConnectionEvents.DIG_FINISH);
        player.clientFlying(-880 * MS, true, 1, 70, 5, true, 0, 0, true);
        player.clientDigging(-870 * MS, ConnectionEvents.DIG_FINISH);
        player.clientFlying(-860 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_X));
        player.clientDigging(-850 * MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(-840 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_X));
    }

    @Test
    void joinForgetsTheDigStateX() {
        player.clientDigging(-700 * MS, ConnectionEvents.DIG_START);
        player.clientDigging(-690 * MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(-680 * MS, true, 1, 70, 5, true, 0, 0, true);
        player.serverJoinGame(-600 * MS, 7);
        player.clientDigging(-500 * MS, ConnectionEvents.DIG_ABORT);
        player.clientFlying(-490 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_X));
    }

    @Test
    void abilitiesWithoutFlightFailO() {
        player.clientAbilities(-600 * MS, 2); // no S39 seen yet: not judged
        player.clientFlying(-590 * MS, true, 1, 70, 5, true, 0, 0, true);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_O));
        player.serverTransaction(-500 * MS, 0, (short) -1, false);
        player.serverAbilities(-500 * MS, 0, 0.05F, 0.1F); // survival: no flight
        player.serverTransaction(-450 * MS, 0, (short) -2, false);
        answer(-1);
        answer(-2);
        player.clientAbilities(-440 * MS, 0); // a Fly module landing: stops flying it was never allowed
        player.clientFlying(-430 * MS, true, 2, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_O));
        player.serverTransaction(-400 * MS, 0, (short) -3, false);
        player.serverAbilities(-400 * MS, 4, 0.05F, 0.1F); // /fly: may fly
        player.clientAbilities(-390 * MS, 6); // double jump before the S39 is certainly processed: possibly allowed
        player.clientFlying(-380 * MS, true, 3, 70, 5, true, 0, 0, true);
        answer(-3);
        player.clientAbilities(-370 * MS, 4);
        player.clientFlying(-360 * MS, true, 4, 70, 5, true, 0, 0, true);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_O));
    }

    @Test
    void noRotateFailsJ() {
        teleport(-1, 5, 90.0F, 10.0F, 0);
        teleportAnswer(-1, 5, 12.5F, 10.0F);
        teleport(-2, 6, 90.0F, 10.0F, 0);
        teleportAnswer(-2, 6, 12.5F, 3.0F);
        // A tick may end there in the client's own rotation: judged when no answer comes before the next transaction's.
        assertEquals(1, checks.failures(CheckType.BADPACKETS_J));
        player.serverTransaction(0, 0, (short) -3, false);
        answer(-3);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_J));
        assertTrue(violations.get(violations.size() - 1).confirmed);
    }

    @Test
    void tickBeforeTheTeleportAtTheSamePositionPassesJ() {
        // Join: the login S08 is answered, then the server teleports the player to where it already stands. The
        // client's first tick after its chunk loads (no move, no ground) sends a C06 there in its own rotation before
        // the frame that processes the S08; the real answer follows.
        teleport(-1, 5, 152.12F, 15.73F, 0);
        teleportAnswer(-1, 5, 152.12F, 15.73F);
        teleport(-2, 5, 152.12F, 15.73F, 0);
        answer(-2);
        player.clientFlying(-55 * MS, true, 5, 70, 5, true, 152.12F, 15.69F, false);
        player.clientFlying(-54 * MS, true, 5, 70, 5, true, 152.12F, 15.73F, false);
        player.serverTransaction(-50 * MS, 0, (short) -3, false);
        answer(-3);
        assertEquals(2, checks.judged(CheckType.BADPACKETS_J));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_J));
        assertEquals(0, player.unansweredTeleports());
    }

    @Test
    void noRotateAtTheSamePositionStillFailsJ() {
        // Same position, but no answer in the teleport's rotation comes before the next transaction's answer.
        teleport(-1, 5, 152.12F, 15.73F, 0);
        teleportAnswer(-1, 5, 152.12F, 15.73F);
        teleport(-2, 5, 90.0F, 15.73F, 0);
        answer(-2);
        player.clientFlying(-55 * MS, true, 5, 70, 5, true, 152.12F, 15.69F, false);
        player.serverTransaction(-50 * MS, 0, (short) -3, false);
        answer(-3);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_J));
        assertEquals(0, player.unansweredTeleports());
    }

    @Test
    void relativeAxesAreNotJudged() {
        teleport(-1, 5, 0.0F, 0.0F, PlayerContext.RELATIVE_YAW | PlayerContext.RELATIVE_PITCH);
        teleportAnswer(-1, 5, 33.0F, 12.0F);
        assertEquals(0, checks.judged(CheckType.BADPACKETS_J));
        teleport(-2, 6, 0.0F, 20.0F, PlayerContext.RELATIVE_YAW);
        teleportAnswer(-2, 6, 33.0F, 20.0F); // yaw relative, pitch absolute and right
        assertEquals(1, checks.judged(CheckType.BADPACKETS_J));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_J));
    }

    @Test
    void repeatedTeleportsAcceptAnyOfTheirRotations() {
        // Two S08 to one position before any answer (a plugin setting back twice): both answers may come in either
        // rotation the client held when it processed each.
        player.serverTransaction(50L * MS, 0, (short) -1, false);
        player.serverPlayerPosLook(50L * MS, 5, 70, 5, 7.5F, 3.0F, 0);
        player.serverPlayerPosLook(51L * MS, 5, 70, 5, 9.25F, 3.0F, 0);
        answer(-1);
        player.clientFlying(100L * MS, true, 5, 70, 5, true, 7.5F, 3.0F, false);
        player.clientFlying(101L * MS, true, 5, 70, 5, true, 9.25F, 3.0F, false);
        assertEquals(2, checks.judged(CheckType.BADPACKETS_J));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_J));
    }

    private void tickAt(long ms) {
        player.clientFlying(ms * MS, true, 0, 70, 0, false, 0, 0, true);
    }

    private long postFailures() {
        return checks.failures(CheckType.BADPACKETS_K);
    }

    @Test
    void actionsBeforeTheFlyingPacketPass() {
        send(-1, -40);
        for (int i = 1; i <= 40; i++) {
            // Vanilla order: answers at the start of the frame, then the tick's actions, then its flying packet.
            answer(-i);
            player.clientSwing(i * 50 * MS + 31 * MS);
            player.clientDigging(i * 50 * MS + 32 * MS, ConnectionEvents.DIG_START);
            player.clientBlockPlace(i * 50 * MS + 33 * MS, 1);
            player.clientHeldItemChange(i * 50 * MS + 34 * MS, i % 9);
            player.clientEntityAction(i * 50 * MS + 35 * MS, i % 2 == 0 ? 3 : 4);
            player.clientWindowClick(i * 50 * MS + 36 * MS, 0, 10, 0, 0);
            tickAt(i * 50 + 40);
        }
        assertEquals(0, postFailures());
    }

    @Test
    void actionAfterTheFlyingPacketFails() {
        send(-1, -20);
        for (int i = 1; i <= 20; i++) {
            // Post-event AutoBlock / Scaffold: the C08 comes after the flying packet, before the next frame's answer.
            player.clientBlockPlace(i * 50 * MS + 10 * MS, 255);
            answer(-i);
            tickAt(i * 50 + 40);
        }
        assertEquals(20, postFailures());
        assertTrue(checks.violations(CheckType.BADPACKETS_K) > 0);
    }

    /** 1.7.10 sends a slot scrolled to in the last tick before it answers this tick's packets, 1.8.9 after. */
    @Test
    void aSlotChangeBeforeTheAnswerPassesOn17() {
        player.clientVersion(0L, 5);
        slotChanges();
        assertEquals(0, postFailures());
        send(-21, -30);
        for (int i = 21; i <= 30; i++) {
            player.clientHeldItemChange(i * 50 * MS + 5 * MS, i % 9);
            player.clientSwing(i * 50 * MS + 6 * MS);
            answer(-i);
            tickAt(i * 50 + 40);
        }
        assertEquals(10, postFailures(), "what follows the slot is judged");
    }

    @Test
    void aSlotChangeBeforeTheAnswerFailsOn18() {
        slotChanges();
        assertEquals(20, postFailures());
    }

    private void slotChanges() {
        send(-1, -20);
        for (int i = 1; i <= 20; i++) {
            player.clientHeldItemChange(i * 50 * MS + 5 * MS, i % 9);
            answer(-i);
            player.clientSwing(i * 50 * MS + 32 * MS);
            tickAt(i * 50 + 40);
        }
    }

    /** The client's own answers, written on its network thread, land inside a tick only now and then. */
    @Test
    void oneAnswerInsideATickEveryFiveSecondsConfirmsK() {
        send(-1, -300);
        for (int i = 1; i <= 300; i++) {
            boolean inside = i % 100 == 0;
            if (!inside) {
                answer(-i);
            }
            player.clientSwing(i * 50 * MS + 31 * MS);
            if (inside) {
                answer(-i);
            }
            tickAt(i * 50 + 40);
        }
        assertEquals(3, postFailures());
        assertEquals(2, checks.violations(CheckType.BADPACKETS_K));
    }

    @Test
    void severalTicksInOneFrameWithoutAnswersPass() {
        send(-1, -10);
        answer(-1);
        for (int i = 1; i <= 10; i++) {
            // A frame that runs several ticks: actions follow the previous flying packet with no answer in between.
            player.clientSwing(i * 50 * MS);
            player.clientHeldItemChange(i * 50 * MS, i % 9);
            tickAt(i * 50 + 1);
        }
        assertEquals(0, postFailures());
    }

    @Test
    void vanillaIgnoresCanariesAndAnswersRejectedClicksPassQ() {
        send(-1, -3);
        player.serverTransaction(-150 * MS, 0, (short) -4, true); // canary
        player.serverTransaction(-150 * MS, 0, (short) 7, true); // server confirms click 7
        player.serverTransaction(-150 * MS, 3, (short) 8, false); // server rejects click 8 in window 3
        send(-5, -6);
        answer(-1);
        answer(-2);
        answer(-3);
        player.clientTransaction(-100 * MS, 3, (short) 8, true); // vanilla answers the rejection
        answer(-5);
        answer(-6);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Q));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_A), "a canary is not a pending ping");
        assertEquals(1, player.canariesSent());
    }

    @Test
    void ownAnswersFailQ() {
        send(-1, -2);
        answer(-1);
        player.serverTransaction(-90 * MS, 0, (short) -3, true); // canary
        player.serverTransaction(-90 * MS, 0, (short) 7, true); // server confirms click 7
        answer(-2);
        player.clientTransaction(-80 * MS, 0, (short) -3, true); // answered the canary
        assertEquals(1, checks.failures(CheckType.BADPACKETS_Q));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_A), "the canary answer is Q's, not A's");
        player.clientTransaction(-79 * MS, 0, (short) 7, true); // answered the confirmation
        assertEquals(2, checks.failures(CheckType.BADPACKETS_Q));
        assertTrue(checks.violations(CheckType.BADPACKETS_Q) > 0);
        send(-4, -4);
        player.clientTransaction(-78 * MS, 0, (short) -4, false); // accepted=false
        assertEquals(3, checks.failures(CheckType.BADPACKETS_Q));
    }

    @Test
    void unknownForeignAnswerBeforeFirstOwnAnswerIsNotJudged() {
        player.clientTransaction(-100 * MS, 2, (short) 5, true); // rejection written before tracking began
        assertEquals(0, checks.failures(CheckType.BADPACKETS_Q));
    }

    @Test
    void ridingPacketsOnlyWhileRidingPassR() {
        player.serverJoinGame(-600 * MS, 42);
        send(-1, -1);
        player.serverAttachEntity(-590 * MS, 42, 99);
        send(-2, -2);
        player.clientSteerVehicle(-580 * MS, 0, 0.98F, false, false); // attach not yet processed: may ride
        answer(-1);
        answer(-2);
        player.clientSteerVehicle(-570 * MS, 0, 0.98F, false, false);
        player.clientRidingJump(-569 * MS, 50);
        player.clientEntityAction(-568 * MS, ConnectionEvents.ACTION_OPEN_HORSE_INVENTORY);
        player.serverAttachEntity(-560 * MS, 42, -1); // dismount
        send(-3, -3);
        player.clientSteerVehicle(-550 * MS, 0, 0, false, false); // sent before the dismount was read
        answer(-3);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_R));
        assertEquals(5, checks.judged(CheckType.BADPACKETS_R));
        player.clientSteerVehicle(-540 * MS, 0, 0, false, false);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_R));
    }

    @Test
    void ridingPacketsWithoutVehicleFailR() {
        player.clientSteerVehicle(-600 * MS, 0, 0, false, false); // own entity unknown: not judged
        assertEquals(0, checks.judged(CheckType.BADPACKETS_R));
        player.serverJoinGame(-590 * MS, 42);
        player.clientSteerVehicle(-580 * MS, 0, 0, false, true);
        player.clientRidingJump(-579 * MS, 100);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_R));
        assertTrue(checks.violations(CheckType.BADPACKETS_R) > 0);
    }

    @Test
    void respawnWhileRidingIsUncertainUntilProcessedR() {
        player.serverJoinGame(-600 * MS, 42);
        send(-1, -1);
        player.serverAttachEntity(-590 * MS, 42, 99);
        send(-2, -2);
        answer(-1);
        answer(-2);
        player.serverRespawn(-580 * MS);
        send(-3, -3);
        player.clientSteerVehicle(-570 * MS, 0, 0, false, false); // still the old, riding player
        assertEquals(0, checks.failures(CheckType.BADPACKETS_R));
        answer(-3);
        player.clientSteerVehicle(-560 * MS, 0, 0, false, false);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_R));
    }

    @Test
    void vanillaCountersPassS() {
        player.serverJoinGame(-900 * MS, 42);
        click(-890, 0, 17); // after a join the counter is learned
        click(-880, 0, 18);
        click(-870, 0, 19);
        send(-1, -1);
        player.serverOpenWindow(-860 * MS, 5); // chest: new container
        send(-2, -2);
        answer(-1);
        answer(-2);
        click(-850, 5, 1);
        click(-849, 5, 2);
        click(-848, 5, 3);
        click(-840, 0, 20); // the own inventory kept counting
        player.serverRespawn(-830 * MS);
        send(-3, -3);
        click(-829, 0, 21); // sent before the respawn was read: old container
        answer(-3);
        click(-820, 0, 1); // new player entity, new container
        click(-819, 0, 2);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
        assertEquals(9, checks.judged(CheckType.BADPACKETS_S));
    }

    /** The first click ever, on the way with a respawn: number 1 in the old container or in the new one. */
    @Test
    void firstClickThatFitsBothContainersTeachesNothingS() {
        player.serverJoinGame(-900 * MS, 42);
        send(-1, -1);
        player.serverRespawn(-890 * MS);
        send(-2, -2);
        click(-880, 0, 1); // the join's container: the client reads the respawn after it
        answer(-1);
        answer(-2);
        click(-870, 0, 1);
        click(-869, 0, 2);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
        assertEquals(1, checks.judged(CheckType.BADPACKETS_S));
        // Two respawns with clicks between them.
        player.serverRespawn(-860 * MS);
        send(-3, -3);
        answer(-3);
        click(-858, 0, 1);
        player.serverRespawn(-850 * MS);
        send(-4, -4);
        click(-849, 0, 2);
        click(-848, 0, 3);
        answer(-4);
        click(-847, 0, 1);
        click(-846, 0, 9);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_S));
    }

    /** A respawn onto a counter of 0: number 1 is the first click of either container. */
    @Test
    void numberOneOfEitherContainerS() {
        player.serverJoinGame(-900 * MS, 42);
        click(-899, 0, 4);
        send(-1, -1);
        player.serverRespawn(-890 * MS);
        send(-2, -2);
        answer(-1);
        answer(-2);
        player.serverOpenWindow(-880 * MS, 3); // the check sees the first respawn
        player.serverRespawn(-870 * MS);
        send(-3, -3);
        click(-869, 0, 1);
        click(-868, 0, 2);
        answer(-3);
        click(-867, 0, 1);
        click(-866, 0, 2);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
        click(-865, 0, 2);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_S));
    }

    @Test
    void handBuiltClicksFailS() {
        player.serverJoinGame(-900 * MS, 42);
        send(-1, -1);
        player.serverOpenWindow(-890 * MS, 7);
        send(-2, -2);
        answer(-1);
        answer(-2);
        click(-880, 7, 0); // a stealer sending 0
        assertEquals(1, checks.failures(CheckType.BADPACKETS_S));
        click(-879, 7, 0);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_S));
        assertTrue(checks.violations(CheckType.BADPACKETS_S) > 0);
    }

    @Test
    void wrapsAtShortS() {
        player.serverJoinGame(-900 * MS, 42);
        click(-890, 0, Short.MAX_VALUE);
        click(-889, 0, Short.MIN_VALUE);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
        assertEquals(1, checks.judged(CheckType.BADPACKETS_S));
    }

    @Test
    void clickDroppedByCrasherBIsCountedS() {
        player.serverJoinGame(-900 * MS, 42);
        click(-890, 0, 77);
        click(-889, 0, 78);
        player.clientClickAction(-880 * MS, 79); // CrasherB dropped this click after its action record
        click(-870, 0, 80); // the client counted 79
        click(-869, 0, 81);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
        assertEquals(2, checks.judged(CheckType.BADPACKETS_S));
    }

    @Test
    void creativeIsNotJudgedS() {
        player.serverJoinGame(-900 * MS, 42);
        player.serverGameMode(-899 * MS, 1);
        click(-890, 0, 1);
        click(-889, 0, 9);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_S));
    }

    @Test
    void vanillaFieldsPassT() {
        player.serverJoinGame(-900 * MS, 42);
        player.clientRawFields(-890 * MS, ConnectionEvents.RAW_DIG, 5, 0, 0, 0, 0); // release
        player.clientRawFields(-889 * MS, ConnectionEvents.RAW_DIG, 4, 0, 0, 0, 0); // drop
        player.clientRawFields(-888 * MS, ConnectionEvents.RAW_DIG, 0, 10, 64, -3, 1); // start digging
        player.clientRawFields(-887 * MS, ConnectionEvents.RAW_PLACE, 255, -1, -1, -1, 0); // use item
        player.clientRawFields(-886 * MS, ConnectionEvents.RAW_PLACE, 1, 10, 64, -3, 8 << 16 | 16 << 8 | 0);
        player.clientRawFields(-885 * MS, ConnectionEvents.RAW_ENTITY_ACTION, 3, 42, 0, 0, 0); // sprint
        player.clientRawFields(-884 * MS, ConnectionEvents.RAW_ENTITY_ACTION, 5, 42, 87, 0, 0); // horse jump
        assertEquals(0, checks.failures(CheckType.BADPACKETS_T));
        assertEquals(7, checks.judged(CheckType.BADPACKETS_T));
    }

    @Test
    void handBuiltFieldsFailT() {
        player.serverJoinGame(-900 * MS, 42);
        player.clientRawFields(-890 * MS, ConnectionEvents.RAW_DIG, 5, -1, -1, -1, 0); // release at -1,-1,-1
        player.clientRawFields(-889 * MS, ConnectionEvents.RAW_PLACE, 255, 0, 0, 0, 0); // use item at origin
        player.clientRawFields(-888 * MS, ConnectionEvents.RAW_PLACE, 1, 0, 64, 0, 17 << 16); // cursor 17
        player.clientRawFields(-887 * MS, ConnectionEvents.RAW_ENTITY_ACTION, 3, 43, 0, 0, 0); // other entity
        player.clientRawFields(-886 * MS, ConnectionEvents.RAW_ENTITY_ACTION, 3, 42, 1, 0, 0); // aux on sprint
        assertEquals(5, checks.failures(CheckType.BADPACKETS_T));
        assertTrue(checks.violations(CheckType.BADPACKETS_T) > 0);
    }

    /** A {@code C07} as the bridge writes it: raw fields first, then the packet. */
    private void dig(long ms, int action, int x, int y, int z, int face) {
        player.clientRawFields(ms * MS, ConnectionEvents.RAW_DIG, action, x, y, z, face);
        player.clientDigging(ms * MS, action);
    }

    @Test
    void abortRightBeforeStartOnItsFacePassesT() {
        player.serverJoinGame(-900 * MS, 42);
        dig(-890, ConnectionEvents.DIG_START, 10, 64, -3, 1);
        tick(true, true, 0, 0);
        // clickBlock on another block: ABORT the old one with the new face, START the new one right after.
        dig(-880, ConnectionEvents.DIG_ABORT, 10, 64, -3, 4);
        dig(-880, ConnectionEvents.DIG_START, 11, 64, -3, 4);
        tick(true, true, 0, 0);
        // resetBlockRemoving: ABORT with DOWN, nothing after it.
        dig(-870, ConnectionEvents.DIG_ABORT, 11, 64, -3, 0);
        tick(true, true, 0, 0);
        // A keep-alive answer (network thread) may come between ABORT and START.
        dig(-860, ConnectionEvents.DIG_START, 12, 64, -3, 2);
        tick(true, true, 0, 0);
        dig(-850, ConnectionEvents.DIG_ABORT, 12, 64, -3, 3);
        player.clientKeepAlive(-850 * MS, 5L);
        dig(-850, ConnectionEvents.DIG_START, 13, 64, -3, 3);
        tick(true, true, 0, 0);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_T));
    }

    @Test
    void abortWithFaceWithoutItsStartFailsT() {
        player.serverJoinGame(-900 * MS, 42);
        dig(-890, ConnectionEvents.DIG_START, 10, 64, -3, 1);
        tick(true, true, 0, 0);
        dig(-880, ConnectionEvents.DIG_ABORT, 10, 64, -3, 1); // packet miner: abort on the hit face
        tick(true, true, 0, 0);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_T));
        dig(-870, ConnectionEvents.DIG_START, 10, 64, -3, 1);
        dig(-870, ConnectionEvents.DIG_ABORT, 10, 64, -3, 1);
        dig(-870, ConnectionEvents.DIG_FINISH, 10, 64, -3, 1); // FINISH after it, not a START
        assertEquals(2, checks.failures(CheckType.BADPACKETS_T));
        dig(-860, ConnectionEvents.DIG_ABORT, 10, 64, -3, 5);
        dig(-860, ConnectionEvents.DIG_START, 11, 64, -3, 2); // START on another face
        assertEquals(3, checks.failures(CheckType.BADPACKETS_T));
        dig(-850, ConnectionEvents.DIG_ABORT, 11, 64, -3, 2);
        player.clientSwing(-850 * MS); // another packet between them
        dig(-850, ConnectionEvents.DIG_START, 12, 64, -3, 2);
        assertEquals(4, checks.failures(CheckType.BADPACKETS_T));
    }

    @Test
    void itemUseWithoutItemFailsT() {
        player.serverJoinGame(-900 * MS, 42);
        player.clientRawFields(-890 * MS, ConnectionEvents.RAW_PLACE, 1, 10, 64, -3,
                ConnectionEvents.RAW_PLACE_NO_ITEM | 8 << 16); // empty hand on a block: vanilla
        player.clientRawFields(-889 * MS, ConnectionEvents.RAW_PLACE, 255, -1, -1, -1, 0);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_T));
        player.clientRawFields(-888 * MS, ConnectionEvents.RAW_PLACE, 255, -1, -1, -1,
                ConnectionEvents.RAW_PLACE_NO_ITEM); // NoSlow: C08(-1, -1, -1, 255, null)
        assertEquals(1, checks.failures(CheckType.BADPACKETS_T));
    }

    /** Disguise plugins remove the player and show a mob or an object under the same id. */
    @Test
    void hitOnAPlayerShownAsAMobPassesU() {
        for (int kind = 0; kind < 2; kind++) {
            player.serverSpawnPlayer(-900 * MS, 7, 0, 0, 0);
            player.serverDestroyEntities(-890 * MS, new int[]{7});
            if (kind == 0) {
                player.serverSpawnMob(-889 * MS, 7, 54, 0, 0, 0);
            } else {
                player.serverSpawnObject(-889 * MS, 7, 78, 0, 0, 0, 0, 0, 0); // an armor stand
            }
            send(-1 - kind, -1 - kind);
            answer(-1 - kind);
            player.clientAttack(-870 * MS, 7);
            assertEquals(0, checks.failures(CheckType.BADPACKETS_U));
        }
    }

    @Test
    void hitOnRemovedPlayerFailsU() {
        player.serverSpawnPlayer(-900 * MS, 7, 0, 0, 0);
        send(-1, -1);
        player.serverDestroyEntities(-890 * MS, new int[]{7, 99}); // 99: never a tracked player
        send(-2, -2);
        player.clientAttack(-880 * MS, 7); // sent before the destroy was read
        answer(-1);
        answer(-2);
        player.clientAttack(-870 * MS, 99);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_U));
        player.clientAttack(-860 * MS, 7);
        player.clientInteractEntity(-859 * MS, 7, false, Float.NaN, Float.NaN, Float.NaN);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_U));
        player.serverSpawnPlayer(-850 * MS, 7, 0, 0, 0); // back in view
        player.clientAttack(-840 * MS, 7);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_U));
    }

    private void spectate(long ms) {
        player.clientRawFields(ms * MS, ConnectionEvents.RAW_SPECTATE, 0, 0, 0, 0, 0);
    }

    @Test
    void spectateOnlyAsSpectatorW() {
        player.serverJoinGame(-900 * MS, 42);
        spectate(-899); // game mode not known yet
        assertEquals(0, checks.judged(CheckType.BADPACKETS_W));
        player.serverGameMode(-898 * MS, 0);
        spectate(-897);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_W));
        // Into spectator: possible as soon as the change is written, certain once a later transaction is answered.
        player.serverGameMode(-896 * MS, 3);
        spectate(-895);
        send(-1, -1);
        answer(-1);
        spectate(-894);
        // Back to survival: still possible until the client answered past the change.
        player.serverGameMode(-893 * MS, 0);
        spectate(-892);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_W));
        send(-2, -2);
        answer(-2);
        spectate(-891);
        assertEquals(2, checks.failures(CheckType.BADPACKETS_W));
        assertEquals(5, checks.judged(CheckType.BADPACKETS_W));
        assertEquals(0, checks.failures(CheckType.BADPACKETS_T));
    }

    // ---- C: clicks on entities the client was not sent (1.9+) ------------------------------------------------------

    private void crystal(int id) {
        player.serverSpawnObject(0L, id, ConnectionEvents.OBJECT_ENDER_CRYSTAL, 0, 64 * 32, 64, 0, 0, 0);
    }

    @Test
    void attackOnTheNextEntityIdFails() {
        player.clientVersion(0L, 774);
        player.serverJoinGame(0L, 100);
        player.serverSpawnPlayer(0L, 120, 0, 0, 0);
        for (int id = 130; id < 133; id++) {
            // The aura attacks the ids the crystal it just placed may get; one of them is right.
            player.clientAttack(MS, id - 1);
            player.clientAttack(MS, id);
            crystal(id);
        }
        assertEquals(3, checks.failures(CheckType.BADPACKETS_C));
        assertTrue(violations.get(1).confirmed);
        assertTrue(violations.get(0).detail.contains("entity 130 before it was spawned"), violations.get(0).detail);
    }

    @Test
    void attackBeforeTheSpawnIsProcessedFails() {
        player.clientVersion(0L, 774);
        player.serverJoinGame(0L, 100);
        send(-1, -2);
        crystal(130);
        send(-3, -3);
        // The transactions before the spawn are not answered: the client has not read it.
        player.clientAttack(MS, 130);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
        answer(-1);
        answer(-2);
        // It may have read the spawn right after the last one.
        player.clientAttack(MS, 130);
        answer(-3);
        player.clientAttack(MS, 130);
        assertEquals(1, checks.failures(CheckType.BADPACKETS_C));
    }

    @Test
    void knownRemovedAndForeignEntitiesPass() {
        player.clientVersion(0L, 774);
        player.serverJoinGame(0L, 100);
        player.serverSpawnMob(0L, 150, 54, 0, 0, 0);
        // An entity not seen here (an armor stand, a dropped item): clicked, removed and shown again.
        player.clientAttack(MS, 160);
        player.serverDestroyEntities(MS, new int[]{160});
        player.serverSpawnMob(2 * MS, 160, 54, 0, 0, 0);
        // An older entity coming back into view while a click on it is on its way.
        player.serverDestroyEntities(3 * MS, new int[]{150});
        player.clientAttack(3 * MS, 150);
        player.serverSpawnMob(4 * MS, 150, 54, 0, 0, 0);
        player.clientAttack(4 * MS, 150);
        // A name tag or NPC plugin's own packet entity, spawned again after a click.
        player.clientAttack(5 * MS, Integer.MAX_VALUE - 7);
        player.serverSpawnPlayer(6 * MS, Integer.MAX_VALUE - 7, 0, 0, 0);
        player.serverSpawnMob(7 * MS, 161, 54, 0, 0, 0);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_C), violations.toString());
    }

    /** The rule is a 1.9+ branch: a 1.8.9 client is judged as before. */
    @Test
    void unspawnedTargetsOf18ClientsAreNotJudged() {
        player.serverJoinGame(0L, 100);
        player.clientAttack(MS, 130);
        player.serverSpawnMob(MS, 130, 54, 0, 0, 0);
        assertEquals(0, checks.failures(CheckType.BADPACKETS_C));
    }
}
