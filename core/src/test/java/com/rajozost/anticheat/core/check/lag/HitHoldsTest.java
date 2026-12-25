package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;

/** BacktrackC on legit lines that hold packets by themselves; the cheat's holds are in {@link LagChecksTest}. */
class HitHoldsTest {

    /** Five minutes with seven fights at 36 ms, where a packet sent again comes a little more than 40 ms late. */
    private static Config lossy(long seed, double loss) {
        Config c = new Config();
        c.seed = seed;
        c.durationMs = 300_000;
        c.fights = new long[][]{{30_000, 50_000}, {65_000, 90_000}, {105_000, 125_000}, {145_000, 170_000},
                {185_000, 205_000}, {225_000, 250_000}, {265_000, 290_000}};
        c.down.baseMs = c.up.baseMs = 18;
        c.down.jitterMs = c.up.jitterMs = 2;
        c.down.tcp = c.up.tcp = true;
        c.down.loss = c.up.loss = loss;
        c.fps = 140;
        c.movingTarget = true;
        c.postTransaction = true;
        return c;
    }

    /** A fast clicker has a hit near both ends of many losses (seeds that failed before it knew the player's clicks). */
    @Test
    void lostPacketsBetweenHitsAreNoBacktrack() {
        for (int seed : new int[]{1, 2, 22, 27, 37}) {
            assertNull(LagNetworkSimulationTest.run(lossy(seed, 0.003D)).get(CheckType.BACKTRACK_C), "seed " + seed);
        }
        assertNull(LagNetworkSimulationTest.run(lossy(28, 0.01D)).get(CheckType.BACKTRACK_C));
    }

    /** The same on a route whose way to the client gets up to 60 ms longer and shorter again. */
    @Test
    void lostPacketsOnADriftingRouteAreNoBacktrack() {
        for (int seed : new int[]{1, 2, 19, 40}) {
            Config c = lossy(seed, 0.005D);
            c.down.driftMs = 60;
            assertNull(LagNetworkSimulationTest.run(c).get(CheckType.BACKTRACK_C), "seed " + seed);
        }
    }
}
