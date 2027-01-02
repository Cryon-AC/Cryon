package com.rajozost.anticheat.core.check.lag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.SimSocket;

import java.util.Arrays;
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

    /** As long as a lost packet's holds, but the kernel says that the player's machine had what the game did not answer. */
    @Test
    void theMachineTellsAShortFixedDelayFromALostPacket() {
        for (int[] pingAndHold : new int[][] {{7, 100}, {20, 80}, {20, 100}, {40, 80}, {40, 100}, {75, 100}}) {
            Config config = line(pingAndHold[0], 0.0D);
            config.cheat = Cheat.BACKTRACK_ON_HIT;
            config.cheatMs = pingAndHold[1];
            int caught = failed(config, FROM_THE_FIRST_SECOND, true);
            assertTrue(caught >= SEEDS * 9 / 10, Arrays.toString(pingAndHold) + " ms: " + caught);
        }
    }

    /** With the kernel's word the rule is not harder on a line that loses packets. */
    @Test
    void norDoesTheMachineAccuseALossyLine() {
        for (int ping : new int[] {20, 40, 75, 83}) {
            Config config = line(ping, 0.08D);
            assertEquals(0, failed(config, FROM_THE_FIRST_SECOND, true), ping + " ms");
        }
    }

    /** 30 fps in a fight, and a sender that waits for three later packets: confirmed until the kernel was asked. */
    @Test
    void whatTheMachineDidNotHaveWaitedOnTheLine() {
        Config config = line(40, 0.08D);
        config.down.oneSegment = true;
        config.down.duplicatesOnly = true;
        config.fightFps = 30;
        config.fights = RESTS_BEFORE;
        for (long seed : new long[] {107, 130}) {
            config.seed = seed;
            config.socket = new SimSocket();
            assertFalse(run(config)[1], "seed " + seed);
        }
    }

    private static Config line(int ping, double loss) {
        Config config = new Config();
        config.durationMs = 120_000;
        config.movingTarget = true;
        config.transactions = 3;
        config.down.baseMs = config.up.baseMs = Math.max(1.0D, ping / 2.0D - 2.0D);
        config.down.jitterMs = config.up.jitterMs = Math.min(4, ping / 7);
        config.down.tcp = config.up.tcp = true;
        config.down.loss = loss;
        return config;
    }

    private static int failed(Config config, long[][] fights) {
        return failed(config, fights, false);
    }

    /** How many of the sessions fail BacktrackA. {@code kernel}: the server sees what the player's machine acknowledges. */
    private static int failed(Config config, long[][] fights, boolean kernel) {
        config.fights = fights;
        int failed = 0;
        for (long seed = 1; seed <= SEEDS; seed++) {
            config.seed = seed;
            config.socket = kernel ? new SimSocket() : null;
            failed += run(config)[0] ? 1 : 0;
        }
        return failed;
    }

    /** If the session fails BacktrackA, and if it is confirmed. */
    private static boolean[] run(Config config) {
        boolean[] fails = {false, false};
        PlayerContext player = new PlayerContext(new UUID(1, 2), "a");
        player.addListeners(new LagChecks(CheckConfig::defaults, v -> {
            fails[0] |= v.check == CheckType.BACKTRACK_A;
            fails[1] |= v.check == CheckType.BACKTRACK_A && v.confirmed;
        }));
        new NetworkSimulation(config, player).run();
        return fails;
    }
}
