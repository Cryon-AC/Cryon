package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.util.Stamps;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Random;
import java.util.UUID;
import java.util.function.LongPredicate;
import java.util.function.LongUnaryOperator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PingSpoofD: transactions the client's machine had while its game ran ticks without them. */
class KernelHoldTest {

    private static final long MS = 1_000_000L;

    private final PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
    private final PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, v -> { });
    private short nextTx = -1;
    private short nextAck = -1;
    private final Random random = new Random(11);
    /** Transactions not answered and not acknowledged yet: {written, acknowledgement back, answer}. */
    private final Deque<long[]> pending = new ArrayDeque<>();
    private final Deque<long[]> unacked = new ArrayDeque<>();
    private long acknowledged = Stamps.NEVER;

    KernelHoldTest() {
        player.addListeners(checks);
    }

    private void transaction(long nanos) {
        player.serverTransaction(nanos, 0, nextTx--, false);
    }

    private void answerTransaction(long nanos) {
        player.clientTransaction(nanos, 0, nextAck--, true);
    }

    /**
     * PingSpoofD: {@code seconds} of play at 1 ms resolution. A transaction every 50 ms; the client's kernel ACK is
     * back {@code rtt} ms after the write (plus {@code delayedAck}); the answer after {@code rtt}, a frame wait of
     * 0-16 ms and {@code held(t)} ms. The server reads its socket every 25 ms while an answer is 20 ms late, which says
     * what the client's machine has acknowledged by then.
     */
    private long playHolds(long start, int seconds, long rtt, long delayedAck, LongUnaryOperator held) {
        return playHolds(start, seconds, rtt, delayedAck, held, ms -> false, ms -> false);
    }

    /**
     * As above; no tick arrives while {@code silent(ms)} (a frozen game, or ticks queued unread), and while
     * {@code paused(ms)} the server stands still: it writes nothing and reads nothing, so what arrives meanwhile is
     * read when it resumes (ticks first, as they were sent).
     */
    private long playHolds(long start, int seconds, long rtt, long delayedAck, LongUnaryOperator held,
                           LongPredicate silent, LongPredicate paused) {
        int queuedTicks = 0;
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
        // Legit on a small slow server (2026-11-28): the game froze ~300 ms every 1.3 s. The kernel ACKs every transaction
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

    /** Ten seconds with an answer to judge can be minutes of a calm line: what is held now and then is no hold. */
    @Test
    void heldSecondsMinutesApartAreNoHoldTogether() {
        long t = playHolds(0, 10, 20, 0, ms -> 0);
        for (int time = 0; time < 12; time++) {
            t = playHolds(t, 1, 20, 0, ms -> 300);
            t = playHolds(t, 99, 20, 0, ms -> 0);
        }
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_D));
    }
}
