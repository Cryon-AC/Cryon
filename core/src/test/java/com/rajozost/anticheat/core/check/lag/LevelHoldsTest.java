package com.rajozost.anticheat.core.check.lag;

import static com.rajozost.anticheat.core.check.lag.LagLine.MS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** BacktrackA's level holds: a delay switched on and off again and again, on any line and in fights without a pause. */
class LevelHoldsTest {

    private final LevelHolds holds = new LevelHolds();
    private long now;

    /** Held answers 50 ms apart, then one on time; all this many ms late. */
    private boolean hold(boolean combat, long onTime, long... late) {
        for (long ms : late) {
            holds.held(now += 50 * MS, ms * MS, combat);
        }
        return holds.ended(onTime * MS);
    }

    private int holdsUntilFailure(boolean combat, long onTime, long... late) {
        holds.ended(onTime * MS);
        for (int i = 1; i <= 30; i++) {
            if (hold(combat, onTime, late)) {
                return i;
            }
            now += 600 * MS;
        }
        return 0;
    }

    @Test
    void aDelaySwitchedOnAndOffFails() {
        assertEquals(LevelHolds.ROW, holdsUntilFailure(true, 5, 100, 110, 95, 105, 100, 98));
    }

    @Test
    void onlyInFights() {
        assertEquals(0, holdsUntilFailure(false, 5, 100, 110, 95, 105, 100, 98));
    }

    /** A lost segment lets go of everything it held at once. */
    @Test
    void aStallThatDrainsIsNotLevel() {
        assertEquals(0, holdsUntilFailure(true, 5, 300, 250, 200, 150, 100, 60));
    }

    /** A line whose delay drifts over the limit of 50 ms and back again. */
    @Test
    void aDriftOverTheLimitIsNoStep() {
        assertEquals(0, holdsUntilFailure(true, 48, 52, 58, 60, 60, 57, 53));
    }

    @Test
    void holdsOfOtherLengthsStartTheRowAnew() {
        holds.ended(5 * MS);
        for (int i = 0; i < 30; i++) {
            long late = i % 3 == 0 ? 200 : 100;
            assertFalse(hold(true, 5, late, late, late, late, late, late));
        }
    }

    private static long[] backtrackA(long seed, Consumer<NetworkSimulation.Config> tweak) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.durationMs = 180_000;
        c.fights = new long[][]{{5_000, 180_000}};
        tweak.accept(c);
        long[] count = new long[2];
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ctx.addListeners(new LagChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.BACKTRACK_A) {
                count[0]++;
                count[1] += v.confirmed ? 1 : 0;
            }
        }));
        new NetworkSimulation(c, ctx).run();
        return count;
    }

    /** A Backtrack that opens for a moment again and again in one long fight, also on a line over 80 ms. */
    @Test
    void pulsesInAFightWithoutPausesAreCaught() {
        for (int ping : new int[]{20, 80, 120}) {
            for (long ms : new long[]{100, 150, 230}) {
                for (long seed = 1; seed <= 3; seed++) {
                    long[] n = backtrackA(seed, c -> {
                        c.down.baseMs = c.up.baseMs = ping / 2.0;
                        c.cheat = NetworkSimulation.Cheat.PULSE_BACKTRACK;
                        c.cheatMs = ms;
                        c.pulseEveryMs = 900;
                    });
                    assertTrue(n[1] > 0, ms + " ms at " + ping + " ms, seed " + seed + ": " + n[0] + " failures");
                }
            }
        }
    }

    /** Routes whose delay drifts by up to 60 ms, on lines of every length and with slow frames. */
    @Test
    void driftingLinesNeverFail() {
        for (int ping : new int[]{20, 80, 150}) {
            for (int driftMs : new int[]{45, 60}) {
                for (int fps : new int[]{19, 60}) {
                    for (long seed = 1; seed <= 4; seed++) {
                        long every = 3_000 * seed;
                        long[] n = backtrackA(seed, c -> {
                            c.down.baseMs = c.up.baseMs = ping / 2.0;
                            c.down.jitterMs = c.up.jitterMs = 3;
                            c.down.driftMs = driftMs;
                            c.down.driftEveryMs = every;
                            c.fps = fps;
                        });
                        assertEquals(0, n[0], driftMs + " ms at " + ping + " ms, " + fps + " fps, seed " + seed);
                    }
                }
            }
        }
    }
}
