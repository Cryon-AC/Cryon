package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Clicker;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BacktrackA on lines that hold or delay packets by themselves, and in a fight without a pause (#604). */
class InboundHoldsTest {

    /** One fight of eight minutes without a pause, after {@code calmMs} without one. */
    private static Config oneLongFight(int ping, int calmMs) {
        Config c = LagNetworkSimulationTest.longFight(1, ping);
        c.durationMs = calmMs + 480_000;
        c.fights = new long[][]{{calmMs, calmMs + 480_000}};
        return c;
    }

    /** The stream was there before the fight, which does not forget it. */
    @Test
    void aStreamKnownFromBeforeALongFightIsNoBacktrack() {
        for (int ping : new int[]{20, 60}) {
            for (int depth : new int[]{80, 150}) {
                for (int calmMs : new int[]{15_000, 60_000}) {
                    Config c = oneLongFight(ping, calmMs);
                    c.down.shareDepthMs = depth;
                    c.down.shareRampMs = 25;
                    c.down.shareEveryMs = 2_000;
                    c.down.shareOnMs = 700;
                    assertNull(LagNetworkSimulationTest.run(c).get(CheckType.BACKTRACK_A),
                            depth + " ms at " + ping + " ms after " + calmMs);
                }
            }
        }
    }

    /** The same holds from a cheat, which the rest before the fight did not have. */
    @Test
    void equalHoldsInALongFightAreCaught() {
        for (int ping : new int[]{20, 60}) {
            for (int hold : new int[]{70, 100, 150, 230}) {
                Config c = oneLongFight(ping, 90_000);
                c.cheat = Cheat.PULSE_BACKTRACK;
                c.cheatMs = hold;
                c.pulseEveryMs = 3_000;
                Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                LagNetworkSimulationTest.run(c, confirmed);
                assertTrue(confirmed.containsKey(CheckType.BACKTRACK_A), hold + " ms at " + ping + " ms");
            }
        }
    }

    /** A route that gets up to 50 ms longer lifts the answers to where jitter alone looks like holds (failed before). */
    @Test
    void aRouteThatDriftsIsNoBacktrack() {
        // Round trip, jitter, drift, fps, seeds.
        for (int[] line : new int[][]{{52, 4, 48, 41, 13, 22, 42}, {32, 6, 50, 40, 8, 17, 25}, {32, 8, 45, 50, 5, 30, 32}}) {
            for (int k = 4; k < line.length; k++) {
                Config c = new Config();
                c.seed = line[k];
                LagNetworkSimulationTest.longFights(c);
                c.clicker = Clicker.HUMAN;
                c.down.baseMs = c.up.baseMs = line[0] / 2;
                c.down.jitterMs = c.up.jitterMs = line[1];
                c.down.driftMs = line[2];
                c.fps = line[3];
                assertNull(LagNetworkSimulationTest.run(c).get(CheckType.BACKTRACK_A), line[0] + " ms, seed " + line[k]);
            }
        }
    }
}
