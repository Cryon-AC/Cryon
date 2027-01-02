package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * BacktrackA's equal holds where hardly any rest is known: a fight from the first second, or a ping so close to the limit
 * the rule judges at that the rest was not judged. Many lost packets are then no cheat's fixed delay.
 */
class LossWithoutRestTest {

    private static final int SEEDS = 40;
    private static final long[][] FROM_THE_FIRST_SECOND = {{1_000, 61_000}, {66_000, 120_000}};
    private static final long[][] RESTS_BEFORE = {{20_000, 120_000}};

    /** Until 2027-01-01 about a tenth of these sessions failed, and many were confirmed. */
    @Test
    void manyLostPacketsInAFightFromTheFirstSecondAreNoHolds() {
        assertEquals(0, failed(line(75, 0.05D), FROM_THE_FIRST_SECOND));
        assertEquals(0, failed(line(75, 0.08D), FROM_THE_FIRST_SECOND));
    }

    /** The round trip is at the limit, so the rest before the fight is hardly judged. */
    @Test
    void norDoesAPingAtTheLimitHideTheRest() {
        assertEquals(0, failed(line(83, 0.05D), RESTS_BEFORE));
        assertEquals(0, failed(line(83, 0.08D), RESTS_BEFORE));
    }

    /** Each tick is one packet and the sender wants three later ones: a lost one waits for the timeout of 200 ms. */
    @Test
    void norAreTimeouts() {
        Config config = line(60, 0.03D);
        config.down.oneSegment = true;
        config.down.duplicatesOnly = true;
        assertEquals(0, failed(config, FROM_THE_FIRST_SECOND));
        assertEquals(0, failed(config, RESTS_BEFORE));
    }

    @Test
    void aFixedDelayInAFightFromTheFirstSecondIsCaught() {
        for (int ping : new int[] {40, 75}) {
            Config config = line(ping, 0.0D);
            config.cheat = Cheat.BACKTRACK_ON_HIT;
            config.cheatMs = 150;
            int caught = failed(config, FROM_THE_FIRST_SECOND);
            assertTrue(caught >= SEEDS * 9 / 10, ping + " ms: " + caught);
        }
    }

    private static Config line(int ping, double loss) {
        Config config = new Config();
        config.durationMs = 120_000;
        config.movingTarget = true;
        config.transactions = 3;
        config.down.baseMs = config.up.baseMs = ping / 2.0D - 2.0D;
        config.down.jitterMs = config.up.jitterMs = 4;
        config.down.tcp = config.up.tcp = true;
        config.down.loss = loss;
        return config;
    }

    /** How many of the sessions fail BacktrackA. */
    private static int failed(Config config, long[][] fights) {
        config.fights = fights;
        int failed = 0;
        for (long seed = 1; seed <= SEEDS; seed++) {
            config.seed = seed;
            boolean[] fails = {false};
            PlayerContext player = new PlayerContext(new UUID(1, 2), "a");
            player.addListeners(new LagChecks(CheckConfig::defaults, v -> fails[0] |= v.check == CheckType.BACKTRACK_A));
            new NetworkSimulation(config, player).run();
            failed += fails[0] ? 1 : 0;
        }
        return failed;
    }
}
