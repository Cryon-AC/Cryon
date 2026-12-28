package com.rajozost.anticheat.core.check.pingspoof;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** PingSpoofG: transactions answered slower than keep-alives, which the network thread answers. */
class AnswerGapTest {

    private static final long MS = 1_000_000L;

    private final List<Violation> violations = new ArrayList<>();
    private final PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
    private final PingSpoofChecks checks = new PingSpoofChecks(CheckConfig::defaults, violations::add);
    private short nextTx = -1;
    private short nextAck = -1;

    AnswerGapTest() {
        player.addListeners(checks);
    }

    private void transaction(long nanos) {
        player.serverTransaction(nanos, 0, nextTx--, false);
    }

    private void answerTransaction(long nanos) {
        player.clientTransaction(nanos, 0, nextAck--, true);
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
                        + ping.gap.maxNanos() / 1e6 + ", held " + ping.gap.held() + "/" + ping.gap.overtakes());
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

    /** Ticks that take most of 50 ms come one by one, each long after the one before, but one frame ran them. */
    @Test
    void slowComputersPassG() {
        for (int cost : new int[]{30, 40, 45, 49, 55}) {
            for (long seed = 1; seed <= 4; seed++) {
                long s = seed;
                PingSpoofChecks ping = simulate(seed, c -> {
                    c.fights = new long[][]{{0, c.durationMs}};
                    c.tickCostMs = cost;
                    c.tickSendShare = s % 3 / 2.0D;
                    c.drawsAfterTicks = s % 2 == 0;
                    c.fps = s <= 2 ? 60 : 20;
                });
                assertTrue(ping.gap.compared() > 10, "judged " + ping.gap.compared());
                assertEquals(0, ping.failures(CheckType.PINGSPOOF_G), cost + " ms, seed " + seed + ": " + violations);
            }
        }
    }

    /** The line is free only while the game stands still: no transaction is answered then, but the keep-alives are. */
    @Test
    void aLineThatIsFastWhileTheGameIsFrozenPassesG() {
        for (long t = 0; t < 180_000; t += 50) {
            boolean frozen = t % 4_000 >= 3_000;
            if (!frozen) {
                transaction(t * MS);
                answerTransaction((t + 220) * MS);
            }
            if (t % 1_000 == 500) {
                player.serverKeepAlive((t + 1) * MS, t);
                player.clientKeepAlive((t + 1 + (frozen ? 30 : 215)) * MS, t);
            }
        }
        assertTrue(checks.gap.compared() > 10, "judged " + checks.gap.compared());
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
    }

    /**
     * An upload queue of 200 ms empties for a moment while the game stands still for 200 ms, so one keep-alive now and
     * then is much faster than every answer. The others overtake a transaction too, and none shows an answer that was held.
     */
    @Test
    void aBusyLineThatEmptiesForAMomentPassesG() {
        java.util.TreeMap<Long, Runnable> wire = new java.util.TreeMap<>();
        for (long t = 0; t < 180_000; t += 50) {
            long sent = t * MS;
            wire.put(sent, () -> transaction(sent));
            wire.put(emptied(t + 10, true) * MS + t * 10, () -> answerTransaction(emptied(sent / MS + 10, true) * MS));
            wire.put(emptied(t + 20, true) * MS + t * 10 + 1, () -> player.clientFlying(emptied(sent / MS + 20, true) * MS,
                    true, 0.0D, 64.0D, 0.0D, false, 0.0F, 0.0F, true));
            if (t % 250 == 50) {
                wire.put(sent + 1, () -> player.serverKeepAlive(sent + 1, sent));
                wire.put(emptied(t + 10, false) * MS + t * 10 - 1,
                        () -> player.clientKeepAlive(emptied(sent / MS + 10, false) * MS, sent));
            }
        }
        wire.values().forEach(Runnable::run);
        assertTrue(checks.gap.nanos() > 80 * MS, "gap " + checks.gap.nanos() / 1e6);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
    }

    /** When what the client could write at {@code ms} arrives; the game writes nothing in the first 200 ms of every 3 s. */
    private static long emptied(long ms, boolean byGame) {
        long into = ms % 3_000;
        long written = byGame && into < 200 ? ms - into + 200 : ms;
        into = written % 3_000;
        // The queue is empty from 50 to 150 ms into the freeze: what was in it has arrived by then.
        return into >= 50 && into < 150 ? written + 10 : into < 50 ? written - into + 60
                : Math.min(written + 210, written - into + 3_060);
    }

    /**
     * 20 fps in step with the server's ticks, and each transaction comes as the game reads its queue: it waits for the
     * next frame, and the keep-alive behind it is answered just before the older transaction this frame read.
     */
    @Test
    void transactionsThatComeAsTheGameReadsItsQueuePassG() {
        transaction(0);
        for (long t = 50; t < 180_000; t += 50) {
            transaction(t * MS);
            player.serverKeepAlive(t * MS + 1, t);
            player.clientKeepAlive((t + 30) * MS, t);
            answerTransaction((t + 30) * MS + MS / 10);
            player.clientFlying((t + 31) * MS, true, 0.0D, 64.0D, 0.0D, false, 0.0F, 0.0F, true);
        }
        assertTrue(checks.gap.nanos() > 40 * MS, "waits " + checks.gap.nanos() / 1e6);
        assertEquals(0, checks.failures(CheckType.PINGSPOOF_G), violations.toString());
    }
}
