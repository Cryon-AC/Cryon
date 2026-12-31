package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AutoTotemC on twenty-minute fights of {@link TotemBaitSimulation}, with AutoTotemB beside it as in the plugin. */
class SpareTotemChecksTest {

    private static final double[] ONE_WAY = {5D, 25D, 75D, 150D};
    private static final int FIGHTS = 20;

    private static final class Fight implements TotemBaitChecks.Table {
        final TotemBaitSimulation sim;
        final SpareTotemChecks check;
        int flags;
        int confirmed;
        int byTheOther;

        Fight(int seed, Consumer<TotemBaitSimulation.Config> tweak) {
            TotemBaitSimulation.Config c = new TotemBaitSimulation.Config();
            c.seed = seed;
            c.ticks = 24_000;
            c.totems = 3;
            c.oneWay = ONE_WAY[seed % ONE_WAY.length];
            c.jitter = seed % 3 * 3D;
            tweak.accept(c);
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            sim = new TotemBaitSimulation(c, player);
            TotemBaitChecks offhand = new TotemBaitChecks(CheckConfig::defaults, v -> byTheOther += v.confirmed ? 1 : 0);
            check = new SpareTotemChecks(CheckConfig::defaults, v -> {
                flags++;
                confirmed += v.confirmed ? 1 : 0;
            }, offhand);
            player.addListeners(offhand);
            player.addListeners(check);
            offhand.setTable(this);
            check.setTable(sim.spares);
            sim.run();
        }

        @Override
        public boolean deal() {
            return sim.deal();
        }

        @Override
        public void putBack() {
            sim.putBack();
        }
    }

    private static void passes(String what, Consumer<TotemBaitSimulation.Config> tweak) {
        for (int seed = 0; seed < FIGHTS; seed++) {
            Fight fight = new Fight(seed, tweak);
            assertEquals(0, fight.flags, what + " " + seed);
            assertTrue(fight.check.judged() >= BaitWindows.SAMPLE, what + " " + seed + ": " + fight.check.judged());
        }
    }

    private static int caught(Consumer<TotemBaitSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < FIGHTS; seed++) {
            caught += new Fight(seed, tweak).confirmed > 0 ? 1 : 0;
        }
        return caught;
    }

    @Test
    void handsPass() {
        for (Who who : new Who[] {Who.HAND, Who.TWICE, Who.MASH}) {
            for (double reaction : new double[] {170D, 260D, 450D}) {
                passes(who + " " + reaction, c -> {
                    c.who = who;
                    c.reaction = reaction;
                });
            }
        }
    }

    /** A counter that shows no totems makes some players wait; they still bring one as soon as ever at half of the pops. */
    @Test
    void handsThatBelieveACounterPass() {
        for (double doubts : new double[] {0.1D, 0.3D, 0.5D}) {
            passes("doubts " + doubts, c -> c.doubts = doubts);
        }
    }

    /** Those {@link TotemBaitChecks} never sees: they do not look at what the off hand holds. */
    @Test
    void modulesFailWhateverWakesThem() {
        for (Who who : new Who[] {Who.MODULE_POP, Who.MODULE_EMPTY}) {
            for (int[] delay : new int[][] {{0, 0}, {1, 3}, {3, 6}, {4, 12}, {8, 20}}) {
                assertEquals(FIGHTS, caught(c -> {
                    c.who = who;
                    c.delayMin = delay[0];
                    c.delayMax = delay[1];
                }), who + " " + delay[0] + "-" + delay[1]);
            }
        }
        assertEquals(FIGHTS, caught(c -> {
            c.who = Who.MODULE_EMPTY;
            c.clicks = true;
        }), "by clicks");
    }

    /** ... and when the player brings one by hand after each pop the module lets go by. */
    @Test
    void helpFromTheHandDoesNotHideThem() {
        for (int[] delay : new int[][] {{0, 0}, {1, 3}, {3, 6}}) {
            assertTrue(caught(c -> {
                c.who = Who.MODULE_POP;
                c.delayMin = delay[0];
                c.delayMax = delay[1];
                c.help = 1D;
            }) >= FIGHTS - 1, delay[0] + "-" + delay[1]);
        }
    }

    /** What reads the off hand is still AutoTotemB's, though its spare totems are look-alikes half of the time. */
    @Test
    void theOtherBaitStillWorks() {
        for (int seed = 0; seed < FIGHTS; seed++) {
            Fight fight = new Fight(seed, c -> {
                c.who = Who.MODULE;
                c.help = 1D;
            });
            assertTrue(fight.byTheOther > 0, "" + seed);
        }
    }
}
