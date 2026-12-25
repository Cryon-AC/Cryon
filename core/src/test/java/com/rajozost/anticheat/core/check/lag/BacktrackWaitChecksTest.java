package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BacktrackWaitChecksTest {

    private static final long MS = 1_000_000L;
    private static final int TARGET = 7;

    /** Kinds of timed events, replayed in time order (server writes before client packets at the same time). */
    private static final int WRITE_TX = 0;
    private static final int WRITE_MOVE = 1;
    private static final int ANSWER = 2;
    private static final int FLYING = 3;
    private static final int ATTACK = 4;

    private final List<long[]> events = new ArrayList<>();

    /**
     * 60 s of fighting at a {@code floorMs} line: a transaction and a target move every 50 ms, the target walking away
     * and back in runs of 4-12 moves, an attack every 250 ms. With {@code cheat}, answers to transactions written
     * while the next move goes away are held until a move that comes closer arrives (at most 150 ms).
     */
    private List<Violation> run(long floorMs, int jitterMs, boolean cheat, long seed) {
        return run(floorMs, jitterMs, cheat, seed, false);
    }

    /** With {@code twin}, a second player moves exactly with the target and every other attack names it. */
    private List<Violation> run(long floorMs, int jitterMs, boolean cheat, long seed, boolean twin) {
        return run(floorMs, jitterMs, cheat, seed, twin, 0);
    }

    /**
     * With {@code frameMs}, the client answers that much later while the target moves away next, in the frame that runs
     * its tick: a frame rate in step with the target.
     */
    private List<Violation> run(long floorMs, int jitterMs, boolean cheat, long seed, boolean twin, int frameMs) {
        return run(floorMs, jitterMs, cheat, seed, twin, frameMs, 0.0D);
    }

    /**
     * With {@code loss}, the share of packets both lines lose: a round trip passes before the packet is there, and what
     * comes after it waits. The player answers a run of transactions at once, and the target stands still for a while and
     * then makes one long move.
     */
    private List<Violation> run(long floorMs, int jitterMs, boolean cheat, long seed, boolean twin, int frameMs,
                                double loss) {
        Random r = new Random(seed);
        events.clear();
        int ticks = 1200;
        int[] dir = new int[ticks + 1];
        int d = 0;
        int x = 80;
        for (int k = 0; k <= ticks; k++) {
            if (x >= 4 * 32) {
                d = 1;
            } else if (x <= 48) {
                d = 0;
            } else if (r.nextDouble() < 0.15D) {
                d = 1 - d;
            }
            dir[k] = d; // 0 away, 1 closer
            x += d == 1 ? -6 : 6;
        }
        long half = floorMs / 2;
        long lastArrival = 0;
        long targetBack = 0;
        int moved = 0;
        for (int k = 0; k < ticks; k++) {
            long w = 1000 * MS + k * 50 * MS;
            events.add(new long[]{w, WRITE_TX, k});
            moved += dir[k] == 1 ? -6 : 6;
            if (loss > 0.0D && r.nextDouble() < loss) {
                targetBack = w + (floorMs + 50) * MS;
            }
            if (w >= targetBack) {
                events.add(new long[]{w + MS, WRITE_MOVE, moved});
                moved = 0;
            }
            long answer = w + floorMs * MS + (long) (r.nextDouble() * jitterMs * MS);
            if (loss > 0.0D) {
                // Three transactions a tick, as a busy server writes them.
                for (int i = 1; i <= 3; i++) {
                    long at = w + (i - 3) * 15 * MS;
                    if (r.nextDouble() < loss) {
                        answer += (floorMs + 50) * MS;
                    }
                    lastArrival = Math.max(lastArrival + 1, answer + (i - 3) * 15 * MS);
                    if (i < 3) {
                        events.add(new long[]{at, WRITE_TX, ticks + 2 * k + i});
                        events.add(new long[]{lastArrival, ANSWER, ticks + 2 * k + i});
                    }
                }
            }
            if (cheat && dir[k] == 0) {
                // Held until the next closer move reaches the client, at most 150 ms.
                int j = k;
                while (j < ticks && dir[j] == 0) {
                    j++;
                }
                long release = 1000 * MS + j * 50 * MS + MS + half * MS;
                answer = Math.max(answer, Math.min(release, w + half * MS + 150 * MS) + half * MS);
            }
            if (dir[k] == 0) {
                answer += frameMs * MS;
            }
            lastArrival = Math.max(lastArrival + 1, answer);
            events.add(new long[]{lastArrival, ANSWER, k});
            events.add(new long[]{frameMs > 0 ? lastArrival + 1 : w + 25 * MS, FLYING, 0});
            if (k % 5 == 0) {
                events.add(new long[]{w + 24 * MS, ATTACK, 0});
            }
        }
        events.sort((a, b) -> a[0] != b[0] ? Long.compare(a[0], b[0]) : Long.compare(a[1], b[1]));

        List<Violation> violations = new ArrayList<>();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        BacktrackWaitChecks checks = new BacktrackWaitChecks(CheckConfig::defaults, violations::add);
        ctx.addListeners(checks);
        ctx.serverJoinGame(0, 1);
        ctx.serverPlayerPosLook(0, 0.5, 64, 0.5, -90F, 0F, 0);
        ctx.clientFlying(1, true, 0.5, 64, 0.5, true, -90F, 0F, false);
        ctx.serverSpawnPlayer(2, TARGET, 80, 64 * 32, 16);
        if (twin) {
            ctx.serverSpawnPlayer(2, TARGET + 1, 80, 64 * 32, 16);
        }
        boolean toTwin = false;
        for (long[] e : events) {
            switch ((int) e[1]) {
                case WRITE_TX:
                    ctx.serverTransaction(e[0], 0, (short) (-1 - e[2]), false);
                    break;
                case WRITE_MOVE:
                    ctx.serverEntityRelativeMove(e[0], TARGET, (int) e[2], 0, 0, true);
                    if (twin) {
                        ctx.serverEntityRelativeMove(e[0], TARGET + 1, (int) e[2], 0, 0, true);
                    }
                    break;
                case ANSWER:
                    ctx.clientTransaction(e[0], 0, (short) (-1 - e[2]), true);
                    break;
                case FLYING:
                    ctx.clientFlying(e[0], true, 0.5, 64, 0.5, true, -90F, 0F, true);
                    break;
                default:
                    ctx.clientAttack(e[0], twin && (toTwin = !toTwin) ? TARGET + 1 : TARGET);
                    break;
            }
        }
        assertTrue(checks.pairs() > 500, "pairs " + checks.pairs());
        return violations;
    }

    @Test
    void smartBacktrackFailsAtAnyPing() {
        for (long floor : new long[]{20, 80, 200}) {
            List<Violation> v = run(floor, 20, true, floor);
            assertTrue(v.size() >= 2, floor + " ms: " + v.size());
            assertTrue(v.get(v.size() - 1).confirmed, floor + " ms");
        }
    }

    /** The failure that confirms another is judged on pairs of its own, not on the first one's again. */
    @Test
    void everyFailureHasItsOwnPairs() {
        long before = WaitSides.WARMUP_PAIRS - WaitSides.REPEAT_WARMUP_PAIRS;
        List<Violation> v = run(80, 20, true, 80);
        assertTrue(v.size() >= 2, "failures " + v.size());
        for (Violation one : v) {
            long pairs = Long.parseLong(one.detail.replaceAll(".*, (\\d+) pairs\\)", "$1"));
            assertTrue(pairs - before >= WaitSides.REPEAT_WARMUP_PAIRS, before + " then " + pairs);
            before = pairs;
        }
    }

    /**
     * Review 2026-12-20: hitting two opponents in turn restarted the move chain on every switch, so few pairs were
     * made. Also shows that the second failure confirms (decay 0.002 per pair, a failure every 300 pairs adds 2).
     */
    @Test
    void smartBacktrackOnTwoOpponentsFails() {
        for (long floor : new long[]{20, 80, 200}) {
            List<Violation> v = run(floor, 20, true, floor, true);
            assertTrue(v.size() >= 2, floor + " ms: " + v.size());
            assertTrue(v.get(v.size() - 1).confirmed, floor + " ms");
        }
        for (int seed = 0; seed < 10; seed++) {
            assertEquals(0, run(80, 120, false, seed, true).size(), "legit, two opponents, seed " + seed);
        }
    }

    @Test
    void jitterAloneNeverFails() {
        for (int seed = 0; seed < 20; seed++) {
            for (long floor : new long[]{20, 80, 200}) {
                assertEquals(0, run(floor, 120, false, seed).size(), floor + " ms, seed " + seed);
            }
        }
    }

    /**
     * The answers behind one lost packet, and those before one long move of a target whose line lost one, have one cause,
     * not ten (#469). Counted one by one they failed 8 times here.
     */
    @Test
    void linesThatLosePacketsNeverFail() {
        int failed = 0;
        for (int seed = 0; seed < 200; seed++) {
            failed += run(300, 80, false, seed, false, 0, 0.05D).size();
        }
        assertEquals(0, failed, "failures");
    }

    /** A lost packet delays the answers of about a second, not of one burst (seeds that failed before, #604). */
    @Test
    void fightsOnLinesThatLosePacketsNeverFail() {
        // Seed, transactions per tick, fps, round trip, jitter, loss in per mille.
        for (int[] line : new int[][]{{349, 2, 58, 150, 18, 11}, {2, 3, 60, 150, 19, 40}}) {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = line[0];
            c.durationMs = 300_000;
            c.fights = new long[][]{{10_000, 140_000}, {150_000, 295_000}};
            c.movingTarget = true;
            c.postTransaction = true;
            c.transactions = line[1];
            c.fps = line[2];
            c.down.baseMs = c.up.baseMs = line[3] / 2;
            c.down.jitterMs = c.up.jitterMs = line[4];
            c.down.loss = c.up.loss = line[5] / 1000.0D;
            c.down.tcp = c.up.tcp = true;
            List<Violation> violations = new ArrayList<>();
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            BacktrackWaitChecks checks = new BacktrackWaitChecks(CheckConfig::defaults, violations::add);
            ctx.addListeners(checks);
            new NetworkSimulation(c, ctx).run();
            assertTrue(checks.pairs() > 2_000, "pairs " + checks.pairs());
            assertEquals(0, violations.size(), "seed " + line[0]);
        }
    }

    /** At 10-20 fps an answer waits for its frame, whose tick follows at once (#336). */
    @Test
    void answersThatWaitForTheirFrameNeverFail() {
        for (int seed = 0; seed < 10; seed++) {
            for (long floor : new long[]{20, 80, 200}) {
                assertEquals(0, run(floor, 5, false, seed, false, 40).size(), floor + " ms, seed " + seed);
            }
        }
    }
}
