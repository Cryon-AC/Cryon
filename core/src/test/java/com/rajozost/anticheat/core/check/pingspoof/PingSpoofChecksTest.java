package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.Stamps;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PingSpoofChecksTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(UUID.randomUUID(), "test");
    private final PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, violations::add);
    private short nextTx = -1;
    private short nextAck = -1;

    PingSpoofChecksTest() {
        player.addListeners(checks);
    }

    private void transaction(long nanos) {
        player.serverTransaction(nanos, 0, nextTx--, false);
    }

    private void answerTransaction(long nanos) {
        player.clientTransaction(nanos, 0, nextAck--, true);
    }

    @Test
    void keepAliveAnsweredBeforeLaterTransactionsPasses() {
        long t = 0;
        for (int i = 0; i < 100; i++) {
            transaction(t);
            player.serverKeepAlive(t + MS, i);
            transaction(t + 50 * MS);
            // 1.8.9: the keep-alive is answered on the network thread, the transactions in the next game frames.
            answerTransaction(t + 30 * MS);
            player.clientKeepAlive(t + 31 * MS, i);
            answerTransaction(t + 80 * MS);
            t += 100 * MS;
        }
        assertEquals(100, checks.judged());
        assertTrue(violations.isEmpty(), violations.toString());
    }

    /** A keep-alive every 2 s that the client never answers, {@code later} ms before a second one; 20 tx a second. */
    private void ignoreKeepAlives(int seconds, long later) {
        for (long t = 0; t < seconds * 1000L; t += 50) {
            transaction(t * MS);
            if (t % 2000 == 0) {
                player.serverKeepAlive(t * MS + MS, t);
                if (later > 0) {
                    player.serverKeepAlive((t + later) * MS, t + 1);
                    player.clientKeepAlive((t + later + 20) * MS, t + 1);
                }
            }
            answerTransaction((t + 30) * MS);
        }
    }

    @Test
    void droppedKeepAlivesFailA() {
        ignoreKeepAlives(8, 0);
        assertEquals(3, checks.failures(CheckType.PINGSPOOF_A), "once per keep-alive, 2 s after it");
        assertEquals(2, checks.violations(CheckType.PINGSPOOF_A));
    }

    /**
     * 1.19.4+: a window dragged for 3 s. The first frame after it answers its 60 transactions, the tick in that frame the
     * keep-alive, then its flying packet: not ignored. A keep-alive that this tick does not answer is.
     */
    @Test
    void keepAliveDeferredByAFrozenWindowIsNotIgnoredA() {
        for (boolean drops : new boolean[]{false, true}) {
            PlayerContext client = new PlayerContext(UUID.randomUUID(), "modern");
            PingSpoofChecks a = new PingSpoofChecks(CheckConfig::defaults, violations::add);
            client.addListeners(a);
            client.clientVersion(0L, 762);
            short sent = -1;
            short answered = -1;
            for (long t = 0; t < 40_000; t += 50) {
                boolean frozen = t % 10_000 >= 5_000 && t % 10_000 < 8_000;
                client.serverTransaction(t * MS, 0, sent--, false);
                if (t % 10_000 == 5_300) {
                    client.serverKeepAlive(t * MS + MS, t);
                }
                if (frozen) {
                    continue;
                }
                while (answered > sent) {
                    client.clientTransaction((t + 30) * MS, 0, answered--, true);
                }
                if (t % 10_000 == 8_000 && !drops) {
                    client.clientKeepAlive((t + 30) * MS, t - 2_700);
                }
                client.clientFlying((t + 31) * MS, true, t * 0.01D, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
            }
            assertEquals(drops ? 4 : 0, a.failures(CheckType.PINGSPOOF_A), "drops " + drops);
        }
    }

    @Test
    void keepAliveOvertakenInAProxyPasses() {
        ignoreKeepAlives(8, 10); // an old proxy keeps one id: the answer to the first of two under way is dropped
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_A));
    }

    @Test
    void heldKeepAliveFails() {
        long t = 0;
        for (int i = 0; i < 10; i++) {
            transaction(t);
            player.serverKeepAlive(t + MS, i);
            transaction(t + 50 * MS);
            transaction(t + 100 * MS);
            answerTransaction(t + 30 * MS);
            answerTransaction(t + 80 * MS);
            answerTransaction(t + 130 * MS);
            // Ping spoof: the keep-alive answer is held 200 ms; two later transactions were answered first.
            player.clientKeepAlive(t + 201 * MS, i);
            t += 300 * MS;
        }
        assertEquals(10, checks.failures(CheckType.PINGSPOOF_A));
        assertTrue(checks.violations(CheckType.PINGSPOOF_A) >= 8);
        assertEquals(2.0D, violations.get(0).magnitude, 0.0D);
    }

    @Test
    void madeUpKeepAliveFailsOnlyOnceIdsAreKnown() {
        // Before any keep-alive matched, an unknown answer may predate tracking (trace started mid-session).
        player.clientKeepAlive(0, 999);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B));
        player.serverKeepAlive(MS, 1);
        player.clientKeepAlive(20 * MS, 1);
        player.clientKeepAlive(40 * MS, 1); // answered twice
        player.clientKeepAlive(60 * MS, 12345); // never sent
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_B));
        assertEquals(1, checks.violations(CheckType.PINGSPOOF_B));
    }

    @Test
    void terrainScreenKeepAlivesAreNotMadeUp() {
        player.serverKeepAlive(MS, 1);
        player.clientKeepAlive(20 * MS, 1);
        // A world change: the client shows GuiDownloadTerrain until it handles the S08, sending C00(0) every second.
        player.serverRespawn(30 * MS);
        player.clientKeepAlive(1_030 * MS, 0);
        player.clientKeepAlive(2_030 * MS, 0);
        player.serverPlayerPosLook(2_100 * MS, 3, 65, 3, 0F, 0F, 0);
        player.clientKeepAlive(2_110 * MS, 0); // sent before the client handled the S08
        player.clientFlying(2_120 * MS, true, 3, 65, 3, true, 0F, 0F, false); // the S08's answer closes the screen
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B));
        player.clientKeepAlive(3_120 * MS, 0);
        player.clientKeepAlive(4_120 * MS, 0);
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_B));
        assertEquals(1, checks.violations(CheckType.PINGSPOOF_B));
    }

    @Test
    void terrainScreenAfterTheJoinIsOpenUntilTheFirstTeleportAnswer() {
        player.serverKeepAlive(MS, 1);
        player.clientKeepAlive(20 * MS, 1);
        player.clientKeepAlive(1_000 * MS, 0);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_B));
        player.serverPlayerPosLook(1_100 * MS, 0.5, 64, 0.5, 0F, 0F, 0);
        player.clientFlying(1_150 * MS, true, 0.5, 64, 0.5, true, 0F, 0F, false);
        player.clientKeepAlive(2_150 * MS, 0);
        assertEquals(1, checks.failures(CheckType.PINGSPOOF_B));
    }

    @Test
    void unknownIdsAreRememberedForTheWholeSessionB() {
        player.serverKeepAlive(MS, 1);
        player.clientKeepAlive(20 * MS, 1);
        player.clientKeepAlive(40 * MS, 777); // made up
        long t = 2_000 * MS;
        for (int i = 2; i < 60; i++) {
            player.serverKeepAlive(t, i);
            player.clientKeepAlive(t + 20 * MS, i);
            t += 2_000 * MS;
        }
        player.clientKeepAlive(t, 778); // another, two minutes of matched answers later
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_B));
        assertEquals(1, checks.violations(CheckType.PINGSPOOF_B));
    }

    /**
     * {@code seconds} of play: a transaction every tick answered after {@code network} ms plus a frame wait of 0-16 ms
     * plus {@code held} ms the client holds it, a keep-alive every second answered without the wait, and one kernel sample
     * a second reading {@code kernel} ms.
     */
    private long play(long t, int seconds, long network, long held, long kernel) {
        java.util.Random random = new java.util.Random(7);
        for (int s = 0; s < seconds; s++) {
            player.serverKeepAlive(t, t / MS);
            player.clientKeepAlive(t + (network + held) * MS, t / MS);
            for (int i = 0; i < 20; i++) {
                transaction(t);
                answerTransaction(t + (network + held + random.nextInt(17)) * MS);
                t += 50 * MS;
            }
            player.socketSample(t, t, ConnectionEvents.PEER_PLAYER, Stamps.NEVER, Long.MAX_VALUE, (int) (kernel * 1_000L), 0);
        }
        return t;
    }

    @Test
    void constantHoldOverTheKernelPingFailsPingSpoofC() {
        long t = play(0, 10, 20, 0, 20);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
        // Drip FakeLag Static 200 from here on: the game's ping is 220, the network's still 20.
        play(t, 40, 20, 200, 20);
        assertTrue(checks.failures(CheckType.PINGSPOOF_C) >= 2);
        assertTrue(checks.violations(CheckType.PINGSPOOF_C) > 0);
        assertTrue(checks.kernelPing().maxExcessNanos() > 190 * MS);
    }

    @Test
    void highPingAndDelayedAcksPassPingSpoofC() {
        // A real 250 ms ping: the kernel sees it too.
        long t = play(0, 60, 250, 0, 252);
        // Windows delayed ACKs: the kernel's round trip is larger than the game's.
        t = play(t, 60, 40, 0, 140);
        // A frame of a 30 fps client on top of the network.
        play(t, 60, 40, 33, 40);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
        assertEquals(180, checks.kernelPing().samples());
    }

    @Test
    void aShortSpikePassesPingSpoofC() {
        long t = play(0, 10, 20, 0, 20);
        t = play(t, 15, 20, 200, 20);
        play(t, 30, 20, 0, 20);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
    }

    /** Behind an accelerator, 100 ms of the ping lie between it and the player, from the login on. */
    @Test
    void aPingBehindAnotherMachinePassesPingSpoofC() {
        player.joinPing(0, 121 * MS);
        play(0, 120, 120, 0, 20);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
        assertTrue(player.socket().relayed());
    }

    /** The same answers, but the ping at login says that they can come sooner. */
    @Test
    void aPingAboveTheOneAtLoginFailsPingSpoofC() {
        player.joinPing(0, 20 * MS);
        play(0, 60, 20, 100, 20);
        assertTrue(checks.failures(CheckType.PINGSPOOF_C) >= 2);
        assertTrue(player.socket().direct());
    }

    /** Fifteen seconds over the margin, a minute without a sample, fifteen more: not thirty in a row. */
    @Test
    void aRunEndsWhereNothingWasMeasuredPingSpoofC() {
        long t = play(0, 10, 20, 0, 20);
        t = play(t, 15, 20, 200, 20);
        play(t + 60_000 * MS, 15, 20, 200, 20);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
    }

    /** The kernel value a standalone server reads: the RTO column's bound for this srtt ({@code KernelRto}). */
    private static long standaloneBound(long srttMs) {
        long rtoUs = srttMs * 1_000L + 200_000L;
        long ticks = ((rtoUs + 3_999L) / 4_000L) * 100L / 250L;
        return com.rajozost.anticheat.core.latency.KernelRto.srttUpperNanos(ticks,
                com.rajozost.anticheat.core.latency.KernelRto.DEFAULT_RTO_MIN_NANOS) / MS;
    }

    @Test
    void standaloneBoundStillCatchesAConstantHold() {
        // No proxy: the bound is up to 10 ms over the real 20 ms; legit passes, a 200 ms hold still fails.
        long t = play(0, 60, 20, 0, standaloneBound(20));
        t = play(t, 60, 80, 16, standaloneBound(80));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C));
        play(t, 40, 20, 200, standaloneBound(20));
        assertTrue(checks.failures(CheckType.PINGSPOOF_C) >= 2);
        assertTrue(checks.violations(CheckType.PINGSPOOF_C) > 0);
    }

    /** One transaction every 50 ms for {@code seconds}, answered {@code rtt(i)} ms later. */
    private void play(int seconds, java.util.function.IntToLongFunction rttMs) {
        long t = 10_000 * MS;
        for (int i = 0; i < seconds * 20; i++) {
            transaction(t);
            answerTransaction(t + rttMs.applyAsLong(i) * MS);
            t += 50 * MS;
        }
    }

    @Test
    void legitPingAtTheServerListPingPassesE() {
        player.statusPing(0, 32 * MS, 20_000 * MS);
        java.util.Random random = new java.util.Random(7);
        // 30 ms line, frame wait up to 33 ms (30 fps), and 40 s of a download queueing 50-300 ms.
        play(200, i -> 30 + random.nextInt(34) + (i < 800 ? 50 + random.nextInt(250) : 0));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_E), violations.toString());
        assertEquals(ReferencePing.LAST_SECONDS, checks.status.judgedAt);
    }

    @Test
    void constantFakeLagFromTheJoinFailsE() {
        player.statusPing(0, 32 * MS, 20_000 * MS);
        java.util.Random random = new java.util.Random(7);
        play(200, i -> 30 + 200 + random.nextInt(34));
        assertEquals(5, checks.failures(CheckType.PINGSPOOF_E));
        assertTrue(checks.violations(CheckType.PINGSPOOF_E) > 0);
        assertTrue(checks.status.excess > 190 * MS);
    }

    @Test
    void answersCountedLateGiveOneJudgementPerStepE() {
        player.statusPing(0, 32 * MS, 20_000 * MS);
        // A server at 4 TPS: 600 answers only after 149 s. Before, the 60, 90 and 120 s judgements came at once with
        // the same fastest answer; now one at 149 s and the next 30 s later.
        long t = 10_000 * MS;
        for (int i = 0; i < 200 * 4; i++) {
            transaction(t);
            answerTransaction(t + 230 * MS);
            t += 250 * MS;
        }
        assertEquals(179, checks.status.judgedAt);
        assertEquals(2, checks.failures(CheckType.PINGSPOOF_E));
    }

    @Test
    void withoutAServerListPingNothingIsJudgedE() {
        play(200, i -> 230);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_E));
        assertEquals(0, checks.status.judgedAt);
    }

    @Test
    void legitPingAtTheJoinPingPassesF() {
        player.joinPing(0, 31 * MS);
        java.util.Random random = new java.util.Random(11);
        // 30 ms line, frame wait up to 50 ms (20 fps), and 40 s of a download queueing 50-300 ms.
        play(200, i -> 30 + random.nextInt(51) + (i < 800 ? 50 + random.nextInt(250) : 0));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_F), violations.toString());
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_E));
        assertEquals(ReferencePing.LAST_SECONDS, checks.join.judgedAt);
    }

    @Test
    void constantFakeLagFromTheJoinFailsF() {
        player.joinPing(0, 31 * MS);
        java.util.Random random = new java.util.Random(11);
        play(200, i -> 30 + 200 + random.nextInt(34));
        assertEquals(5, checks.failures(CheckType.PINGSPOOF_F));
        assertTrue(checks.violations(CheckType.PINGSPOOF_F) > 0);
        assertTrue(checks.join.excess > 190 * MS);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_E), "E has no server-list ping");
    }

    @Test
    void aJoinPingHeldWithTheGameIsNotJudgedAsHeldF() {
        // A lag module that also holds the keep-alive before JoinGame: the reference carries the hold, nothing fails.
        player.joinPing(0, 232 * MS);
        java.util.Random random = new java.util.Random(11);
        play(200, i -> 30 + 200 + random.nextInt(34));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_F));
    }
}
