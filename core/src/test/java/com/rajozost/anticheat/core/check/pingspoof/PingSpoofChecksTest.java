package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.util.Stamps;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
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

    /**
     * PingSpoofD: {@code seconds} of play at 1 ms resolution. A transaction every 50 ms; the client's kernel ACK is
     * back {@code rtt} ms after the write (plus {@code delayedAck}); the answer after {@code rtt}, a frame wait of
     * 0-16 ms and {@code held(t)} ms. The server reads its socket every 25 ms while an answer is 20 ms late, which says
     * what the client's machine has acknowledged by then.
     */
    private long playHolds(long start, int seconds, long rtt, long delayedAck, java.util.function.LongUnaryOperator held) {
        return playHolds(start, seconds, rtt, delayedAck, held, ms -> false, ms -> false);
    }

    /**
     * As above; no tick arrives while {@code silent(ms)} (a frozen game, or ticks queued unread), and while
     * {@code paused(ms)} the server stands still: it writes nothing and reads nothing, so what arrives meanwhile is
     * read when it resumes (ticks first, as they were sent).
     */
    private long playHolds(long start, int seconds, long rtt, long delayedAck, java.util.function.LongUnaryOperator held,
                           java.util.function.LongPredicate silent, java.util.function.LongPredicate paused) {
        java.util.Random random = new java.util.Random(11);
        int queuedTicks = 0;
        java.util.ArrayDeque<long[]> pending = new java.util.ArrayDeque<>(); // {written, ackBack, answer}
        java.util.ArrayDeque<long[]> unacked = new java.util.ArrayDeque<>();
        long acknowledged = Stamps.NEVER;
        long end = start + seconds * 1000L;
        for (long ms = start; ms < end; ms++) {
            if (ms % 50 == 25 && !silent.test(ms)) {
                queuedTicks++;
            }
            if (paused.test(ms)) {
                continue;
            }
            for (; queuedTicks > 0; queuedTicks--) {
                tick(ms * MS);
            }
            if (ms % 50 == 0) {
                transaction(ms * MS);
                long[] tx = {ms, ms + rtt + delayedAck, ms + rtt + random.nextInt(17) + held.applyAsLong(ms)};
                pending.add(tx);
                unacked.add(tx);
            }
            while (!unacked.isEmpty() && unacked.peek()[1] <= ms) {
                acknowledged = unacked.poll()[0] * MS;
            }
            while (!pending.isEmpty() && pending.peek()[2] <= ms) {
                pending.poll();
                answerTransaction(ms * MS);
            }
            if (ms % 25 == 12 && ms * MS - player.latency().answerDueNanos() >= 20 * MS && !pending.isEmpty()) {
                player.socketSample(ms * MS, ms * MS, ConnectionEvents.PEER_PLAYER, acknowledged, 0L, -1, 0);
            }
        }
        return end;
    }

    @Test
    void lowPingLegitAndOneFreezePassPingSpoofD() {
        long t = playHolds(0, 30, 20, 0, ms -> 0);
        // A 400 ms freeze (chunk load, GC) once.
        t = playHolds(t, 5, 20, 0, ms -> ms % 5000 < 400 ? 400 - ms % 5000 : 0);
        // Windows delayed ACKs (up to 200 ms): the proof comes later, never earlier.
        playHolds(t, 30, 20, 200, ms -> 0);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_D));
    }

    @Test
    void repeatedClientFreezesPassPingSpoofD() {
        // The owner on mc-test 2026-11-28 (legit): the game froze ~300 ms every 1.3 s. The kernel ACKs every transaction
        // at once, the game answers them at the start of its next frame, before that frame's ticks.
        // (The harness adds the frame wait of 0-16 ms to every answer; ticks resume after the last of them.)
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        playHolds(t, 20, 20, 0, ms -> ms % 1300 < 300 ? 300 - ms % 1300 : 0, ms -> ms % 1300 < 340, ms -> false);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_D));
    }

    @Test
    void serverPausesPassPingSpoofD() {
        // The server stands still 250 ms every second (GC, swap, CPU steal on a small VM): answers wait unread.
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        playHolds(t, 20, 20, 0, ms -> 0, ms -> false, ms -> ms % 1000 >= 700 && ms % 1000 < 950);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_D));
    }

    @Test
    void fakeLagDuringServerPausesStillFailsPingSpoofD() {
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        playHolds(t, 15, 20, 0, ms -> 350, ms -> false, ms -> ms % 1000 >= 700 && ms % 1000 < 800);
        assertTrue(checks.failures(CheckType.PINGSPOOF_D) >= 3, "failures " + checks.failures(CheckType.PINGSPOOF_D));
    }

    @Test
    void fakeLagInFightsFailsPingSpoofD() {
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        // FakeLag 350 ms, on for 15 s.
        playHolds(t, 15, 20, 0, ms -> 350);
        assertTrue(checks.failures(CheckType.PINGSPOOF_D) >= 3, "failures " + checks.failures(CheckType.PINGSPOOF_D));
        assertTrue(checks.violations(CheckType.PINGSPOOF_D) > 0);
        assertTrue(checks.kernelHold().judged() > 0);
    }

    /** FakeLag 300 ms for 8 s of every 16: PingSpoofC's fastest answer hides it, PingSpoofD sees every hold. */
    @Test
    void fakeLagSwitchedOnAndOffFailsPingSpoofD() {
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        long failed = 0;
        for (int fight = 0; fight < 3; fight++) {
            t = playHolds(t, 8, 20, 0, ms -> 300);
            assertTrue(checks.failures(CheckType.PINGSPOOF_D) > failed, "fight " + fight);
            t = playHolds(t, 8, 20, 0, ms -> 0);
            failed = checks.failures(CheckType.PINGSPOOF_D);
        }
        assertTrue(checks.violations(CheckType.PINGSPOOF_D) > 0);
    }

    @Test
    void fakeLagAt80MsFailsPingSpoofD() {
        fakeLagFailsPingSpoofD(80);
    }

    @Test
    void fakeLagAt200MsFailsPingSpoofD() {
        fakeLagFailsPingSpoofD(200);
    }

    /** At this ping something written is always on its way: the queue is never empty. */
    private void fakeLagFailsPingSpoofD(long ping) {
        long t = playHolds(0, 20, ping, 0, ms -> 0);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_D));
        playHolds(t, 15, ping, 0, ms -> 350);
        assertTrue(checks.failures(CheckType.PINGSPOOF_D) >= 3, "failures " + checks.failures(CheckType.PINGSPOOF_D));
    }

    private void tick(long nanos) {
        player.socket().onTick(nanos, true, false);
        checks.onClientTick(player, nanos);
    }

    /** What a proxy acknowledges says nothing about the player behind it. */
    @Test
    void aProxysSocketProvesNothing() {
        for (int i = 0; i < 400; i++) {
            long t = i * 50 * MS;
            transaction(t);
            player.socketSample(t + 25 * MS, t + 25 * MS, ConnectionEvents.PEER_PROXY, t, 0L, 5_000, 0);
            tick(t + 40 * MS);
            if (i >= 6) {
                answerTransaction(t + 45 * MS);
            }
        }
        assertEquals(0, checks.kernelHold().judged());
        assertEquals(0, checks.kernelPing().samples());
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_C) + checks.failures(CheckType.PINGSPOOF_D));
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

    /** One transaction per tick and a keep-alive every 2 s, answered after the given round trips (ms). */
    private void playG(int seconds, java.util.function.IntToLongFunction txMs, java.util.function.IntToLongFunction kaMs) {
        long t = 10_000 * MS;
        long id = 1;
        for (int i = 0; i < seconds * 20; i++) {
            transaction(t);
            answerTransaction(t + txMs.applyAsLong(i) * MS);
            if (i % 40 == 0) {
                player.serverKeepAlive(t + MS, id);
                player.clientKeepAlive(t + MS + kaMs.applyAsLong(i) * MS, id);
                id++;
            }
            t += 50 * MS;
        }
    }

    @Test
    void legitFrameWaitPassesG() {
        java.util.Random random = new java.util.Random(3);
        // 30 ms line with 0-8 ms jitter; transactions wait up to a 20 fps frame; 40 s of a download queueing both.
        playG(200, i -> 30 + random.nextInt(9) + random.nextInt(51) + (i < 800 ? 50 + random.nextInt(250) : 0),
                i -> 30 + random.nextInt(9) + (i < 800 ? 50 + random.nextInt(250) : 0));
        assertTrue(checks.gap.compared() > 30, "judged " + checks.gap.compared());
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
    }

    @Test
    void tabbedOutAtFourFpsPassesG() {
        java.util.Random random = new java.util.Random(5);
        playG(120, i -> 30 + random.nextInt(250), i -> 30);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
    }

    @Test
    void oneFastKeepAliveFailsOnceG() {
        java.util.Random random = new java.util.Random(4);
        // A line that swings by 160 ms: one keep-alive of 40 is 80 ms faster than every transaction. It stays the
        // fastest for six judgements, but is one piece of evidence.
        playG(80, i -> 220 + random.nextInt(160), i -> i == 800 ? 140 : 230 + random.nextInt(140));
        assertEquals(1, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
        assertEquals(0, checks.violations(CheckType.PINGSPOOF_G), violations.toString());
    }

    @Test
    void onlyTransactionAnswersDelayedFailG() {
        java.util.Random random = new java.util.Random(9);
        // FakeLag/Backtrack that holds only C0F 100 ms: keep-alives keep the real 30 ms.
        playG(120, i -> 130 + random.nextInt(51), i -> 30 + random.nextInt(5));
        assertTrue(checks.failures(CheckType.PINGSPOOF_G) > 10);
        assertTrue(checks.violations(CheckType.PINGSPOOF_G) > 0);
        assertTrue(checks.gap.nanos() > 90 * MS);
    }

    /** {@link NetworkSimulation} without fights (20 ms line unless changed), PingSpoofA-G listening. */
    private PingSpoofChecks simulate(long seed, java.util.function.Consumer<NetworkSimulation.Config> setup) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.fights = new long[0][];
        setup.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        PingSpoofChecks ping = new PingSpoofChecks(CheckConfig::defaults, violations::add);
        ctx.addListeners(ping);
        new NetworkSimulation(c, ctx).run();
        return ping;
    }

    @Test
    void frameLockedLowFpsWhileTabbedOutPassesG() {
        // The owner, 2026-12-19: tabbed out (unfocused FPS cap), "+21 ms held in the client" twice. A capped client's
        // frames are locked to the server's ticks, so every transaction waits the same part of a frame.
        for (double fps : new double[]{20, 10, 40, 30, 25, 5}) {
            for (long seed = 1; seed <= 3; seed++) {
                PingSpoofChecks ping = simulate(seed, c -> {
                    c.fps = fps;
                    c.steadyFrames = true;
                });
                assertTrue(ping.gap.compared() > 10, fps + " fps: judged " + ping.gap.compared());
                assertEquals(0, ping.failures(CheckType.PINGSPOOF_G), fps + " fps, seed " + seed + ": " + violations);
                if (fps == 20) {
                    // The case seen live: the wait is well over the old 20 ms margin.
                    assertTrue(ping.gap.maxNanos() > 30 * MS, "20 fps gap " + ping.gap.maxNanos() / 1e6);
                }
            }
        }
    }

    @Test
    void frameLockedLowFpsOnABadLinePassesG() {
        for (long seed = 1; seed <= 3; seed++) {
            PingSpoofChecks ping = simulate(seed, c -> {
                c.fps = 20;
                c.steadyFrames = true;
                c.down.baseMs = c.up.baseMs = 30;
                c.down.jitterMs = c.up.jitterMs = 25;
                c.down.loss = c.up.loss = 0.02;
                c.up.burstsPerSecond = 0.3;
            });
            assertEquals(0, ping.failures(CheckType.PINGSPOOF_G), "seed " + seed + ": " + violations);
        }
    }

    @Test
    void transactionsDelayedAtHighFpsFailG() {
        // Only C0F held; keep-alives and ticks pass. A frame that runs ticks while an arrived transaction waits is no
        // vanilla frame, so the old 20 ms margin applies, whether the cheat lets them go on a timer or in its tick.
        for (long delay : new long[]{40, 60, 100}) {
            for (boolean onTick : new boolean[]{false, true}) {
                violations.clear();
                PingSpoofChecks ping = simulate(7, c -> {
                    c.cheat = NetworkSimulation.Cheat.TRANSACTION_DELAY;
                    c.cheatMs = delay;
                    c.cheatOnTick = onTick;
                });
                assertTrue(ping.violations(CheckType.PINGSPOOF_G) > 0, delay + " ms, on tick " + onTick + ": gap "
                        + ping.gap.maxNanos() / 1e6 + ", skips " + ping.gap.skips() + "/" + ping.gap.overtakes());
            }
        }
    }

    @Test
    void bothHeldIsNotJudgedAsHeldG() {
        // A lag module that holds keep-alives too looks like ping here (PingSpoofC/E/F judge that).
        java.util.Random random = new java.util.Random(9);
        playG(120, i -> 230 + random.nextInt(51), i -> 230 + random.nextInt(5));
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G));
    }
}
