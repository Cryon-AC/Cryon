package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraSimulation;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.File;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Opt-in: hours of the fitted humans ({@code docs/HUMAN-MODEL.md}) through the click and aim checks at their defaults,
 * far longer than any legit trace. Tools, not verdicts: the skills are fitted to minutes, and the aim simulator's
 * opponents stand still.
 * <ul>
 *   <li>{@code ./gradlew :replay:test --tests '*HumanSessionsTest*' -Dhumanclicks=true [-Dhumanclicks.ms=60]}: every
 *   clicker, fights of 4-16 s with 1-7 s between them, 24 sessions of 5,000 clicks ({@code humanclicks.ms}: this mean
 *   interval instead of the clicker's own). Writes {@code replay/build/human-clicks.md}.</li>
 *   <li>{@code -Dhumanaim=47,340,767}: every hand, four 4-minute sessions per protocol through KillAura, Aim and
 *   AutoClicker. Writes {@code replay/build/human-aim.md}.</li>
 * </ul>
 */
class HumanSessionsTest {

    private static final int SESSIONS = 24;
    private static final int CLICKS = 5_000;
    private static final long TICK_NANOS = 50_000_000L;
    private static final CheckType[] TYPES = {CheckType.AUTOCLICKER_A, CheckType.AUTOCLICKER_B,
            CheckType.AUTOCLICKER_C, CheckType.AUTOCLICKER_D, CheckType.AUTOCLICKER_E, CheckType.AUTOCLICKER_G,
            CheckType.AUTOCLICKER_H, CheckType.AUTOCLICKER_I, CheckType.AUTOCLICKER_J};

    private static final class Session {
        final long[] failures = new long[TYPES.length];
        final long[] violations = new long[TYPES.length];
        double minRatio;
        int maxBurst;
        long ticks;
    }

    @Test
    @EnabledIfSystemProperty(named = "humanclicks", matches = ".+")
    void clicks() throws Exception {
        double ms = Double.parseDouble(System.getProperty("humanclicks.ms", "0"));
        try (PrintWriter w = new PrintWriter(new File("build/human-clicks.md"), "UTF-8")) {
            w.println("| Clicker | Mean interval | Hours | Lowest B ratio | Most clicks in 10 ticks "
                    + "| Failures / confirmed |");
            w.println("|---|---|---|---|---|---|");
            for (HumanClicks.Skill own : HumanClicks.CORPUS) {
                HumanClicks.Skill s = ms <= 0.0D ? own : new HumanClicks.Skill(own.trace, ms, own.cv, own.doubleShare,
                        own.hesitationShare, own.hesitationMs, own.fatiguePer10s, own.fatigueMax);
                List<Session> runs = IntStream.range(0, SESSIONS).parallel().mapToObj(i -> play(s, 1000L + i))
                        .collect(Collectors.toList());
                double ratio = Double.NaN;
                int burst = 0;
                long ticks = 0;
                List<String> flags = new ArrayList<>();
                for (Session r : runs) {
                    ratio = Double.isNaN(ratio) || r.minRatio < ratio ? r.minRatio : ratio;
                    burst = Math.max(burst, r.maxBurst);
                    ticks += r.ticks;
                }
                for (int i = 0; i < TYPES.length; i++) {
                    int type = i;
                    long failures = runs.stream().mapToLong(r -> r.failures[type]).sum();
                    if (failures > 0) {
                        flags.add(TYPES[i].id() + " " + failures + "/"
                                + runs.stream().mapToLong(r -> r.violations[type]).sum());
                    }
                }
                w.println(String.format(Locale.ROOT, "| %s | %.0f ms | %.1f | %.2f | %d | %s |", s.trace, s.meanMs,
                        ticks / 72_000.0D, ratio, burst, flags.isEmpty() ? "0" : String.join(", ", flags)));
                w.flush();
            }
        }
    }

    @Test
    @EnabledIfSystemProperty(named = "humanaim", matches = ".+")
    void aim() throws Exception {
        double[] fps = {120.0D, 60.0D, 240.0D, 144.0D};
        double[][] lines = {{40.0D, 10.0D}, {80.0D, 20.0D}, {150.0D, 40.0D}};
        try (PrintWriter w = new PrintWriter(new File("build/human-aim.md"), "UTF-8")) {
            w.println("| Protocol | Failures / confirmed | Hands confirmed |");
            w.println("|---|---|---|");
            for (String version : System.getProperty("humanaim").split(",")) {
                int protocol = Integer.parseInt(version.trim());
                Map<CheckType, long[]> counts = new TreeMap<>();
                Map<String, Integer> confirmed = new TreeMap<>();
                IntStream.range(0, 4 * HumanHand.CORPUS.length).parallel().forEach(k -> {
                    HumanHand.Skill hand = HumanHand.CORPUS[k % HumanHand.CORPUS.length];
                    KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
                    p.human(hand, HumanClicks.CORPUS[k % HumanHand.CORPUS.length % HumanClicks.CORPUS.length]);
                    p.protocol = protocol;
                    p.fps = fps[k % fps.length];
                    p.pingMs = lines[k % lines.length][0];
                    p.jitterMs = lines[k % lines.length][1];
                    p.fightMinMs = 2_000;
                    p.fightMaxMs = 12_000;
                    p.durationMs = 240_000;
                    PlayerContext player = new PlayerContext(new UUID(2L, k), "p");
                    ViolationSink sink = v -> {
                        synchronized (counts) {
                            long[] c = counts.computeIfAbsent(v.check, t -> new long[2]);
                            c[0]++;
                            if (v.confirmed) {
                                c[1]++;
                                confirmed.merge(v.check.id() + " " + hand.trace, 1, Integer::sum);
                            }
                        }
                    };
                    player.addListeners(new KillAuraChecks(CheckConfig::defaults, sink));
                    player.addListeners(new AutoClickerChecks(CheckConfig::defaults, sink));
                    new KillAuraSimulation(p, 7_000L + k).run(player);
                });
                List<String> flags = new ArrayList<>();
                counts.forEach((t, c) -> flags.add(t.id() + " " + c[0] + "/" + c[1]));
                w.println("| " + protocol + " | " + String.join(", ", flags) + " | " + confirmed + " |");
                w.flush();
            }
        }
    }

    private static Session play(HumanClicks.Skill skill, long seed) {
        Random fights = new Random(seed);
        HumanClicks hand = new HumanClicks(skill, new Random(seed * 31L + 7L));
        PlayerContext player = new PlayerContext(new UUID(1L, seed), "p");
        AutoClickerChecks checks = new AutoClickerChecks(CheckConfig::defaults, v -> { });
        player.addTickListener(checks);
        double t = 0.0D;
        double end = 0.0D;
        long tick = 0L;
        for (int k = 0; k < CLICKS; k++) {
            if (t >= end) {
                hand.stop(t);
                t += 1_000.0D + fights.nextDouble() * 6_000.0D;
                hand.start(t);
                end = t + 4_000.0D + fights.nextDouble() * 12_000.0D;
            } else {
                t += hand.interval();
            }
            while ((long) (t / 50.0D) > tick) {
                tick++;
                player.clientFlying(tick * TICK_NANOS, false, 0, 0, 0, false, 0, 0, true);
            }
            player.clientSwing(tick * TICK_NANOS + 1L);
        }
        Session r = new Session();
        for (int i = 0; i < TYPES.length; i++) {
            r.failures[i] = checks.failures(TYPES[i]);
            r.violations[i] = checks.violations(TYPES[i]);
        }
        r.minRatio = checks.minRhythmRatio();
        r.maxBurst = checks.maxBurstClicks();
        r.ticks = tick;
        return r;
    }
}
