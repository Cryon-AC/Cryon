package com.rajozost.anticheat.core.check.crystalaura;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.BaitWindows;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.CrystalBaitSimulation;
import com.rajozost.anticheat.core.sim.CrystalBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

class CrystalBaitChecksTest {

    private static final double[] ONE_WAY = {5D, 25D, 75D, 150D};
    /** Ticks in a second. */
    private static final int SECOND = 20;

    /** One fight against the check. */
    private static final class Fight implements BaitWindows.Table {
        final PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        final CrystalBaitSimulation sim;
        final CrystalBaitChecks check;
        int flags;
        int confirmed;
        int putBack;
        double most;

        Fight(int seed, Consumer<CrystalBaitSimulation.Config> tweak) {
            CrystalBaitSimulation.Config c = new CrystalBaitSimulation.Config();
            c.seed = seed;
            c.oneWay = ONE_WAY[seed % 4];
            c.jitter = seed % 3 * 3D;
            tweak.accept(c);
            check = new CrystalBaitChecks(CheckConfig::defaults, v -> {
                flags++;
                confirmed += v.confirmed ? 1 : 0;
            });
            player.addListeners(check);
            player.addTickListener((p, n) -> most = Math.max(most, check.evidence()));
            sim = new CrystalBaitSimulation(c, player);
            check.setTable(this);
            sim.run();
        }

        @Override
        public boolean deal(boolean evenInHand) {
            return sim.deal(evenInHand);
        }

        @Override
        public boolean putBack(boolean evenInHand) {
            boolean done = sim.putBack(evenInHand);
            putBack += done ? 1 : 0;
            return done;
        }
    }

    private static int caught(int runs, Consumer<CrystalBaitSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < runs; seed++) {
            caught += new Fight(seed, tweak).confirmed > 0 ? 1 : 0;
        }
        return caught;
    }

    /** Ten minutes each. */
    @Test
    void noHandIsReported() {
        for (Who who : new Who[] {Who.HAND, Who.HOLD, Who.NO_DELAY, Who.SHOWS_AT_ONCE, Who.KEEPS}) {
            for (int seed = 0; seed < 80; seed++) {
                Fight fight = new Fight(seed, c -> c.who = who);
                assertEquals(0, fight.flags, who + " " + seed);
                assertTrue(fight.check.judged() >= 2 * BaitWindows.SAMPLE, who + " " + seed + " " + fight.check.judged());
            }
        }
    }

    /** Whatever it waits: the module's own delays are drawn anew each time. */
    @Test
    void modulesThatLookAtTheItemAreCaught() {
        for (int[] delay : new int[][] {{0, 2}, {3, 6}, {5, 12}}) {
            for (Who who : new Who[] {Who.MODULE_BUTTON, Who.MODULE_KEY, Who.AURA}) {
                int caught = caught(20, c -> {
                    c.who = who;
                    c.delayMin = delay[0];
                    c.delayMax = delay[1];
                    c.manual = 0D;
                });
                assertTrue(caught >= 18, who + " " + delay[0] + "-" + delay[1] + ": " + caught);
            }
        }
    }

    @Test
    void theirPlayersMayHelpNowAndThen() {
        for (Who who : new Who[] {Who.MODULE_BUTTON, Who.MODULE_KEY}) {
            int caught = caught(20, c -> {
                c.who = who;
                c.manual = 0.1D;
            });
            assertTrue(caught >= 17, who + ": " + caught);
        }
    }

    /** The off hand's never leave the hand: a window takes longer, and one ends without a crystal when nobody uses them. */
    @Test
    void theOffHandIsJudgedAsWell() {
        for (Who who : new Who[] {Who.HAND, Who.HOLD, Who.SHOWS_AT_ONCE}) {
            for (int seed = 0; seed < 40; seed++) {
                Fight fight = new Fight(seed, c -> {
                    c.who = who;
                    c.offHand = true;
                });
                assertEquals(0, fight.flags, who + " " + seed);
                assertTrue(fight.check.judged() >= 2 * BaitWindows.SAMPLE, who + " " + seed + " " + fight.check.judged());
            }
        }
        for (Who who : new Who[] {Who.MODULE_BUTTON, Who.MODULE_KEY, Who.AURA}) {
            int caught = caught(20, c -> {
                c.who = who;
                c.offHand = true;
                c.manual = 0D;
            });
            assertTrue(caught >= 18, who + ": " + caught);
        }
    }

    /** A sample of a fight, and then the server's own crystals until the next one. */
    @Test
    void leavesAHandAloneAfterTheSample() {
        int dealt = 0;
        int runs = 40;
        for (int seed = 0; seed < runs; seed++) {
            Fight fight = new Fight(seed, c -> c.ticks = 290 * SECOND);
            assertTrue(fight.sim.dealt >= BaitWindows.SAMPLE, seed + ": " + fight.sim.dealt);
            assertTrue(fight.putBack >= 1, seed + ": left as they were");
            dealt += fight.sim.dealt;
        }
        assertTrue(dealt <= 2 * BaitWindows.SAMPLE * runs, "" + dealt);
    }

    /** The odd crystal is no fight. */
    @Test
    void nothingChangesWithoutAFight() {
        for (int seed = 0; seed < 10; seed++) {
            assertEquals(0, new Fight(seed, c -> {
                c.rhythm = 4_000D; // one crystal per visit
                c.pauses = 1D;
            }).sim.dealt, "" + seed);
        }
    }
}
