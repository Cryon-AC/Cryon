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

    @Test
    void tenPercentCheatersCostNoMeasurableTickTime() {
        run(true); // warm-up
        run(false);
        // Interleaved rounds, the fastest of each: one GC pause or a busy CI neighbour in a single run is not the cost.
        long[] legit = run(false);
        long[] mixed = run(true);
        for (int round = 1; round < ROUNDS; round++) {
            long[] l = run(false);
            long[] m = run(true);
            legit[0] = Math.min(legit[0], l[0]);
            mixed[0] = Math.min(mixed[0], m[0]);
        }
        double legitMs = legit[0] / 1e6D / TICKS;
        double mixedMs = mixed[0] / 1e6D / TICKS;
        System.out.printf(Locale.ROOT, "SetbackLoadTest: %d players, %d ticks: all legit %.3f ms/tick, 10 %% cheating "
                        + "%.3f ms/tick (%d setbacks), allocated %d / %d bytes%n", PLAYERS, TICKS, legitMs, mixedMs,
                mixed[2], legit[1], mixed[1]);
        assertEquals(0, legit[2], "legit players set back");
        assertEquals(0, mixed[3], "legit players set back next to cheaters");
        assertTrue(mixed[2] > 100, "setbacks " + mixed[2]);
        // A server tick is 50 ms. 10 cheaters with their setbacks add at most a fraction of a millisecond to 100
        // players' drains (about 2 ms of CPU time per tick here). The absolute ceiling only catches an order of
        // magnitude: on CI four test forks share the runner's CPUs with their JIT and GC threads, and the same code
        // measured 5.0 ms (main ac873c0). The per-check budget against the base commit on the same runner is the
        // JMH-budget job's.
        assertTrue(mixedMs - legitMs < 1.0D, "cheaters add " + (mixedMs - legitMs) + " ms per tick");
        assertTrue(mixedMs < 10.0D, mixedMs + " ms per tick");
        // Legit ticks allocate next to nothing (PerfGuardTest's alloc.prediction: about 8 B/tick). A cheater's extra
        // bytes are its failures' alert texts (String.format per failure, as for every check), not the setbacks.
        assertTrue(legit[1] < 32L * PLAYERS * TICKS, "legit allocated " + legit[1] + " bytes");
    }
}
