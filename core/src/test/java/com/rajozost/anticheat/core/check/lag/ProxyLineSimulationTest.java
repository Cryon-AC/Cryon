package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lag checks behind a proxy that ends the player's TCP connection (TCPShield, HAProxy): what the detour adds to the
 * ping is no excuse for a hold, and what a lost packet costs is only the player's own part of the route.
 */
class ProxyLineSimulationTest {

    /** {@code own}: the player's round trip to the proxy, {@code proxy}: from there to the server (ms). */
    private static Config line(int own, int proxy, long seed) {
        Config c = new Config();
        c.seed = seed;
        c.durationMs = 120_000;
        c.fights = new long[][]{{15_000, 120_000}};
        c.fps = 144;
        c.transactions = 3;
        c.movingTarget = true;
        c.down.baseMs = c.up.baseMs = own / 2.0D;
        c.down.jitterMs = c.up.jitterMs = 3;
        c.down.tcp = c.up.tcp = true;
        c.down.oneSegment = c.up.oneSegment = true;
        c.proxyMs = proxy / 2.0D;
        return c;
    }

    /** The rules confirmed in each of {@code runs}. */
    private static List<Map<CheckType, Integer>> confirmed(List<Config> runs) {
        List<Map<CheckType, Integer>> all = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            all.add(new EnumMap<>(CheckType.class));
        }
        IntStream.range(0, runs.size()).parallel().forEach(i -> LagNetworkSimulationTest.run(runs.get(i), all.get(i)));
        return all;
    }

    /**
     * The edge sends a lost packet again after the player's 8 ms, not the 76 ms of the whole route: with a tick between two
     * packets that holds the answers a steady 60 ms.
     */
    @Test
    void aPacketLostBeforeTheProxyIsNoBacktrack() {
        for (boolean known : new boolean[]{true, false}) {
            List<Config> runs = new ArrayList<>();
            for (long seed = 1; seed <= 60; seed++) {
                Config c = line(8, 68, seed);
                c.fights = new long[][]{{1_000, 120_000}};
                c.down.loss = c.up.loss = 0.02D;
                c.proxyKnown = known;
                runs.add(c);
            }
            List<Map<CheckType, Integer>> confirmed = confirmed(runs);
            for (int i = 0; i < runs.size(); i++) {
                assertTrue(confirmed.get(i).isEmpty(), "distance known " + known + ", seed " + (i + 1) + ": "
                        + confirmed.get(i));
            }
        }
    }

    /** A player 30 ms from the edge that is 110 ms away has a good line, although the ping is 140 ms. */
    @Test
    void theDetourHidesNoCheat() {
        assertCaught(CheckType.FAKELAG_A, c -> {
            c.cheat = Cheat.FAKELAG;
            c.cheatMs = 200;
        });
        assertCaught(CheckType.BACKTRACK_A, c -> {
            c.cheat = Cheat.SMART_BACKTRACK;
            c.cheatMs = c.cheatMinMs = 100;
        });
        assertCaught(CheckType.BLINK_D, c -> {
            c.cheat = Cheat.BLINK;
            c.cheatMs = 300;
            c.blinkEveryMs = 1_200;
            c.blinkHoldsKeepAlives = true;
        });
    }

    /** A lost packet holds the view back no longer because the server is far behind the edge. */
    @Test
    void hitsOnPositionsTheTargetLeftAreRefusedAsWithoutTheDetour() {
        long[] refused = new long[3];
        long judged = 0;
        for (long seed = 1; seed <= 4; seed++) {
            for (int where = 0; where < refused.length; where++) {
                Config c = line(30, where == 0 ? 0 : 130, seed);
                c.proxyKnown = where == 1;
                c.cheat = Cheat.BACKTRACK;
                c.cheatMs = 150;
                long[] hits = BacktrackWindowSimulationTest.run(c);
                refused[where] += hits[1];
                judged += where == 0 ? hits[0] : 0;
            }
        }
        String all = Arrays.toString(refused) + " of " + judged;
        assertTrue(refused[1] > 0.6D * refused[0], all);
        assertTrue(refused[1] > 10 * refused[2], "the proxy's distance makes no difference: " + all);
    }

    private static void assertCaught(CheckType check, Consumer<Config> cheat) {
        List<Config> runs = new ArrayList<>();
        for (int proxy : new int[]{0, 110}) {
            for (long seed = 1; seed <= 4; seed++) {
                Config c = line(30, proxy, seed);
                cheat.accept(c);
                runs.add(c);
            }
        }
        List<Map<CheckType, Integer>> confirmed = confirmed(runs);
        for (int i = 0; i < runs.size(); i++) {
            assertTrue(confirmed.get(i).containsKey(check), check + " with a detour of " + 2 * runs.get(i).proxyMs
                    + " ms, seed " + runs.get(i).seed);
        }
    }

    /** Lines with loss, jitter and stalls, all over 80 ms with the detour. */
    @Test
    void honestPlayersBehindADetourAreNotConfirmed() {
        List<Config> runs = new ArrayList<>();
        for (int own : new int[]{10, 30, 50}) {
            for (int proxy : new int[]{80, 140}) {
                for (long seed = 1; seed <= 4; seed++) {
                    Config lossy = line(own, proxy, seed);
                    lossy.down.loss = lossy.up.loss = 0.02D;
                    runs.add(lossy);
                    Config wifi = line(own, proxy, seed);
                    wifi.down.burstsPerSecond = wifi.up.burstsPerSecond = 0.3D;
                    wifi.down.burstMinMs = wifi.up.burstMinMs = 50;
                    wifi.down.burstMaxMs = wifi.up.burstMaxMs = 300;
                    runs.add(wifi);
                    Config jitter = line(own, proxy, seed);
                    jitter.down.jitterMs = jitter.up.jitterMs = 30;
                    runs.add(jitter);
                    Config frames = line(own, proxy, seed);
                    frames.longFramesPerSecond = 0.5D;
                    frames.longFrameMinMs = 60;
                    frames.longFrameMaxMs = 300;
                    runs.add(frames);
                }
            }
        }
        long judged = 0;
        long refused = 0;
        for (Config c : runs) {
            long[] hits = BacktrackWindowSimulationTest.run(c);
            judged += hits[0];
            refused += hits[1];
        }
        // A packet lost twice costs a hit now and then, with and without a proxy (6 of 70,000 at 2 % loss).
        assertTrue(refused * 5_000 < judged, refused + " of " + judged + " hits refused");
        List<Map<CheckType, Integer>> confirmed = confirmed(runs);
        int flagged = 0;
        for (Map<CheckType, Integer> one : confirmed) {
            flagged += one.isEmpty() ? 0 : 1;
        }
        assertEquals(0, flagged, confirmed.toString());
    }
}
