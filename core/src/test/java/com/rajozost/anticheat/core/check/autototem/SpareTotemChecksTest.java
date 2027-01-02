package com.rajozost.anticheat.core.check.autototem;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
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
        /** Until the confirmed report. */
        int pops;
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
                pops = pops == 0 && v.confirmed ? popped() : pops;
            }, offhand);
            player.addListeners(offhand);
            player.addListeners(check);
            offhand.setTable(this);
            check.setTable(sim.spares);
            sim.asked = offhand::asking;
            sim.run();
        }

        private int popped() {
            return sim.pops;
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

    /** All of them are caught, in the middle of the fights within so many pops. */
    private static void fails(String what, int most, Consumer<TotemBaitSimulation.Config> tweak) {
        int[] pops = new int[FIGHTS];
        for (int seed = 0; seed < FIGHTS; seed++) {
            Fight fight = new Fight(seed, tweak);
            assertTrue(fight.confirmed > 0, what + " " + seed);
            pops[seed] = fight.pops;
        }
        Arrays.sort(pops);
        assertTrue(pops[FIGHTS / 2] <= most, what + ": " + pops[FIGHTS / 2]);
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

    /** Always the same slot of the open inventory, one pop after another, over a line that never stays the same. */
    @Test
    void quickHandsInTheInventoryPass() {
        for (double jitter : new double[] {3D, 40D}) {
            passes("jitter " + jitter, c -> {
                c.who = Who.FLICK;
                c.oneWay = 5D + c.seed % 4 * 48D;
                c.jitter = jitter;
                c.reaction = 190D;
                c.spread = 25D;
                c.popMin = 12;
                c.popMax = 40;
            });
        }
    }

    /** Whichever of them it always takes, or none of a habit. */
    @Test
    void handsPassWithAnyNumberOfTotems() {
        for (int[] spare : new int[][] {{1, 0}, {1, 1}, {1, 8}, {4, 0}, {4, 20}}) {
            passes(spare[0] + " and " + spare[1], c -> {
                c.totems = spare[0];
                c.bag = spare[1];
                c.reaction = 200D;
            });
        }
    }

    /**
     * A counter that shows none makes some players wait; they still bring one as soon as ever at half of the pops. It only
     * can with a single spare totem: of several, one is always real.
     */
    @Test
    void handsThatBelieveACounterPass() {
        for (double doubts : new double[] {0.1D, 0.3D, 0.5D}) {
            passes("doubts " + doubts, c -> {
                c.doubts = doubts;
                c.totems = 1;
                c.bag = 0;
            });
        }
        passes("several", c -> c.doubts = 1D);
    }

    /** Those {@link TotemBaitChecks} never sees: they do not look at what the off hand holds. */
    @Test
    void modulesFailWhateverWakesThem() {
        for (Who who : new Who[] {Who.MODULE_POP, Who.MODULE_EMPTY}) {
            for (int[] delay : new int[][] {{0, 0}, {1, 3}, {3, 6}, {4, 12}, {8, 20}}) {
                fails(who + " " + delay[0] + "-" + delay[1], 19, c -> {
                    c.who = who;
                    c.delayMin = delay[0];
                    c.delayMax = delay[1];
                });
            }
        }
        fails("from the main inventory too", 16, c -> {
            c.who = Who.MODULE_EMPTY;
            c.digs = true;
        });
        fails("before its client's answer", 19, c -> {
            c.who = Who.MODULE_POP;
            c.delayMin = 0;
            c.delayMax = 1;
            c.answersLate = true;
        });
        fails("by clicks", 19, c -> {
            c.who = Who.MODULE_EMPTY;
            c.clicks = true;
        });
        fails("a single spare one", 50, c -> {
            c.who = Who.MODULE_POP;
            c.totems = 1;
            c.bag = 0;
        });
    }

    @Test
    void everyWayIsDrawnAsOften() {
        long slots = 1L << 2 | 1L << 8 | 1L << 9 | 1L << 20 | 1L << 35;
        int[] drawn = new int[36];
        for (int i = 0; i < 9_000; i++) {
            drawn[SpareTotemChecks.draw(slots, (i + 0.5D) / 9_000D)]++;
        }
        assertEquals(3_000, drawn[2]);
        assertEquals(3_000, drawn[8]);
        assertEquals(1_000, drawn[9]);
        assertEquals(1_000, drawn[20]);
        assertEquals(1_000, drawn[35]);
        assertEquals(4, SpareTotemChecks.draw(1L << 4, 0.4D));
        assertEquals(SpareTotemChecks.NONE, SpareTotemChecks.draw(1L << 4, 0.6D));
        assertEquals(30, SpareTotemChecks.draw(1L << 30, 0.4D));
        assertEquals(SpareTotemChecks.NONE, SpareTotemChecks.draw(1L << 30, 0.6D));
        assertEquals(0, SpareTotemChecks.draw(3L, 0.49D));
        assertEquals(1, SpareTotemChecks.draw(3L, 0.999D));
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

    /** What reads the off hand is still AutoTotemB's, though most of its spare totems are look-alikes at times. */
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
