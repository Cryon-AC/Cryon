package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.sim.NetworkSimulation;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Cheat;
import com.rajozost.anticheat.core.sim.NetworkSimulation.Config;
import com.rajozost.anticheat.core.version.Protocols;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

/**
 * Backtrack by 1.9+ clients (#376): five minutes with seven fights per run, hit as fast as 1.8.9 allows or at the pace
 * of a sword's attack cooldown, by a player who moves and turns or who stands still with its mouse still, where a
 * 1.9-1.21.1 client sends nothing for up to a second. Legit players are never flagged, and every Backtrack 1.8.9 is
 * caught with is caught on each release.
 */
class ViaBacktrackTest {

    private static final String[] SCOPE = {"Reach", "Hitbox", "Misplace", "Backtrack"};
    /** 1.8.9 (the reference), 1.12.2 and 1.21.1 (idle ticks skipped) and 1.21.11 (the tick end). */
    private static final int[] RELEASES = {Protocols.V1_8, 340, 767, 774};
    /**
     * Ticks between hits (0: clicks at 1.8.9's rate, 13: a sword's cooldown) and the share of a fight's spans spent
     * standing still with the mouse still.
     */
    private static final double[][] STYLES = {{0, 0.1D}, {13, 0.9D}};
    private static final int ZOMBIE = 54;

    private static final class Scenario {
        final String name;
        final boolean cheat;
        final Consumer<Config> setup;

        Scenario(String name, boolean cheat, Consumer<Config> setup) {
            this.name = name;
            this.cheat = cheat;
            this.setup = setup;
        }
    }

    private static void line(Config c, double pingMs, double jitterMs, double loss) {
        c.down.baseMs = c.up.baseMs = pingMs / 2;
        c.down.jitterMs = c.up.jitterMs = jitterMs;
        c.down.loss = c.up.loss = loss;
    }

    private static List<Scenario> legit() {
        List<Scenario> list = new ArrayList<>();
        list.add(new Scenario("20 ms", false, c -> line(c, 20, 3, 0)));
        list.add(new Scenario("80 ms, jitter 15, a zombie", false, c -> {
            line(c, 80, 15, 0);
            c.mobType = ZOMBIE;
        }));
        list.add(new Scenario("150 ms, jitter 40", false, c -> line(c, 150, 40, 0)));
        list.add(new Scenario("60 ms, 0.5 % loss", false, c -> line(c, 60, 10, 0.005)));
        list.add(new Scenario("20 fps", false, c -> {
            line(c, 40, 5, 0);
            c.fps = 20;
            c.steadyFrames = true;
        }));
        list.add(new Scenario("15 fps in fights", false, c -> {
            line(c, 40, 5, 0);
            c.fps = 144;
            c.fightFps = 15;
        }));
        list.add(new Scenario("13 fps, jitter 50", false, c -> {
            line(c, 60, 50, 0);
            c.fps = 13;
        }));
        return list;
    }

    private static Scenario cheat(String name, Cheat cheat, long ms, double pingMs, Consumer<Config> setup) {
        return new Scenario(name, true, c -> {
            line(c, pingMs, 5, 0);
            c.cheat = cheat;
            c.cheatMs = ms;
            setup.accept(c);
        });
    }

    private static List<Scenario> cheats() {
        List<Scenario> list = new ArrayList<>();
        list.add(cheat("Backtrack 30 ms", Cheat.BACKTRACK, 30, 20, c -> { }));
        list.add(cheat("Backtrack 100 ms at 100 ms", Cheat.BACKTRACK, 100, 100, c -> { }));
        list.add(cheat("Backtrack 60 ms on a zombie", Cheat.BACKTRACK, 60, 40, c -> c.mobType = ZOMBIE));
        list.add(cheat("Backtrack 400 ms, one long fight", Cheat.BACKTRACK, 400, 20,
                c -> c.fights = new long[][]{{5_000, c.durationMs}}));
        list.add(cheat("Backtrack 400 ms on a zombie, one long fight", Cheat.BACKTRACK, 400, 20, c -> {
            c.fights = new long[][]{{5_000, c.durationMs}};
            c.mobType = ZOMBIE;
        }));
        list.add(cheat("smart Backtrack 60-150 ms", Cheat.SMART_BACKTRACK, 150, 20, c -> c.cheatMinMs = 60));
        list.add(cheat("selective Backtrack 200 ms", Cheat.SELECTIVE_BACKTRACK, 200, 20, c -> { }));
        list.add(cheat("flush before the hit, 100 ms", Cheat.FLUSH_ON_HIT, 100, 20, c -> { }));
        list.add(cheat("pulses, 100 ms", Cheat.PULSE_BACKTRACK, 100, 20, c -> { }));
        list.add(cheat("answers let through, 100 ms", Cheat.SPLIT_BACKTRACK, 100, 20, c -> { }));
        return list;
    }

    private static Config config(Scenario s, int release, int pace, double still, int seed) {
        Config c = new Config();
        c.seed = seed;
        c.durationMs = 300_000;
        c.fights = new long[][]{{20_000, 45_000}, {65_000, 90_000}, {105_000, 115_000}, {140_000, 170_000},
                {190_000, 205_000}, {230_000, 260_000}, {275_000, 290_000}};
        c.movingTarget = true;
        c.postTransaction = true;
        c.stepping = true;
        c.idleShare = 0.3D;
        c.fightIdleShare = still;
        c.restsAim = true;
        c.protocol = release;
        c.tickEnd = Protocols.sendsTickEnd(release);
        c.cooldownTicks = pace;
        c.cheatAfterAttackMs = pace > 0 ? 2_000 : 1_000;
        s.setup.accept(c);
        return c;
    }

    /** The checks that confirmed a violation. */
    private static Set<String> confirmed(CheckConfig cfg, Config c) {
        Set<String> ids = new TreeSet<>();
        try {
            byte[] trace = RedTeam.trace("backtrack", sink -> new NetworkSimulation(c, sink).run());
            ModernClientReplay.replay(cfg, SCOPE, trace, v -> {
                if (v.confirmed) {
                    ids.add(v.check.id());
                }
            });
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        return ids;
    }

    private static void judge(List<Scenario> scenarios, int seeds) {
        CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
        List<Runnable> runs = new ArrayList<>();
        Set<String> problems = ConcurrentHashMap.newKeySet();
        for (Scenario s : scenarios) {
            for (double[] style : STYLES) {
                for (int release : RELEASES) {
                    for (int seed = 1; seed <= seeds; seed++) {
                        int n = seed;
                        runs.add(() -> {
                            Set<String> by = confirmed(cfg, config(s, release, (int) style[0], style[1], n));
                            if (s.cheat == by.isEmpty()) {
                                problems.add(String.format("%s, %s, %.0f ticks between hits, still %.0f %%, seed %d: %s",
                                        Protocols.name(release), s.name, style[0], 100 * style[1], n,
                                        s.cheat ? "not caught" : by));
                            }
                        });
                    }
                }
            }
        }
        IntStream.range(0, runs.size()).parallel().forEach(i -> runs.get(i).run());
        assertTrue(problems.isEmpty(), () -> String.join("\n", new TreeSet<>(problems)));
    }

    @Test
    void legitPlayersAreNeverFlagged() {
        judge(legit(), 2);
    }

    @Test
    void everyReleaseIsCaught() {
        judge(cheats(), 1);
    }
}
