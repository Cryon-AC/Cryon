package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Module;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TriggerBotD: hits that no hand could foresee, in sword fights against an opponent that keeps turning. */
class ForesightTest {

    /** Its reports in one fight of {@link FirstChanceTest#player}, and how many clicks it judged. */
    private static final class Fight {
        private final int seed;
        private final StringBuilder reports = new StringBuilder();
        private final long judged;
        private boolean confirmed;

        Fight(Config c) {
            seed = (int) c.seed;
            PlayerContext player = new PlayerContext(new UUID(9L, c.seed), "sim");
            KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> {
                if (v.check == CheckType.TRIGGERBOT_D) {
                    reports.append(c.seed).append(": ").append(v.detail).append('\n');
                    confirmed |= v.confirmed;
                }
            });
            player.addListeners(checks);
            new ChargedFightSimulation(c, player).run();
            judged = checks.judged(CheckType.TRIGGERBOT_D);
        }
    }

    private static List<Fight> fights(int from, int count, double minutes, Consumer<Config> setup) {
        return IntStream.range(from, from + count).parallel().mapToObj(seed -> {
            Config c = FirstChanceTest.player(seed, minutes * 60D);
            setup.accept(c);
            return new Fight(c);
        }).collect(Collectors.toList());
    }

    private static void pass(int from, int count, double minutes, Consumer<Config> setup) {
        for (Fight f : fights(from, count, minutes, setup)) {
            assertEquals("", f.reports.toString());
            assertTrue(f.judged > minutes, f.seed + " judged " + f.judged);
        }
    }

    private static void caught(int minDelay, int maxDelay, double minutes) {
        Module module = new Module();
        module.minDelay = minDelay;
        module.maxDelay = maxDelay;
        for (Fight f : fights(0, 6, minutes, c -> c.module = module)) {
            assertTrue(f.confirmed, minDelay + "-" + maxDelay + " ticks, " + f.seed + ", judged " + f.judged + ": " + f.reports);
        }
    }

    @Test
    void handsPassForAnHour() {
        pass(200, 12, 60D, c -> { });
        pass(212, 12, 60D, c -> c.attackSpeed = 10D);
    }

    /** Its eyes are 80 ms behind, its finger is off by 10 ms: nobody is that good. */
    @Test
    void handsBetterThanAnyPassForAnHour() {
        pass(224, 24, 60D, c -> {
            c.hand.seesAfterMs = 80D;
            c.hand.fingerMs = 10D;
            c.hand.distance = 0.05D;
            c.hand.chargeMs = 10D;
            c.hand.margin = 0D;
            c.hand.chargeMargin = 0D;
            c.hand.reacts = 0D;
            c.hand.rhythm = 0D;
        });
    }

    /** Hits only when it is sure to, so that it hardly ever misses. */
    @Test
    void carefulHandsPassForAnHour() {
        pass(248, 12, 60D, c -> {
            c.hand.fingerMs = 15D;
            c.hand.distance = 0.08D;
            c.hand.margin = 0.3D;
            c.hand.chargeMargin = 60D;
            c.hand.reacts = 0D;
            c.hand.rhythm = 0D;
        });
    }

    /** What a program waits before its hit says nothing here, so drawing it by lot hides nothing. */
    @Test
    void anyRandomDelayIsConfirmed() {
        caught(0, 0, 10D);
        caught(0, 1, 12D);
        caught(0, 3, 18D);
    }
}
