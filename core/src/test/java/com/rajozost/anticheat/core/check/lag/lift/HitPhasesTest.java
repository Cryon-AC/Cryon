package com.rajozost.anticheat.core.check.lag.lift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Holds that are only there around the player's own hits, or in fights without calm play between them, and the honest
 * lines and computers that look the most like them.
 */
class HitPhasesTest {

    private static final int[] PROTOCOLS = {Protocols.V1_8, 340, 763};

    /** 20 minutes of fights of 4 to 24 s with 5 to 30 s between them, or FFA: 20 to 80 s with 1.5 to 4 s. */
    private static NetworkSimulation.Config session(long seed, int protocol, boolean ffa) {
        NetworkSimulation.Config c = new NetworkSimulation.Config();
        c.seed = seed;
        c.durationMs = 1_200_000;
        c.movingTarget = true;
        c.postTransaction = true;
        c.down.baseMs = c.up.baseMs = 20;
        c.down.jitterMs = c.up.jitterMs = 5;
        if (protocol != Protocols.V1_8) {
            c.protocol = protocol;
            c.stepping = true;
            c.restsAim = true;
            c.fightIdleShare = 0.3D;
        }
        Random random = new Random(seed * 31 + 7);
        List<long[]> fights = new ArrayList<>();
        long at = 15_000;
        while (at < c.durationMs - 8_000) {
            long end = at + (ffa ? 20_000 + random.nextInt(60_000) : 4_000 + random.nextInt(20_000));
            fights.add(new long[]{at, Math.min(c.durationMs, end)});
            at = end + (ffa ? 1_500 + random.nextInt(2_500) : 5_000 + random.nextInt(25_000));
        }
        c.fights = fights.toArray(new long[0][]);
        return c;
    }

    /** The rules that failed, how often, and what the fights had shown by then. */
    private static Map<String, Integer> run(NetworkSimulation.Config c, String[] evidence) {
        Map<String, Integer> flags = new TreeMap<>();
        PlayerContext player = new PlayerContext(new UUID(1, 2), "alfa");
        FightLiftChecks checks = new FightLiftChecks(CheckConfig::defaults, v -> flags.merge(v.check.id(), 1, Integer::sum));
        player.addListeners(checks);
        new NetworkSimulation(c, player).run();
        evidence[0] = checks.evidence();
        return flags;
    }

    private static void passes(String name, boolean ffa, Consumer<NetworkSimulation.Config> tweak) {
        for (int protocol : PROTOCOLS) {
            for (long seed = 1; seed <= 3; seed++) {
                NetworkSimulation.Config c = session(seed, protocol, ffa);
                tweak.accept(c);
                String[] evidence = new String[1];
                assertEquals(new TreeMap<String, Integer>(), run(c, evidence),
                        name + ", " + protocol + ", seed " + seed + ": " + evidence[0]);
            }
        }
    }

    private static void fails(String name, int protocol, boolean ffa, String rule,
                              Consumer<NetworkSimulation.Config> tweak) {
        for (long seed = 1; seed <= 3; seed++) {
            NetworkSimulation.Config c = session(seed, protocol, ffa);
            tweak.accept(c);
            String[] evidence = new String[1];
            Map<String, Integer> flags = run(c, evidence);
            assertTrue(flags.containsKey(rule),
                    name + ", " + protocol + ", seed " + seed + ": " + flags + ", " + evidence[0]);
        }
    }

    @Test
    void aHoldFromEachHitOnFails() {
        for (int protocol : PROTOCOLS) {
            for (long ms : new long[]{50, 100}) {
                fails("Backtrack " + ms + " ms on hit", protocol, false, "BacktrackI", c -> {
                    c.cheat = Cheat.BACKTRACK_ON_HIT;
                    c.cheatMs = ms;
                });
            }
        }
    }

    /** The phases are of the same seconds: what had failed for one of them counted on for the next. */
    @Test
    void nothingIsLeftOfWhatIsReported() {
        NetworkSimulation.Config c = session(1, Protocols.V1_8, false);
        c.cheat = Cheat.BACKTRACK_ON_HIT;
        c.cheatMs = 100;
        PlayerContext player = new PlayerContext(UUID.randomUUID(), "sim");
        boolean[] failed = {false};
        int[] looked = {0};
        FightLiftChecks checks = new FightLiftChecks(CheckConfig::defaults, v -> failed[0] = true);
        player.addListeners(checks);
        player.addTickListener((p, nanos) -> {
            if (failed[0]) {
                assertFalse(checks.evidence().matches(".* in [1-9].*"), checks.evidence());
                failed[0] = false;
                looked[0]++;
            }
        });
        new NetworkSimulation(c, player).run();
        assertTrue(looked[0] > 1, checks.evidence());
    }

