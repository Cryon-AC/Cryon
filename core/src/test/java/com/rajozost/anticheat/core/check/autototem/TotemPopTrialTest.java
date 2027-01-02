package com.rajozost.anticheat.core.check.autototem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation;
import com.rajozost.anticheat.core.sim.TotemBaitSimulation.Who;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

/** The pops staff shows a player, on four lines with three amounts of jitter. */
class TotemPopTrialTest {

    private static final double[] ONE_WAY = {5D, 25D, 75D, 150D};

    private static TotemQuestion ask(int seed, Consumer<TotemBaitSimulation.Config> tweak) {
        TotemBaitSimulation.Config config = new TotemBaitSimulation.Config();
        config.seed = seed;
        config.oneWay = ONE_WAY[seed % ONE_WAY.length];
        config.jitter = seed % 3 * 5D;
        config.ticks = 1_300;
        config.popMin = 100_000;
        config.popMax = 100_000;
        tweak.accept(config);
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "t");
        TotemPopTrial trial = new TotemPopTrial();
        player.addListeners(trial);
        TotemBaitSimulation sim = new TotemBaitSimulation(config, player);
        trial.setTable(new TotemPopTrial.Table() {
            @Override
            public boolean pop() {
                return sim.fakePop();
            }

            @Override
            public void restore() {
                sim.putBack();
            }
        });
        sim.asked = () -> true; // no look-alikes besides
        TotemQuestion[] over = new TotemQuestion[1];
        trial.ask(new TotemQuestion(TotemPopTrial.POPS, a -> over[0] = a));
        sim.run();
        assertFalse(trial.asked());
        return over[0];
    }

    /** From a slow one to the quickest there are: 180 ms, spread by 30. */
    @Test
    void noHandIsCertain() {
        for (Who who : new Who[]{Who.HAND, Who.TWICE, Who.FLICK}) {
            for (int seed = 0; seed < 600; seed++) {
                int speed = seed % 4;
                TotemQuestion asked = ask(seed, c -> {
                    c.who = who;
                    c.reaction = 180D + 40D * speed;
                    c.spread = 30D + 10D * speed;
                });
                assertTrue(asked.finished(), who + " " + seed);
                assertFalse(asked.certain(), who + " " + seed + ": " + asked.delays());
            }
        }
    }

    /** It takes the item or the pop, by the keys or by a click, at once or a tick or two later. */
    @Test
    void modulesAreCertain() {
        for (Who who : new Who[]{Who.MODULE, Who.MODULE_EMPTY, Who.MODULE_POP}) {
            for (int seed = 0; seed < 60; seed++) {
                boolean clicks = seed % 2 == 0;
                boolean answersLate = seed % 4 < 2;
                TotemQuestion asked = ask(seed, c -> {
                    c.who = who;
                    c.clicks = clicks;
                    c.delayMin = 0;
                    c.delayMax = 1;
                    c.answersLate = answersLate;
                });
                assertTrue(asked.certain(), who + " " + seed + ": " + asked.delays() + ", early " + asked.early());
            }
        }
    }

    /** One that waits as long as a hand is not called one, and staff sees its delays. */
    @Test
    void slowerModulesShowTheirDelays() {
        TotemQuestion asked = ask(1, c -> {
            c.who = Who.MODULE_POP;
            c.delayMin = 6;
            c.delayMax = 6;
        });
        assertFalse(asked.certain());
        assertEquals(TotemPopTrial.POPS, asked.answered());
        assertEquals("6, 6, 6, 6, 6", asked.delays());
    }

    @Test
    void nobodyAnswers() {
        TotemQuestion asked = ask(2, c -> {
            c.who = Who.MODULE_POP;
            c.misses = 1D;
        });
        assertTrue(asked.finished());
        assertFalse(asked.certain());
        assertEquals(0, asked.answered());
    }
}
