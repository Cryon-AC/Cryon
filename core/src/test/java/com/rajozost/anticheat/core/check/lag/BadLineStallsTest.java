package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FakeLagA on lines whose jitter and lost packets stall the uplink by themselves, in and out of fights alike. */
class BadLineStallsTest {

    /** One-way delay, jitter (ms) and loss of lines that stall about once a second. */
    private static final double[] WORST = {20, 70, 0.02D};
    private static final double[] BAD = {20, 35, 0.02D};

    /**
     * Two of 600 such sessions were confirmed until 2026-12-28: a calm quarter of a minute happened to show hardly any of
     * the stalls that then came in the fight.
     */
    @Test
    void stallsThatAShortCalmDidNotShowAreNoFakeLag() {
        for (long seed : new long[] {34, 503, 1, 2, 3}) {
            assertEquals(0, confirmed(seed, WORST, Cheat.NONE, 0L), "seed " + seed);
        }
    }

    @Test
    void aFakeLagOnABadLineIsCaught() {
        for (long hold : new long[] {200, 300}) {
            for (long seed = 1; seed <= 4; seed++) {
                assertTrue(confirmed(seed, BAD, Cheat.FAKELAG, hold) > 0, hold + " ms, seed " + seed);
            }
        }
    }

    /**
     * Wi-Fi that is silent for a moment every 8 s, each way for itself, on the two of 2,000 seeds that were confirmed until
     * 2026-12-29. The player's machine is silent as well, so the kernel shows that the line died.
     */
    @Test
    void aLineThatDiesAgainAndAgainIsNoFakeLag() {
        for (long seed : new long[] {413, 1154}) {
            assertEquals(0, confirmed(wifi(seed), Cheat.NONE, 0L), "seed " + seed);
        }
    }

    @Test
    void aFakeLagOnSuchWifiIsCaught() {
        for (long hold : new long[] {200, 300}) {
            for (long seed = 1; seed <= 4; seed++) {
                assertTrue(confirmed(wifi(seed), Cheat.FAKELAG, hold) > 0, hold + " ms, seed " + seed);
            }
        }
    }

    /** Its machine is as silent as behind bad Wi-Fi, but only while it fights. */
    @Test
    void aLagSwitchInFightsIsCaught() {
        for (long seed = 1; seed <= 6; seed++) {
            Config c = wifi(seed);
            c.down.loss = c.up.loss = 0.0D;
            c.down.burstsPerSecond = 0.0D;
            c.up.burstsPerSecond = 0.5D;
            c.up.burstMinMs = 200;
            c.up.burstWindows = fights(seed);
            assertTrue(confirmed(c, Cheat.NONE, 0L) > 0, "seed " + seed);
        }
    }

    private static Config wifi(long seed) {
        Config c = line(seed, new double[] {20, 4, 0.005D});
        c.down.tcp = c.up.tcp = false;
        c.down.burstsPerSecond = c.up.burstsPerSecond = 1.0D / 8.0D;
        c.down.burstMinMs = c.up.burstMinMs = 60;
        c.down.burstMaxMs = c.up.burstMaxMs = 300;
        c.socket = new SimSocket();
        return c;
    }

    private static Config line(long seed, double[] line) {
        Config c = new Config();
        c.seed = seed;
        c.down.baseMs = c.up.baseMs = line[0];
        c.down.jitterMs = c.up.jitterMs = line[1];
        c.down.loss = c.up.loss = line[2];
        c.down.tcp = c.up.tcp = true;
        return c;
    }

    static int confirmed(long seed, double[] line, Cheat cheat, long cheatMs) {
        return confirmed(line(seed, line), cheat, cheatMs);
    }

    /** Five minutes with a fight every half minute or so; confirmed FakeLagA. */
    private static int confirmed(Config c, Cheat cheat, long cheatMs) {
        c.durationMs = 300_000L;
        c.fps = 144;
        c.movingTarget = true;
        c.cheat = cheat;
        c.cheatMs = cheatMs;
        c.fights = fights(c.seed);
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
        int[] confirmed = {0};
        player.addListeners(new LagChecks(CheckConfig::defaults, v -> {
            if (v.check == CheckType.FAKELAG_A && v.confirmed) {
                confirmed[0]++;
            }
        }));
        new NetworkSimulation(c, player).run();
        return confirmed[0];
    }

    private static long[][] fights(long seed) {
        Random random = new Random(seed);
        List<long[]> fights = new ArrayList<>();
        for (long t = 15_000; t < 260_000; ) {
            long end = t + 8_000 + random.nextInt(25_000);
            fights.add(new long[] {t, end});
            t = end + 5_000 + random.nextInt(30_000);
        }
        return fights.toArray(new long[0][]);
    }
}