    @Test
    void ownPacketsHeldUntilTheHitFail() {
        for (long ms : new long[]{20, 50, 100}) {
            fails("FakeLag " + ms / 2 + "-" + ms + " ms", Protocols.V1_8, false, "FakeLagE", c -> {
                c.cheat = Cheat.RANDOM_FAKELAG;
                c.cheatMinMs = ms / 2;
                c.cheatMs = ms;
            });
        }
    }

    /** Its ticks are as late as its answers, however long it holds. */
    @Test
    void aFakeLagIsCalledOne() {
        for (long ms : new long[]{20, 50}) {
            for (long seed = 1; seed <= 3; seed++) {
                NetworkSimulation.Config c = session(seed, Protocols.V1_8, false);
                c.cheat = Cheat.FAKELAG;
                c.cheatMs = ms;
                Map<String, Integer> flags = run(c, new String[1]);
                assertEquals(Collections.singleton("FakeLagE"), flags.keySet(), ms + " ms, seed " + seed);
            }
        }
    }

    /** A game that takes longer over a frame in fights is no hold of its own packets. */
    @Test
    void aBacktrackOnASlowComputerIsCalledOne() {
        for (long ms : new long[]{10, 30}) {
            for (long seed = 1; seed <= 3; seed++) {
                NetworkSimulation.Config c = session(seed, Protocols.V1_8, false);
                c.fps = 144;
                c.fightFps = 45;
                c.cheat = Cheat.BACKTRACK;
                c.cheatMs = ms;
                Map<String, Integer> flags = run(c, new String[1]);
                assertEquals(Collections.singleton("BacktrackI"), flags.keySet(), ms + " ms, seed " + seed);
            }
        }
    }

    @Test
    void aBacktrackInFightsWithoutCalmPlayFails() {
        for (int protocol : PROTOCOLS) {
            // A 1.9+ player that stands still without hitting looks like a break: it takes a longer hold, and hits.
            long ms = protocol == Protocols.V1_8 ? 20 : 50;
            fails("Backtrack " + ms + " ms in FFA", protocol, true, "BacktrackI", c -> {
                c.cheat = Cheat.BACKTRACK;
                c.cheatMs = ms;
                c.fightIdleShare = protocol == Protocols.V1_8 ? 0.0D : 0.1D;
            });
        }
    }

    /** Its answers wait for longer frames than its ticks show; its keep-alives do not come later at all. */
    @Test
    void aComputerWhoseTicksTakeLongPasses() {
        for (double line : new double[]{20, 60}) {
            for (double cost : new double[]{30, 40}) {
                passes("ticks of " + cost + " ms in fights, " + 2 * line + " ms", false, c -> {
                    c.down.baseMs = c.up.baseMs = line;
                    c.fps = 144;
                    c.tickCostMs = cost;
                });
            }
        }
    }

    /** Its frames take longer while it fights, and longest with a hit in them. */
    @Test
    void aSlowComputerPasses() {
        for (boolean ffa : new boolean[]{false, true}) {
            passes("slow computer", ffa, c -> {
                c.fps = 60;
                c.tickCostMs = 25;
                c.tickSendShare = 0.6D;
                c.hitFrameMs = 15;
                c.hitAnswerFrameMs = 10;
            });
        }
    }

    /** Every hit is a few more packets that can be lost, and what a jam lets go at once comes together with a hit. */
    @Test
    void aLineThatLosesPacketsPasses() {
        for (boolean ffa : new boolean[]{false, true}) {
            passes("bad line", ffa, c -> {
                c.down.jitterMs = c.up.jitterMs = 25;
                c.down.loss = c.up.loss = 0.03D;
                c.down.burstsPerSecond = c.up.burstsPerSecond = 0.3D;
                c.fps = 60;
                c.fightFps = 35;
                c.longFramesPerSecond = 1;
                c.hitFrameMs = 10;
            });
        }
    }

    /** Half of the time another stream keeps every packet waiting 80 ms, as long as a fight or longer. */
    @Test
    void aStreamAsLongAsAFightPasses() {
        passes("stream", false, c -> {
            c.down.shareDepthMs = 80;
            c.down.shareEveryMs = 30_000;
            c.down.shareOnMs = 15_000;
        });
    }
}
