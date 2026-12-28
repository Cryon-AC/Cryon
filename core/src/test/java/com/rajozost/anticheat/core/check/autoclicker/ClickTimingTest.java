package com.rajozost.anticheat.core.check.autoclicker;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Clicker;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Clicks whose ticks are not 50 ms apart: games that freeze or draw fewer than 20 frames a second, and stalling lines. */
class ClickTimingTest {

    private static final int SESSIONS = 6;
    /** 1.7.10, 1.8.9, 1.12.2 (sends no packet while it stands still) and 1.21.4 (tells every tick's end). */
    private static final int[] CLIENTS = {Protocols.V1_7_6, Protocols.V1_8, 340, 769};
    /** The recorded hand with the most clicks a second: 14. */
    private static final HumanClicks.Skill HAND = HumanClicks.CORPUS[0];

    /** Sessions of five minutes of fights; what the checks saw in each. */
    private static List<AutoClickerChecks> sessions(int client, Clicker clicker, Consumer<NetworkSimulation.Config> change) {
        List<AutoClickerChecks> all = new ArrayList<>();
        for (int k = 0; k < SESSIONS; k++) {
            NetworkSimulation.Config c = new NetworkSimulation.Config();
            c.seed = k * 977L + 3;
            c.durationMs = 300_000;
            c.fps = 120;
            c.v17 = client == Protocols.V1_7_6;
            c.protocol = c.v17 ? c.protocol : client;
            c.tickEnd = client == 769;
            c.stepping = client > Protocols.V1_8;
            c.clicker = clicker;
            c.humanClicks = HAND;
            c.cpsMin = 16;
            c.cpsMax = 18;
            c.clickSigma = 0.12D;
            c.pairMs = 45;
            c.dragCps = 26;
            c.fights = spans(new Random(k), 5_000, c.durationMs - 5_000, 4_000, 16_000, 1_000, 9_000);
            change.accept(c);
            PlayerContext player = new PlayerContext(new UUID(1L, k), "p");
            AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
            player.addTickListener(checks);
            new NetworkSimulation(c, player).run();
            all.add(checks);
        }
        return all;
    }

    /** [from, to) of {@code min} to {@code max} ms, with {@code gapMin} to {@code gapMax} ms between them. */
    private static long[][] spans(Random r, long from, long end, int min, int max, int gapMin, int gapMax) {
        List<long[]> all = new ArrayList<>();
        for (long t = from; t < end; ) {
            long to = Math.min(end, t + min + r.nextInt(max - min));
            all.add(new long[]{t, to});
            t = to + gapMin + r.nextInt(gapMax - gapMin);
        }
        return all.toArray(new long[0][]);
    }

    /** The game freezes for 0.3 to 2.5 s every 20 to 40 s: a chunk that loads, garbage collection. */
    private static void freezes(NetworkSimulation.Config c) {
        c.freezes = spans(new Random(c.seed), 20_000, c.durationMs, 300, 2_500, 20_000, 40_000);
    }

    private static int confirmed(List<AutoClickerChecks> sessions, CheckType rule) {
        return (int) sessions.stream().filter(s -> s.violations(rule) > 0).count();
    }

    private static int failures(List<AutoClickerChecks> sessions, CheckType rule) {
        return sessions.stream().mapToInt(s -> (int) s.failures(rule)).sum();
    }

    @Test
    void clicksOfAFreezeInOneTickAreNoRate() {
        for (int client : CLIENTS) {
            for (Clicker hand : new Clicker[]{Clicker.HUMAN, Clicker.BUTTERFLY, Clicker.DRAG}) {
                List<AutoClickerChecks> s = sessions(client, hand, ClickTimingTest::freezes);
                assertEquals(0, confirmed(s, CheckType.AUTOCLICKER_A), "A " + hand + " " + client);
                assertEquals(0, confirmed(s, CheckType.AUTOCLICKER_C), "C " + hand + " " + client);
            }
        }
    }

    @Test
    void ticksOfOneFrameMakeNoPattern() {
        for (int client : new int[]{Protocols.V1_8, 340, 769}) {
            for (int fps : new int[]{8, 10, 14}) {
                List<AutoClickerChecks> hand = sessions(client, Clicker.HUMAN, c -> c.fps = fps);
                List<AutoClickerChecks> butterfly = sessions(client, Clicker.BUTTERFLY, c -> c.fps = fps);
                for (CheckType rule : new CheckType[]{CheckType.AUTOCLICKER_B, CheckType.AUTOCLICKER_H, CheckType.AUTOCLICKER_J}) {
                    assertEquals(0, failures(hand, rule), rule + " " + client + " " + fps + " fps");
                    assertEquals(0, failures(butterfly, rule), rule + " butterfly " + client + " " + fps + " fps");
                }
            }
        }
    }

    @Test
    void clickersOnAStallingLineStillFail() {
        Consumer<NetworkSimulation.Config> line = c -> {
            c.up.burstsPerSecond = 0.5D;
            c.up.burstMaxMs = 800;
            c.up.jitterMs = 30;
        };
        for (int client : new int[]{Protocols.V1_7_6, Protocols.V1_8, 769}) {
            List<AutoClickerChecks> fast = sessions(client, Clicker.FIXED, line.andThen(c -> {
                c.cpsMin = 36;
                c.clickJitterMs = 6;
            }));
            assertEquals(SESSIONS, confirmed(fast, CheckType.AUTOCLICKER_A), "A " + client);
            assertEquals(SESSIONS, confirmed(fast, CheckType.AUTOCLICKER_C), "C " + client);
            List<AutoClickerChecks> bounded = sessions(client, Clicker.BOUNDED, line.andThen(c -> c.cpsMin = 8));
            assertTrue(confirmed(bounded, CheckType.AUTOCLICKER_H) >= SESSIONS - 1, "H " + client);
        }
    }

    @Test
    void clickerThatFreezesItsGameStillFails() {
        List<AutoClickerChecks> fast = sessions(Protocols.V1_8, Clicker.FIXED, c -> {
            freezes(c);
            c.cpsMin = 36;
            c.clickJitterMs = 6;
        });
        assertEquals(SESSIONS, confirmed(fast, CheckType.AUTOCLICKER_A));
        assertEquals(SESSIONS, confirmed(fast, CheckType.AUTOCLICKER_C));
    }
}
