package com.rajozost.anticheat.core.check.lag;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.lag.LagNetworkSimulationTest.Scenario;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Link;
import com.rajozost.anticheat.core.sim.SimSocket;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlinkG on simulated lines whose answers are late for another reason than a Blink, and Blinks themselves, at any ping. */
class BlinkInSimulationTest {

    private static final int[] PROTOCOLS = {Protocols.V1_8, 340, 755};

    /** The server's packets wait 0.6-2.5 s on the way, some of them while the ticks do on theirs. */
    private static void holds(Link link, double perSecond) {
        link.burstsPerSecond = perSecond;
        link.burstMinMs = 600;
        link.burstMaxMs = 2_500;
    }

    /** Lines and clients that answer far too late although the client's machine may have acknowledged long ago. */
    private static List<Scenario> late() {
        List<Scenario> list = new ArrayList<>();
        list.add(new Scenario("both directions stop together for up to 3 s", c -> {
            long[][] stops = new long[20][];
            for (int i = 0; i < stops.length; i++) {
                stops[i] = new long[]{4_000 + i * 5_600L, 4_005 + i * 5_600L};
            }
            for (Link link : new Link[]{c.down, c.up}) {
                link.burstsPerSecond = 400;
                link.burstMinMs = 300;
                link.burstMaxMs = 3_000;
                link.burstWindows = stops;
            }
        }));
        list.add(new Scenario("a quarter of the packets lost both ways", c -> {
            c.down.tcp = c.up.tcp = true;
            c.down.loss = c.up.loss = 0.25;
        }));
        list.add(new Scenario("a quarter lost on the way up, holds on the way down", c -> {
            c.up.tcp = true;
            c.up.loss = 0.25;
            holds(c.down, 0.3);
        }));
        // The acknowledgements pass the queue in the client's router, which the ticks and answers wait in.
        for (int depth : new int[]{700, 1_200}) {
            for (int ramp : new int[]{50, 1_000}) {
                list.add(new Scenario("an upload of 4.5 of every 5 s, " + depth + " ms queue in " + ramp + " ms", c -> {
                    c.up.shareDepthMs = depth;
                    c.up.shareRampMs = ramp;
                    c.up.shareEveryMs = 5_000;
                    c.up.shareOnMs = 4_500;
                    holds(c.down, 0.6);
                }));
            }
        }
        list.add(new Scenario("freezes of up to 3 s, holds on the way down", c -> {
            c.freezes = new long[40][];
            for (int i = 0; i < c.freezes.length; i++) {
                long from = 3_000 + i * 2_900L;
                c.freezes[i] = new long[]{from, from + 200 + (i * 7 + c.seed) % 12 * 230};
            }
            holds(c.down, 0.4);
        }));
        for (int cost : new int[]{60, 90}) {
            list.add(new Scenario("a PC that takes " + cost + " ms for a tick, holds on the way down", c -> {
                c.tickCostMs = cost;
                c.fights = new long[][]{{3_000, 118_000}};
                holds(c.down, 0.4);
            }));
        }
        list.add(new Scenario("3 fps, holds both ways", c -> {
            c.fps = 3;
            holds(c.down, 0.4);
            holds(c.up, 0.4);
        }));
        return list;
    }

    private static void client(Config c, int protocol, int ping) {
        c.protocol = protocol;
        c.stepping = protocol != Protocols.V1_8;
        c.down.baseMs = c.up.baseMs = ping / 2.0;
        c.socket = new SimSocket();
    }

