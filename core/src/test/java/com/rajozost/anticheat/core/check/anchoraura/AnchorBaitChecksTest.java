package com.rajozost.anticheat.core.check.anchoraura;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.AnchorBaitSimulation;
import com.rajozost.anticheat.core.sim.AnchorBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

class AnchorBaitChecksTest {

    private static final double[] ONE_WAY = {5D, 30D, 75D, 150D};

    /** One fight against the check. */
    private static final class Fight {
        final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        final AnchorBaitSimulation sim;
        final AnchorBaitChecks check;
        int flags;
        int confirmed;

        Fight(int seed, Consumer<AnchorBaitSimulation.Config> tweak) {
            AnchorBaitSimulation.Config c = new AnchorBaitSimulation.Config();
            c.seed = seed;
            c.oneWay = ONE_WAY[seed % 4];
            c.jitter = seed % 3 * 0.1D * c.oneWay;
            tweak.accept(c);
            sim = new AnchorBaitSimulation(c, player);
            check = new AnchorBaitChecks(CheckConfig::defaults, v -> {
                flags++;
                confirmed += v.confirmed ? 1 : 0;
            });
            player.addListeners(check);
            check.setTable(sim);
            sim.run();
        }
    }

    private static int caught(int runs, Who who, double help, int... delay) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            caught += new Fight(seed, c -> {
                c.who = who;
                c.help = help;
                c.delayMin = delay[0];
                c.delayMax = delay[1];
            }).confirmed > 0 ? 1 : 0;
        }
        return caught;
    }

    /** Ten minutes each; fast and slow hands, careless ones, those that never miss a charge or wait for the light. */
    @Test
    void noHandIsReported() {
        for (double rhythm : new double[] {70D, 260D, 650D}) {
            for (double careless : new double[] {0D, 0.05D, 0.4D}) {
                for (int seed = 0; seed < 40; seed++) {
                    int at = seed;
                    Fight fight = new Fight(seed, c -> {
                        c.rhythm = rhythm;
                        c.spread = rhythm / 4D;
                        c.forgets = careless;
                        c.twice = careless;
                        c.watches = at % 8 >= 4;
                    });
                    String what = rhythm + " " + careless + " " + seed;
                    assertEquals(0, fight.flags, what);
                    assertTrue(fight.check.judged() >= BaitWindows.SAMPLE, what + " " + fight.check.judged());
                }
            }
        }
    }

    /** Whatever it waits: its delays are drawn anew each time. */
    @Test
    void modulesThatLookAtTheItemAreCaught() {
        for (int[] delay : new int[][] {{0, 0}, {2, 5}, {4, 9}, {0, 12}, {10, 20}}) {
            assertTrue(caught(20, Who.MACRO, 0D, delay) >= 19, "macro " + delay[0]);
            assertTrue(caught(20, Who.AURA, 0D, delay) >= 18, "aura " + delay[0]);
        }
    }

    /** A player who charges by hand what the module leaves comes later than it. */
    @Test
    void helpFromTheHandDoesNotHideThem() {
        for (double help : new double[] {0.3D, 0.6D, 0.9D}) {
            assertEquals(20, caught(20, Who.MACRO, help, 0, 2), "macro " + help);
            assertEquals(20, caught(20, Who.AURA, help, 2, 5), "aura " + help);
            assertTrue(caught(20, Who.MACRO, help, 4, 9) >= 14, "slow macro " + help);
        }
    }

    /** Only a sample of a hand's fight is asked about, half of it with look-alikes, and never what the hand holds. */
    @Test
    void aHandIsSoonLeftAlone() {
        int dealt = 0;
        int fakes = 0;
        for (int seed = 0; seed < 40; seed++) {
            Fight fight = new Fight(seed, c -> { });
            dealt += fight.sim.dealt;
            fakes += fight.sim.fakes;
            assertTrue(fight.sim.inHand <= 2, seed + ": " + fight.sim.inHand);
        }
        assertTrue(dealt <= 4 * BaitWindows.SAMPLE * 40, "" + dealt);
        assertEquals(0.5D, fakes / (double) dealt, 0.1D);
    }
}
