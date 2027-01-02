package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Module;
import com.rajozost.anticheat.core.sim.ChargedHand;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TriggerBotB: triggerbots and auto-maces that wait for the weapon to charge, on a modern server, against hands. */
class FirstChanceTest {

    private static final CheckConfig CONFIG = CheckConfig.defaults();
    /** Client and server releases. */
    private static final int[][] RELEASES = {{Protocols.V1_21, Protocols.V1_21}, {Protocols.V1_21_11, Protocols.V1_21_11},
            {Protocols.V1_21_4, Protocols.V1_21_11}, {Protocols.V26_2, Protocols.V1_21_11},
            {Protocols.V1_20_5, Protocols.V1_20_5}, {Protocols.V1_20_3, Protocols.V1_21_11}};

    /** A player of any skill with any mouse, frame rate and connection. */
    static Config player(int seed, double seconds) {
        Random r = new Random(seed * 77L + 1L);
        Config c = new Config();
        c.seed = seed;
        c.seconds = seconds;
        c.protocol = RELEASES[seed % RELEASES.length][0];
        c.server = RELEASES[seed % RELEASES.length][1];
        c.fps = 60D + r.nextInt(200);
        c.oneWay = 5D + r.nextInt(80);
        c.jitter = 0.3D + 4D * r.nextDouble();
        c.aim = HumanHand.CORPUS[r.nextInt(HumanHand.CORPUS.length)];
        c.hand = ChargedHand.Skill.random(r);
        c.jumps = r.nextDouble();
        c.spacing = r.nextDouble();
        return c;
    }

    private static final class Fight {
        /** Every one of TriggerBotB, and what the other rules of the family confirmed. */
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(() -> CONFIG, this::raise);
        private final ChargedFightSimulation sim;
        private boolean confirmed;

        Fight(Config c) {
            PlayerContext player = new PlayerContext(new UUID(9L, c.seed), "sim");
            player.addListeners(checks);
            sim = new ChargedFightSimulation(c, player);
            sim.run();
        }

        private void raise(Violation v) {
            if (v.check == CheckType.TRIGGERBOT_B || v.confirmed) {
                raised.add(v);
            }
            confirmed |= v.check == CheckType.TRIGGERBOT_B && v.confirmed;
        }

        @Override
        public String toString() {
            return raised.stream().map(v -> v.check.id() + " " + v.detail).collect(Collectors.joining("\n"));
        }
    }

    private static List<Fight> fights(int count, double seconds, Consumer<Config> setup) {
        return IntStream.range(0, count).parallel().mapToObj(seed -> {
            Config c = player(seed, seconds);
            setup.accept(c);
            return new Fight(c);
        }).collect(Collectors.toList());
    }

    private static void hands(int count, Consumer<Config> setup) {
        for (Fight f : fights(count, 600D, setup)) {
            assertTrue(f.checks.judged(CheckType.TRIGGERBOT_B) > 100L, "judged " + f.checks.judged(CheckType.TRIGGERBOT_B));
            assertEquals("", f.toString());
        }
    }

    @Test
    void handsAreNeverReported() {
        hands(18, c -> { });
        hands(6, c -> {
            c.dives = true;
            c.attackSpeed = 0.6D;
        });
    }

    /** Off by a hundredth of a second and a twentieth of a block, and never slow to decide: nobody is that good. */
    @Test
    void handsBetterThanAnyAreNeverReported() {
        hands(12, c -> {
            c.hand.seesAfterMs = 80D;
            c.hand.fingerMs = 10D;
            c.hand.distance = 0.05D;
            c.hand.chargeMs = 10D;
            c.hand.margin = 0.05D;
            c.hand.chargeMargin = 10D;
            c.hand.reactionMs = 190D;
            c.hand.reactionSpread = 18D;
            c.hand.reacts = c.seed % 3L == 0L ? 1D : 0D;
            c.hand.rhythm = 0D;
        });
    }

    /** Hits only when it is sure to: late rather than at nothing, as a module with a delay does. */
    @Test
    void carefulHandsAreNeverReported() {
        hands(12, c -> {
            c.hand.fingerMs = 15D + c.seed % 4L * 5D;
            c.hand.distance = 0.1D;
            c.hand.margin = 0.15D + c.seed % 3L * 0.15D;
            c.hand.chargeMs = 20D;
            c.hand.chargeMargin = 90D;
            c.hand.reacts = c.seed % 2L * 0.3D;
            c.hand.rhythm = 0D;
        });
    }

    private static Module module(int minDelay, int maxDelay) {
        Module m = new Module();
        m.minDelay = minDelay;
        m.maxDelay = maxDelay;
        return m;
    }

    private static void caught(String name, double minutes, Module module, Consumer<Config> setup) {
        for (Fight f : fights(3, minutes * 60D, setup.andThen(c -> c.module = module))) {
            assertTrue(f.confirmed, name + " after " + f.sim.hits + " hits: " + f);
        }
    }

    @Test
    void aSteadyDelayIsConfirmed() {
        for (int[] r : RELEASES) {
            caught("at once, " + r[0] + " on " + r[1], 6D, module(0, 0), c -> {
                c.protocol = r[0];
                c.server = r[1];
            });
        }
        caught("3 ticks late", 7D, module(3, 3), c -> { });
        caught("axe", 9D, module(1, 1), c -> c.attackSpeed = 0.9D);
    }

    /** Its own clock from hit to hit, and the crosshair of the last frame, which is now and then a tick older. */
    @Test
    void ownTimersAreConfirmed() {
        Module m = module(0, 0);
        m.frame = true;
        m.timerMin = 540D;
        m.timerMax = 550D;
        caught("timer", 9D, m, c -> { });
    }

    @Test
    void aRandomTickIsConfirmed() {
        caught("0-1 ticks", 16D, module(0, 1), c -> { });
    }

    /** Spread over too many ticks to be the same one, but never sooner than the least. */
    @Test
    void aRandomDelayWithALeastIsConfirmed() {
        caught("1-4 ticks", 13D, module(1, 4), c -> { });
        caught("2-5 ticks", 15D, module(2, 5), c -> { });
    }

    @Test
    void criticalsAndMacesAreConfirmed() {
        Module falling = module(0, 0);
        falling.falling = true;
        caught("criticals only", 10D, falling, c -> c.jumps = 0.8D);
        caught("mace in hand", 14D, falling, c -> {
            c.dives = true;
            c.attackSpeed = 0.6D;
        });
        for (int swap = 0; swap <= 1; swap++) {
            Module mace = module(0, 0);
            mace.falling = true;
            mace.swap = swap;
            caught("mace taken out " + swap + " ticks before", 15D, mace, c -> c.dives = true);
        }
    }
}
