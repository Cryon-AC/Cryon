package com.rajozost.anticheat.core.check.autototem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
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
        final TotemBaitChecks check = new TotemBaitChecks(CheckConfig::defaults, this::flag);
        int popsUntilCaught;
        private final TotemBaitSimulation sim;

        /** The answer to staff's question. */
        TotemQuestion asked;

        Fight(TotemBaitSimulation.Config config) {
            this(config, 0);
        }

        Fight(TotemBaitSimulation.Config config, int question) {
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
            player.addListeners(check);
            sim = new TotemBaitSimulation(config, player);
            check.setTable(this);
            sim.asked = check::asking;
            if (question > 0) {
                check.ask(new TotemQuestion(question, a -> asked = a));
            }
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

        private void flag(Violation v) {
            if (v.confirmed && !caught()) {
                popsUntilCaught = sim.pops;
            }
            flags.add(v);
        }

        boolean caught() {
            return flags.stream().anyMatch(v -> v.confirmed);
        }
    }

    private static TotemBaitSimulation.Config config(int seed, Consumer<TotemBaitSimulation.Config> tweak) {
        TotemBaitSimulation.Config config = new TotemBaitSimulation.Config();
        config.seed = seed;
        config.oneWay = ONE_WAY[seed % ONE_WAY.length];
        config.jitter = seed % 3 * 3D;
        tweak.accept(config);
        return config;
    }

    /** The fights with a confirmed report. */
    private static int caught(Consumer<TotemBaitSimulation.Config> tweak) {
        int caught = 0;
        for (int seed = 0; seed < FIGHTS; seed++) {
            Fight fight = new Fight(config(seed, tweak));
            caught += fight.caught() ? 1 : 0;
        }
        return caught;
    }

    /** The pops until the confirmed report, in the middle of the fights; all of them are caught. */
    private static int pops(Consumer<TotemBaitSimulation.Config> tweak) {
        int[] pops = new int[FIGHTS];
        for (int seed = 0; seed < FIGHTS; seed++) {
            TotemBaitSimulation.Config config = config(seed, tweak);
            Fight fight = new Fight(config);
            assertTrue(fight.caught(), "fight " + seed);
            pops[seed] = fight.popsUntilCaught;
        }
        Arrays.sort(pops);
        return pops[FIGHTS / 2];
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
            c.popMin = 12;
            c.popMax = 60;
        }));
    }

    /** The best: 190 ms to the keys, one pop after another, and up to 300 ms of ping that never stays the same. */
    @Test
    void quickHandsInTheInventoryPass() {
        for (double jitter : new double[] {3D, 40D}) {
            assertEquals(0, caught(c -> {
                c.who = Who.FLICK;
                c.oneWay = 5D + c.seed % 4 * 48D;
                c.jitter = jitter;
                c.reaction = 190D;
                c.spread = 25D;
                c.popMin = 12;
                c.popMax = 40;
            }));
        }
    }

    /** A mod that warns sees the look-alike too; its player still misses some of the warnings. */
    @Test
    void handsThatAModWarnsPass() {
        for (double heeds : new double[] {0.5D, 0.7D}) {
            for (double reaction : new double[] {180D, 250D, 400D}) {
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
    void modulesFailWithinAFewPops() {
        for (int[] delay : new int[][] {{0, 0, 3}, {1, 1, 3}, {3, 3, 5}, {8, 8, 6}, {0, 2, 4}, {1, 3, 6}, {3, 6, 10},
                {2, 8, 11}, {4, 12, 12}}) {
            int pops = pops(c -> {
                c.who = Who.MODULE;
                c.delayMin = delay[0];
                c.delayMax = delay[1];
            });
            assertTrue(pops <= delay[2], delay[0] + "-" + delay[1] + ": " + pops);
        }
    }

    /** What they do at once comes before the client's answer to the packet they read. */
    @Test
    void modulesThatAnswerAfterwardsFailAsSoon() {
        for (int most : new int[] {0, 2}) {
            int pops = pops(c -> {
                c.who = Who.MODULE;
                c.delayMin = 0;
                c.delayMax = most;
                c.answersLate = true;
            });
            assertTrue(pops <= 4, most + ": " + pops);
        }
    }

    @Test
    void modulesFailWhateverElseTheyDo() {
        assertEquals(FIGHTS, caught(c -> {
            c.who = Who.MODULE;
            c.clicks = true;
        }), "by clicks");
        assertTrue(caught(c -> {
            c.who = Who.MODULE;
            c.misses = 0.1D;
        }) > FIGHTS * 9 / 10, "leaves out a tenth");
        assertEquals(FIGHTS, caught(c -> {
            c.who = Who.MODULE;
            c.popMin = 12;
            c.popMax = 100;
            c.totems = 4;
        }), "a fight of a pop every three seconds");
    }

    /** What staff hears after sixteen look-alikes: a hand leaves nearly all of them alone, a program answers. */
    @Test
    void staffCanAskAtOnce() {
        for (Who who : new Who[] {Who.HAND, Who.TWICE, Who.MODULE}) {
            int certain = 0;
            for (int seed = 0; seed < FIGHTS; seed++) {
                Fight fight = new Fight(config(seed, c -> {
                    c.who = who;
                    c.delayMin = 3;
                    c.delayMax = 3;
                }), 16);
                TotemQuestion asked = fight.asked;
                assertTrue(asked != null && asked.finished(), who + " " + seed);
                assertEquals(16, asked.dealt());
                assertTrue(who == Who.MODULE ? asked.answered() >= 15 : asked.answered() <= 5,
                        who + " " + seed + ": " + asked.delays());
                certain += asked.certain() ? 1 : 0;
            }
            assertTrue(who == Who.MODULE ? certain >= FIGHTS * 9 / 10 : certain == 0, who + ": " + certain);
        }
    }

    /** What it cannot decide it leaves alone after a while, so that the spare totems get their turn. */
    @Test
    void itDoesNotAskForever() {
        TotemBaitSimulation.Config config = config(1, c -> {
            c.who = Who.MODULE;
            c.delayMin = 8;
            c.delayMax = 20;
        });
        Fight fight = new Fight(config);
        assertTrue(fight.check.judged() >= TotemBaitChecks.MOST);
        assertTrue(fight.check.judged() <= 2 * TotemBaitChecks.MOST, "judged " + fight.check.judged());
    }

    /** Nobody has replaced the look-alike its last totem came as: the real one goes back first, and then it is asked. */
    @Test
    void staffCanAskAboutOneWithALookalikeInItsHand() {
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        TotemBaitChecks check = new TotemBaitChecks(CheckConfig::defaults, v -> { });
        player.addListeners(check);
        long[] nanos = {1_000_000_000L};
        int shown = ConnectionEvents.TOTEM_SHOWN | ConnectionEvents.TOTEM_MORE;
        int lookalike = shown | ConnectionEvents.TOTEM_LOOKALIKE;
        check.setTable(new TotemBaitChecks.Table() {
            @Override
            public boolean deal() {
                player.serverOffhandTotem(nanos[0], lookalike | ConnectionEvents.TOTEM_ASKED);
                return true;
            }

            @Override
            public void putBack() {
                player.serverOffhandTotem(nanos[0], shown);
            }
        });
        TotemQuestion[] over = new TotemQuestion[1];
        for (int tick = 0; tick < 900 && over[0] == null; tick++) {
            if (tick == 5) {
                player.serverOffhandTotem(nanos[0], lookalike);
            } else if (tick == 100) {
                check.ask(new TotemQuestion(16, a -> over[0] = a));
            }
            short id = (short) (-1 - tick);
            player.serverTransaction(nanos[0], 0, id, false);
            player.clientTransaction(nanos[0] += 25_000_000L, 0, id, true);
            player.clientFlying(nanos[0] += 25_000_000L, false, 0D, 0D, 0D, false, 0F, 0F, true);
        }
        assertTrue(over[0] != null && over[0].finished());
        assertEquals(0, over[0].answered());
    }
}
