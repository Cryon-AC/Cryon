package com.rajozost.anticheat.core.check.prediction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Locale;

import org.junit.jupiter.api.Test;

/**
 * #78 load: 100 players for 60 s at 2 ticks of delay, 10 of them cheating (speed, low gravity, anti-knockback, BHop,
 * step) and set back on every failure, against the same 100 all legit. Measures PredictionA's main-thread drains (the
 * server's cost: prediction, setback target, the strict answer) per server tick and the bytes they allocate. The
 * Bukkit teleport and the block resync are not in it (a setback costs one teleport and one {@code S22} per chunk
 * column the 3x3x3 touches, 1 to 4 with 27 blocks at most; LiveLagTest's {@code /ac perf} has them on a real server).
 */
class SetbackLoadTest {

    private static final int PLAYERS = 100;
    private static final int TICKS = 1200;
    private static final int ROUNDS = 3;
    private static final PredictionSetbackTest.Cheat[] CHEATS = {PredictionSetbackTest.Cheat.SPEED,
            PredictionSetbackTest.Cheat.LOW_GRAVITY, PredictionSetbackTest.Cheat.ANTI_KB,
            PredictionSetbackTest.Cheat.BHOP, PredictionSetbackTest.Cheat.STEP};

    private static long[] run(boolean cheaters) {
        long nanos = 0;
        long alloc = 0;
        long setbacks = 0;
        long legitSetbacks = 0;
        for (int p = 0; p < PLAYERS; p++) {
            PredictionSetbackTest t = new PredictionSetbackTest();
            t.delay = 2;
            boolean cheat = cheaters && p % 10 == 0;
            if (cheat) {
                t.cheat = CHEATS[(p / 10) % CHEATS.length];
                t.cheatFrom = 40;
            }
            t.run(TICKS, 7_000 + p, p % 3 == 0 ? 60 : 0, p % 2 == 0);
            nanos += t.drainNanos;
            alloc += t.drainAlloc;
            setbacks += t.setbackCount;
            if (!cheat) {
                legitSetbacks += t.setbackCount;
            }
        }
        return new long[]{nanos, alloc, setbacks, legitSetbacks};
    }

    /**
     * 10 % cheaters may cost at most this many times what the same players all legit cost (about 1.05 measured). The two
     * run right after each other, so a busy runner slows both, and the best pair counts: a real slowdown is in every
     * pair, a neighbour's burst or a GC pause only in some (it failed once on CI on a fixed 1.0 ms difference).
     */
    private static final double MAX_RATIO = 1.5D;
    private static final int MAX_ROUNDS = 8;

    @Test
    void tenPercentCheatersCostNoMeasurableTickTime() {
        run(true); // warm-up
        run(false);
        double best = Double.MAX_VALUE;
        double legitMs = 0.0D;
        double mixedMs = 0.0D;
        long[] legit = null;
        long[] mixed = null;
        int rounds = 0;
        while (rounds < ROUNDS || best > MAX_RATIO && rounds < MAX_ROUNDS) {
            // Every other pair the other way round: neither side always has the warmer code.
            boolean legitFirst = rounds % 2 == 0;
            long[] first = run(!legitFirst);
            long[] second = run(legitFirst);
            legit = legitFirst ? first : second;
            mixed = legitFirst ? second : first;
            double ratio = (double) mixed[0] / legit[0];
            if (ratio < best) {
                best = ratio;
                legitMs = legit[0] / 1e6D / TICKS;
                mixedMs = mixed[0] / 1e6D / TICKS;
            }
            rounds++;
        }
        System.out.printf(Locale.ROOT, "SetbackLoadTest: %d players, %d ticks, best of %d pairs: all legit %.3f ms/tick, "
                        + "10 %% cheating %.3f ms/tick (%.2f times, %d setbacks), allocated %d / %d bytes%n", PLAYERS,
                TICKS, rounds, legitMs, mixedMs, best, mixed[2], legit[1], mixed[1]);
        assertEquals(0, legit[2], "legit players set back");
        assertEquals(0, mixed[3], "legit players set back next to cheaters");
        assertTrue(mixed[2] > 100, "setbacks " + mixed[2]);
        assertTrue(best <= MAX_RATIO, "10 % cheaters cost " + best + " times all legit in the best of " + rounds
                + " pairs (" + mixedMs + " against " + legitMs + " ms per tick)");
        // What the prediction itself costs is the JMH-budget job's, against the base commit on the same runner.
        // Legit ticks allocate next to nothing (PerfGuardTest's alloc.prediction: about 8 B/tick). A cheater's extra
        // bytes are its failures' alert texts (String.format per failure, as for every check), not the setbacks.
        assertTrue(legit[1] < 32L * PLAYERS * TICKS, "legit allocated " + legit[1] + " bytes");
    }
}
