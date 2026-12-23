package com.rajozost.anticheat.core.check.timer;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Timer on a modern server (1.21.11, {@code CLIENT_TICK_END} read by the server itself): a legitimate client never fails
 * a tick whatever {@code /tick rate}, {@code freeze} and {@code step} do under bad networks and frame rates, and a timer
 * is caught against the tick length the server set.
 */
class TimerTickRateTest {

    private static final double MINUTE = 60_000;

    private static long[] run(TimerSimulation.Profile profile, long seed, double speed) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        ctx.serverVersion(0, 774);
        ctx.clientVersion(0, 774);
        ctx.clientTickEnd(0);
        TimerChecks timer = new TimerChecks(CheckConfig::defaults, v -> { });
        ctx.addTickListener(timer);
        profile.modern = true;
        new TimerSimulation(profile, seed).run(5 * MINUTE, speed, MINUTE, ctx);
        return new long[]{timer.failedTicks(CheckType.TIMER_A), timer.failedTicks(CheckType.TIMER_B),
                timer.failedTicks(CheckType.TIMER_C)};
    }

    /** Rate changes both ways, a freeze with steps at a slow rate, a sprint, and the slowest rate there is. */
    private static double[][] script() {
        return new double[][]{{20_000, 10, 0, 0}, {40_000, 20, 0, 0}, {60_000, 5, 0, 0}, {80_000, 5, 1, 0},
                {90_000, 5, 1, 12}, {100_000, 5, 0, 0}, {120_000, 60, 0, 0}, {140_000, 7.3, 0, 0}, {140_100, 13, 0, 0},
                {140_200, 20, 0, 0}, {160_000, 1, 0, 0}, {180_000, 20, 0, 0}, {200_000, 10, 0, 0},
                {220_000, 10, 1, 0}, {240_000, 10, 0, 0}, {260_000, 20, 0, 0}};
    }

    private static List<TimerSimulation.Profile> networks() {
        List<TimerSimulation.Profile> list = new ArrayList<>();
        for (TimerSimulation.Profile p : TimerChecksTest.legitProfiles()) {
            // Freezes above 1.8's second and pauses without a tick are the old client's; both exist here as frames.
            p.tickPausePerSecond = 0;
            list.add(p);
        }
        return list;
    }

    @Test
    void legitimateClientsNeverFail() {
        List<String> failed = new ArrayList<>();
        for (int scripted = 0; scripted < 2; scripted++) {
            for (long seed = 1; seed <= 12; seed++) {
                for (TimerSimulation.Profile p : networks()) {
                    p.tickRates = scripted == 0 ? new double[0][] : script();
                    long[] f = run(p, seed, 1.0D);
                    if (f[0] + f[1] + f[2] > 0) {
                        failed.add((scripted == 0 ? "" : "/tick, ") + p + " seed " + seed + ": A " + f[0] + ", B "
                                + f[1] + ", C " + f[2]);
                    }
                }
            }
        }
        assertEquals(new ArrayList<>(), failed);
    }

    @Test
    void timersAreJudgedAgainstTheServersRate() {
        for (double rate : new double[]{20, 10, 5}) {
            TimerSimulation.Profile p = new TimerSimulation.Profile();
            p.tickRates = new double[][]{{5_000, rate, 0, 0}};
            long[] fast = run(p, 1, 1.05D);
            assertTrue(fast[0] + fast[2] > 0, rate + " ticks per second, 5% faster: A " + fast[0] + ", C " + fast[2]);
            long[] slow = run(p, 1, 0.9D);
            assertTrue(slow[1] > 0, rate + " ticks per second, 10% slower: B " + slow[1]);
        }
    }
}
