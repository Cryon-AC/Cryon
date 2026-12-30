package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Clicker;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNotNull;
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

    /**
     * The live test's 60 ms line, in short exchanges of blows: it happened to lose next to nothing in the seconds before
     * them and a lot in them. Each of these seeds was confirmed before.
     */
    @Test
    void aLineThatLostNothingBeforeTheFightIsNoBacktrack() {
        for (long seed : new long[]{2_811_246L, 18_102_835L, 7_277_562L}) {
            Config c = new Config();
            c.seed = seed;
            c.fps = 144;
            c.down.baseMs = c.up.baseMs = 27.5D;
            c.down.jitterMs = c.up.jitterMs = 5;
            c.down.tcp = c.up.tcp = true;
            c.transactions = seed == 7_277_562L ? 1 : 2;
            c.down.loss = c.up.loss = seed == 7_277_562L ? 0.01D : 0.005D;
            c.durationMs = 140_000;
            c.fights = new long[23][];
            for (int k = 0; k < c.fights.length; k++) {
                c.fights[k] = new long[]{14_000 + 5_500L * k, 15_500 + 5_500L * k};
            }
            Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
            LagNetworkSimulationTest.run(c, confirmed);
            assertNull(confirmed.get(CheckType.BACKTRACK_A), "seed " + seed);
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

    /**
     * A computer whose ticks take 25 to 43 ms in a fight runs two to ten of them in a frame, and the answers wait for all.
     */
    @Test
    void ticksThatFillTheFramesAreNoBacktrack() {
        noBacktrack(false, new int[][]{{25, 33}, {30, 50}, {35, 17}, {35, 50}, {39, 11}, {40, 33}, {43, 17}});
    }

    /** One that needs longer than a tick has runs ten in every frame, and only the first of them turns the view. */
    @Test
    void ticksThatNeedMoreTimeThanTheyHaveAreNoBacktrack() {
        noBacktrack(true, new int[][]{{50, 33}, {54, 50}, {58, 33}, {63, 33}, {68, 33}, {75, 11}, {85, 33}});
    }

    /** About as much as a tick has: they come 50 ms apart, as on a quick computer, and a view at rest shows no frames. */
    @Test
    void ticksThatNeedAllTheTimeTheyHaveAreNoBacktrack() {
        noBacktrack(false, new int[][]{{46, 17}, {47, 33}, {48, 10}, {49, 50}, {50, 25}, {51, 33}, {53, 17}, {56, 33}});
    }

    /** Held on a quick computer, each tick still runs when it is due, whatever the cheat hides. */
    @Test
    void aStillViewAndQuickKeepAlivesDoNotHideBacktrack() {
        for (Cheat cheat : new Cheat[]{Cheat.SMART_BACKTRACK, Cheat.PULSE_BACKTRACK}) {
            for (int fps : new int[]{60, 144}) {
                for (int hold : new int[]{110, 170, 230}) {
                    Config c = LagNetworkSimulationTest.longFight(2, 40);
                    c.fps = fps;
                    c.cheat = cheat;
                    c.cheatMs = c.cheatMinMs = c.pulseEveryMs = hold;
                    c.pulseOpenMs = 10;
                    c.movingTarget = true;
                    c.turnsAfterAnswers = true;
                    c.passKeepAlives = true;
                    Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                    LagNetworkSimulationTest.run(c, confirmed);
                    assertNotNull(confirmed.get(CheckType.BACKTRACK_A), cheat + " " + hold + " ms at " + fps + " fps");
                }
            }
        }
    }

    private static void noBacktrack(boolean turns, int[][] computers) {
        for (int[] slow : computers) {
            for (int ping : new int[]{20, 70}) {
                for (double share : new double[]{0.0D, 0.3D}) {
                    for (boolean v17 : new boolean[]{false, true}) {
                        String where = slow[0] + " ms a tick, " + slow[1] + " to draw, " + ping + " ms, 1.7: " + v17;
                        Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                        Config c = slowTicks(slow, ping, share, v17);
                        c.movingTarget = turns;
                        LagNetworkSimulationTest.run(c, confirmed);
                        assertNull(confirmed.get(CheckType.BACKTRACK_A), where);
                        assertNull(confirmed.get(CheckType.BACKTRACK_B), where);
                    }
                }
            }
        }
    }

    private static Config slowTicks(int[] slow, int ping, double share, boolean v17) {
        Config c = LagNetworkSimulationTest.longFight(2, ping);
        c.v17 = v17;
        c.tickCostMs = slow[0];
        c.tickSendShare = share;
        c.drawsAfterTicks = true;
        c.fps = 1_000.0D / slow[1];
        return c;
    }
}
