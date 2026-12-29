package com.rajozost.anticheat.core.check.autototem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

/** AutoTotemB on ten-minute fights of {@link TotemBaitSimulation}, on four lines with three amounts of jitter. */
class TotemBaitChecksTest {

    private static final double[] ONE_WAY = {5D, 25D, 75D, 150D};
    private static final int FIGHTS = 40;

    /** One fight, and what the check said. */
    private static final class Fight implements TotemBaitChecks.Table {
        final List<Violation> flags = new ArrayList<>();
        final TotemBaitChecks check = new TotemBaitChecks(CheckConfig::defaults, flags::add);
        private final TotemBaitSimulation sim;

        Fight(TotemBaitSimulation.Config config) {
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            player.addListeners(check);
            sim = new TotemBaitSimulation(config, player);
            check.setTable(this);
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

        boolean caught() {
            return flags.stream().anyMatch(v -> v.confirmed);
        }
    }

    /** The fights with a confirmed report. */
    private static int caught(Consumer<TotemBaitSimulation.Config> tweak) {
        int caught = 0;
        long judged = 0L;
        for (int seed = 0; seed < FIGHTS; seed++) {
            TotemBaitSimulation.Config config = new TotemBaitSimulation.Config();
            config.seed = seed;
            config.oneWay = ONE_WAY[seed % ONE_WAY.length];
            config.jitter = seed % 3 * 3D;
            tweak.accept(config);
            Fight fight = new Fight(config);
            caught += fight.caught() ? 1 : 0;
            judged += fight.check.judged();
        }
        assertTrue(judged > FIGHTS, "judged " + judged);
        return caught;
    }

    @Test
    void handsPass() {
        assertEquals(0, caught(c -> c.who = Who.HAND));
        assertEquals(0, caught(c -> c.who = Who.TWICE));
        assertEquals(0, caught(c -> c.who = Who.MASH));
        assertEquals(0, caught(c -> {
            c.who = Who.TWICE;
            c.twice = 1D;
            c.totems = 4;
        }));
    }

    /** A mod that warns sees the look-alike too; its player still misses some of the warnings. */
    @Test
    void handsThatAModWarnsPass() {
        for (double heeds : new double[] {0.5D, 0.7D}) {
            for (double reaction : new double[] {250D, 400D}) {
                assertEquals(0, caught(c -> {
                    c.who = Who.WARNED;
                    c.heeds = heeds;
                    c.reaction = reaction;
                    c.totems = 3;
                }), heeds + " " + reaction);
            }
        }
    }

    @Test
    void modulesFailHoweverTheyWait() {
        for (int[] delay : new int[][] {{0, 0, 2}, {1, 3, 3}, {2, 8, 3}, {4, 12, 2}}) {
            assertEquals(FIGHTS, caught(c -> {
                c.who = Who.MODULE;
                c.delayMin = delay[0];
                c.delayMax = delay[1];
                c.totems = delay[2];
            }), delay[0] + "-" + delay[1] + " " + delay[2]);
        }
        assertEquals(FIGHTS, caught(c -> {
            c.who = Who.MODULE;
            c.clicks = true;
        }), "by clicks");
        assertTrue(caught(c -> {
            c.who = Who.MODULE;
            c.misses = 0.1D;
        }) > FIGHTS * 9 / 10, "leaves out a tenth");
    }
}
