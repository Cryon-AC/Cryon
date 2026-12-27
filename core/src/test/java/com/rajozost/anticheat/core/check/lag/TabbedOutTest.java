package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.lag.lift.FightLiftChecks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Honest players on poor lines who leave the window between their fights: a frame cap in the background makes the game
 * slow exactly while they are calm, and a check that compares the two must not take that for lag in the fights.
 */
class TabbedOutTest {

    private static final int[] BACKGROUND_FPS = {5, 10, 20, 30};

    /** A session of 12 minutes, tabbed out from half a second after each fight until half a second before the next. */
    private static NetworkSimulation.Config session(long seed, int fps, Consumer<NetworkSimulation.Config> line) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.durationMs = 720_000;
        c.movingTarget = true;
        c.postTransaction = true;
        c.down.baseMs = c.up.baseMs = 10;
        line.accept(c);
        Random random = new Random(seed);
        List<long[]> fights = new ArrayList<>();
        List<long[]> away = new ArrayList<>();
        long at = 15_000;
        while (at < c.durationMs - 60_000) {
            long end = at + 4_000 + random.nextInt(20_000);
            fights.add(new long[]{at, end});
            at = end + 6_000 + random.nextInt(24_000);
            away.add(new long[]{end + 500, at - 500});
        }
        c.fights = fights.toArray(new long[0][]);
        c.fps = 144;
        c.slowFrames = away.toArray(new long[0][]);
        c.slowFrameMs = 1_000 / fps;
        c.slowSteady = true;
        return c;
    }

    private static void passes(String name, Consumer<NetworkSimulation.Config> line) {
        for (int fps : BACKGROUND_FPS) {
            for (long seed = 1; seed <= 4; seed++) {
                List<String> flags = new ArrayList<>();
                ViolationSink sink = v -> {
                    if (v.confirmed) {
                        flags.add(v.check.id() + ": " + v.detail);
                    }
                };
                PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
                player.addListeners(new LagChecks(CheckConfig::defaults, sink));
                player.addListeners(new BacktrackWaitChecks(CheckConfig::defaults, sink));
                player.addListeners(new FightLiftChecks(CheckConfig::defaults, sink));
                new NetworkSimulation(session(seed, fps, line), player).run();
                assertEquals(new ArrayList<String>(), flags, name + ", " + fps + " fps, seed " + seed);
            }
        }
    }

    @Test
    void aLineThatLosesPackets() {
        passes("3 % loss", c -> {
            c.down.loss = c.up.loss = 0.03D;
            c.down.tcp = c.up.tcp = true;
            c.down.jitterMs = c.up.jitterMs = 8;
        });
    }

    @Test
    void aStreamOnTheSameLine() {
        passes("stream", c -> {
            c.down.shareDepthMs = 120;
            c.down.jitterMs = c.up.jitterMs = 5;
        });
    }

    /** Slow frames in all the calm play around the fights do not hide a Backtrack in them. */
    @Test
    void aBacktrackIsCaught() {
        for (int fps : BACKGROUND_FPS) {
            for (long seed = 1; seed <= 4; seed++) {
                int[] flags = new int[1];
                PlayerContext player = new PlayerContext(new UUID(1, 2), "bravo");
                player.addListeners(new FightLiftChecks(CheckConfig::defaults, v -> flags[0]++));
                new NetworkSimulation(session(seed, fps, c -> {
                    c.cheat = NetworkSimulation.Cheat.BACKTRACK;
                    c.cheatMs = 20;
                }), player).run();
                assertTrue(flags[0] > 0, fps + " fps, seed " + seed);
            }
        }
    }
}
