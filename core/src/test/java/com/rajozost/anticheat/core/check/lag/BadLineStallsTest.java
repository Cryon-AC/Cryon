package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;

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

    /** Five minutes with a fight every half minute or so; confirmed FakeLagA. */
    static int confirmed(long seed, double[] line, Cheat cheat, long cheatMs) {
        Config c = new Config();
        c.seed = seed;
        c.durationMs = 300_000L;
        c.fps = 144;
        c.down.baseMs = c.up.baseMs = line[0];
        c.down.jitterMs = c.up.jitterMs = line[1];
        c.down.loss = c.up.loss = line[2];
        c.down.tcp = c.up.tcp = true;
        c.movingTarget = true;
        c.cheat = cheat;
        c.cheatMs = cheatMs;
        Random random = new Random(seed);
        List<long[]> fights = new ArrayList<>();
        for (long t = 15_000; t < 260_000; ) {
            long end = t + 8_000 + random.nextInt(25_000);
            fights.add(new long[] {t, end});
            t = end + 5_000 + random.nextInt(30_000);
        }
        c.fights = fights.toArray(new long[0][]);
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
}
