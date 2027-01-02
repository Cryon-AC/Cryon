package com.rajozost.anticheat.core;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackResult;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Attacks while the client holds back its answers to a spawn or a teleport (review 2026-12-20): judged on the fresh
 * view (BacktrackE) once a client answering within the window would have answered, and only then.
 */
class HeldAnswersTest {

    private static final long MS = 1_000_000L;
    private final PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
    private final List<AttackResult.Status> statuses = new ArrayList<>();
    private final List<Integer> verdicts = new ArrayList<>();
    private short nextTx = -1;

    HeldAnswersTest() {
        ctx.addAttackListener((p, a) -> {
            statuses.add(a.status);
            verdicts.add(HitValidator.verdict(CheckConfig.defaults(), a));
        });
        ctx.serverJoinGame(0, 1);
    }

    /** One server tick: a transaction, answered {@code rttMs} later unless {@code held}; returns its id. */
    private short tx(long ms, long rttMs, List<long[]> held) {
        short id = nextTx--;
        ctx.serverTransaction(ms * MS, 0, id, false);
        if (held != null) {
            held.add(new long[]{id});
        } else {
            ctx.clientTransaction((ms + rttMs) * MS, 0, id, true);
        }
        return id;
    }

    /** 10 s of a clean 20 ms line with the client standing at the origin looking along +x: a known floor. */
    private void warmUp() {
        for (long t = 0; t < 10_000; t += 50) {
            tx(t, 20, null);
            ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
    }

    private void attack(long ms, int target) {
        ctx.clientFlying(ms * MS, true, 0, 64, 0, true, -90F, 0F, true);
        ctx.clientSwing((ms + 1) * MS);
        ctx.clientAttack((ms + 1) * MS, target);
        ctx.clientFlying((ms + 2) * MS, true, 0, 64, 0, true, -90F, 0F, true);
    }

    @Test
    void attackOnASpawnHeldBeyondTheWindowIsJudgedOnTheFreshView() {
        warmUp();
        // The target spawns 2.5 blocks ahead and walks away to 4.5 blocks; the client answers nothing more.
        List<long[]> held = new ArrayList<>();
        ctx.serverSpawnPlayer(10_000 * MS, 7, (int) (2.5 * 32), 64 * 32, 0);
        long t = 10_000;
        for (int i = 0; i < 8; i++, t += 50) {
            tx(t, 20, held);
            ctx.serverEntityRelativeMove(t * MS, 7, 8, 0, 0, true);
        }
        attack(t, 7);
        assertEquals(AttackResult.Status.HELD, statuses.get(0));
        assertEquals(HitValidator.BACKTRACK, (int) verdicts.get(0), "4.5 blocks away on every fresh position");
    }

    @Test
    void attackRightAfterASpawnIsNotOnTheClient() {
        warmUp();
        ctx.serverSpawnPlayer(10_000 * MS, 7, (int) (2.5 * 32), 64 * 32, 0);
        tx(10_000, 20, new ArrayList<>());
        attack(10_010, 7);
        assertEquals(AttackResult.Status.NOT_ON_CLIENT, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void attackWhileATeleportWaitsBrieflyIsJudgedFromTheReportedPosition() {
        warmUp();
        ctx.serverSpawnPlayer(10_000 * MS, 7, (int) (2.0 * 32), 64 * 32, 0);
        tx(10_000, 20, null);
        tx(10_050, 20, null);
        ctx.clientFlying(10_060 * MS, true, 0, 64, 0, true, -90F, 0F, true);
        // The S08 is on its way: the client attacks from where it stands before handling it.
        ctx.serverPlayerPosLook(10_100 * MS, 50, 64, 50, 0F, 0F, 0);
        tx(10_100, 20, new ArrayList<>());
        attack(10_105, 7);
        assertEquals(AttackResult.Status.OK, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void attackWhileATeleportAnswerIsHeldIsJudgedOnTheFreshView() {
        warmUp();
        ctx.serverSpawnPlayer(10_000 * MS, 7, (int) (2.0 * 32), 64 * 32, 0);
        tx(10_000, 20, null);
        ctx.clientFlying(10_030 * MS, true, 0, 64, 0, true, -90F, 0F, true);
        List<long[]> held = new ArrayList<>();
        ctx.serverPlayerPosLook(10_050 * MS, 0, 64, 0, -90F, 0F, 0);
        long t = 10_050;
        for (int i = 0; i < 8; i++, t += 50) {
            tx(t, 20, held);
            ctx.serverEntityRelativeMove(t * MS, 7, 10, 0, 0, true);
        }
        attack(t, 7);
        assertEquals(AttackResult.Status.HELD, statuses.get(0));
        assertEquals(HitValidator.BACKTRACK, (int) verdicts.get(0), "4.5 blocks away on every fresh position");
    }

    /** Creative from the start (answered), the target 5 blocks ahead; then survival is written at 12 s. */
    private void creativeUntil12s() {
        warmUp();
        ctx.serverGameMode(10_000 * MS, 1);
        ctx.serverSpawnPlayer(10_000 * MS, 7, 5 * 32, 64 * 32, 0);
        for (long t = 10_000; t < 12_000; t += 50) {
            tx(t, 20, null);
            ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
        ctx.serverGameMode(12_000 * MS, 0);
    }

    @Test
    void creativeReachRightAfterSurvivalIsWrittenIsAllowed() {
        // The client has not had the time to process the change: it may still be in creative (reach 6).
        creativeUntil12s();
        tx(12_000, 20, new ArrayList<>());
        attack(12_010, 7);
        assertEquals(AttackResult.Status.OK, statuses.get(0));
        assertEquals(HitValidator.ALLOW, (int) verdicts.get(0));
    }

    @Test
    void creativeReachKeptByHoldingAnswersIsRefused() {
        // Review 2026-12-21: holding every answer after the change kept creative reach until the stall rule; a client
        // answering within its window has processed the change long before.
        creativeUntil12s();
        List<long[]> held = new ArrayList<>();
        long t = 12_000;
        for (int i = 0; i < 8; i++, t += 50) {
            tx(t, 20, held);
            ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
        attack(t, 7);
        assertEquals(AttackResult.Status.OK, statuses.get(0));
        assertEquals(HitValidator.BACKTRACK, (int) verdicts.get(0), "5 blocks in survival");
    }

    @Test
    void spectatorKeptByHoldingAnswersIsJudged() {
        warmUp();
        ctx.serverGameMode(10_000 * MS, 3);
        ctx.serverSpawnPlayer(10_000 * MS, 7, 5 * 32, 64 * 32, 0);
        for (long t = 10_000; t < 12_000; t += 50) {
            tx(t, 20, null);
            ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
        ctx.serverGameMode(12_000 * MS, 0);
        List<long[]> held = new ArrayList<>();
        long t = 12_000;
        for (int i = 0; i < 8; i++, t += 50) {
            tx(t, 20, held);
            ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
        attack(t, 7);
        assertEquals(HitValidator.REACH, (int) verdicts.get(0), "5 blocks in survival");
    }

    @Test
    void attacksOnAnIdNeverSentDoNotMakeTheSecondsFighting() {
        // The fresh view's calm jitter stays known (a window of 30 ms, not the 200 ms of an unknown one).
        warmUp();
        List<Long> windows = new ArrayList<>();
        ctx.addAttackListener((p, a) -> windows.add(a.windowNanos));
        ctx.serverSpawnPlayer(10_000 * MS, 7, (int) (2.0 * 32), 64 * 32, 0);
        long t = 10_000;
        for (int s = 0; s < 70; s++) {
            for (int k = 0; k < 20; k++, t += 50) {
                tx(t, 20, null);
                ctx.clientFlying((t + 25) * MS, true, 0, 64, 0, true, -90F, 0F, true);
            }
            ctx.clientSwing(t * MS);
            ctx.clientAttack(t * MS, 4321);
        }
        attack(t, 7);
        long last = windows.get(windows.size() - 1);
        assertTrue(last > 0 && last < 100 * MS, "window " + last / 1e6 + " ms");
    }

    /**
     * The target jumps back out of reach just before {@code pauseMs} in which nothing comes of this client. It hit it
     * twice in the two ticks it sent before it could know. {@code server}: it was the server that stood still, and
     * wrote nothing either.
     */
    private int verdictAfterSilence(int pauseMs, boolean server) {
        ctx.serverSpawnPlayer(0, 7, (int) (3.3 * 32), 64 * 32, 0);
        warmUp();
        ctx.serverEntityRelativeMove(10_000 * MS, 7, 64, 0, 0, true);
        List<long[]> held = new ArrayList<>();
        tx(10_000, 20, held);
        long read = 10_000 + pauseMs;
        for (long t = 10_050; !server && t < read; t += 50) {
            tx(t, 20, held);
        }
        for (int tick = 0; tick < 2; tick++) {
            ctx.clientSwing(read * MS);
            ctx.clientAttack(read * MS, 7);
            ctx.clientFlying(read * MS, true, 0, 64, 0, true, -90F, 0F, true);
        }
        return verdicts.get(1);
    }

    @Test
    void hitsThatWaitedWhileTheServerStoodStillAreAllowed() {
        assertEquals(HitValidator.ALLOW, verdictAfterSilence(800, true));
    }

    @Test
    void hitsThatTheClientKeptAsLongAreRefused() {
        assertEquals(HitValidator.BACKTRACK, verdictAfterSilence(800, false));
    }
}