    @Test
    void packetsTheNetworkHoldsAreNoBlinkIn() {
        List<String> problems = new ArrayList<>();
        for (Scenario s : late()) {
            for (int protocol : PROTOCOLS) {
                for (int ping : new int[]{8, 60, 160}) {
                    for (int seed = 1; seed <= 2; seed++) {
                        Config c = s.config(seed);
                        client(c, protocol, ping);
                        c.socket.acksPass = seed == 1;
                        Integer failures = LagNetworkSimulationTest.run(c).get(CheckType.BLINK_G);
                        if (failures != null) {
                            problems.add(s.name + ", " + ping + " ms, " + protocol + ", seed " + seed + ": " + failures);
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BlinkG: " + problems);
    }

    /** Every honest line of {@link LagNetworkSimulationTest}, on its own ping. */
    @Test
    void theOtherHonestLinesAreNoBlinkIn() {
        List<String> problems = new ArrayList<>();
        for (Scenario s : LagNetworkSimulationTest.legit()) {
            for (int seed = 1; seed <= 2; seed++) {
                Config c = s.config(seed);
                c.socket = new SimSocket();
                c.socket.acksPass = seed == 1;
                Integer failures = LagNetworkSimulationTest.run(c).get(CheckType.BLINK_G);
                if (failures != null) {
                    problems.add(s.name + ", seed " + seed + ": " + failures);
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " legit runs failed BlinkG: " + problems);
    }

    /** The client answers nothing for 0.8-3 s while it plays on, every few seconds of a fight, a while after an outage. */
    @Test
    void packetsTheClientHoldsAreBlinkInAtAnyPing() {
        List<String> problems = new ArrayList<>();
        for (int[] hold : new int[][]{{800, 3_037}, {1_500, 4_037}, {3_000, 8_037}}) {
            for (int protocol : PROTOCOLS) {
                for (int ping : new int[]{8, 60, 160, 250}) {
                    for (int fps : new int[]{60, 10}) {
                        Config c = new Config();
                        c.seed = ping;
                        client(c, protocol, ping);
                        c.fps = fps;
                        c.cheat = Cheat.PULSE_BACKTRACK;
                        c.cheatMs = hold[0] + 50;
                        c.pulseEveryMs = hold[1];
                        c.pulseOpenMs = hold[1] - hold[0];
                        c.fights = new long[][]{{5_000, 118_000}};
                        c.movingTarget = true;
                        c.up.burstsPerSecond = 400;
                        c.up.burstMinMs = c.up.burstMaxMs = 3_000;
                        c.up.burstWindows = new long[][]{{1_000, 1_005}};
                        Map<CheckType, Integer> confirmed = new EnumMap<>(CheckType.class);
                        int failures = LagNetworkSimulationTest.run(c, confirmed).getOrDefault(CheckType.BLINK_G, 0);
                        int held = 113_000 / hold[1];
                        if (failures < held * 3 / 4 || !confirmed.containsKey(CheckType.BLINK_G)) {
                            problems.add(hold[0] + " ms, " + ping + " ms ping, " + protocol + ", " + fps + " fps: "
                                    + failures + " of " + held + " holds, confirmed " + confirmed.get(CheckType.BLINK_G));
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " sessions with Blink In got through: " + problems);
    }

    /** The client keeps its own packets back as well: every hold ends with all its ticks at once, then the answers. */
    @Test
    void packetsHeldBothWaysFailAtAnyPing() {
        List<String> problems = new ArrayList<>();
        for (int hold : new int[]{800, 1_500}) {
            for (int protocol : PROTOCOLS) {
                for (int ping : new int[]{8, 60, 160, 250}) {
                    for (int fps : new int[]{60, 20}) {
                        Config c = new Config();
                        c.seed = ping;
                        client(c, protocol, ping);
                        c.fps = fps;
                        c.cheat = Cheat.BLINK;
                        c.cheatMs = hold;
                        c.blinkEveryMs = 8_000;
                        c.blinkHoldsKeepAlives = true;
                        c.blinkHoldsIncoming = true;
                        c.blinkInFights = true;
                        c.fights = new long[][]{{5_000, 118_000}};
                        c.movingTarget = true;
                        int failures = LagNetworkSimulationTest.run(c).getOrDefault(CheckType.BLINK_G, 0);
                        if (failures < 13) {
                            problems.add(hold + " ms, " + ping + " ms ping, " + protocol + ", " + fps + " fps: "
                                    + failures + " of 14 holds");
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), problems.size() + " sessions with a Blink both ways got through: " + problems);
    }
}
