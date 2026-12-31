package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ChargedHand;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.ShieldDuel;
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

/** KillAuraR: programs that take the axe out for a raised shield on a modern server, against hands. */
class ShieldBreakTest {

    private static final CheckConfig CONFIG = CheckConfig.defaults();
    /** Client and server releases. */
    private static final int[][] RELEASES = {{Protocols.V1_21, Protocols.V1_21}, {Protocols.V1_21_11, Protocols.V1_21_11},
            {Protocols.V1_21_4, Protocols.V1_21_11}, {Protocols.V26_2, Protocols.V1_21_11},
            {Protocols.V1_20_5, Protocols.V1_20_5}, {Protocols.V1_20_3, Protocols.V1_21_11}};

    /** A player of any skill with any mouse, frame rate and connection, against one with a shield. */
    private static Config player(int seed, double seconds) {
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
        c.shields = true;
        c.shield = ShieldDuel.Skill.random(r);
        return c;
    }

    private static final class Fight {
        /** Every one of KillAuraR, and what the other rules of the family confirmed. */
        private final List<Violation> raised = new ArrayList<>();
        private final KillAuraChecks checks = new KillAuraChecks(() -> CONFIG, this::raise);
        private boolean confirmed;

        Fight(Config c) {
            PlayerContext player = new PlayerContext(new UUID(9L, c.seed), "sim");
            player.addListeners(checks);
            new ChargedFightSimulation(c, player).run();
        }

        private void raise(Violation v) {
            if (v.check == CheckType.KILLAURA_R || v.confirmed) {
                raised.add(v);
            }
            confirmed |= v.check == CheckType.KILLAURA_R && v.confirmed;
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

    private static void hands(Consumer<Config> setup) {
        long judged = 0L;
        for (Fight f : fights(18, 1200D, setup)) {
            judged += f.checks.judged(CheckType.KILLAURA_R);
            assertEquals("", f.toString());
        }
        assertTrue(judged > 18L * 40L, "judged " + judged);
    }

    @Test
    void handsAreNeverReported() {
        hands(c -> { });
    }

    /** Always answers what it sees, off by a hundredth of a second: twice as exact as anybody measured. */
    @Test
    void handsBetterThanAnyAreNeverReported() {
        hands(c -> {
            c.shield.foresees = 0D;
            c.shield.sloppy = 0D;
            c.shield.clicks = 0D;
            c.shield.spreadMs = 10D;
        });
    }

    /** The axe comes with the player's own click, by a macro or the other hand. */
    @Test
    void whoSwapsWithItsClickIsNeverReported() {
        hands(c -> {
            c.shield.foresees = 0D;
            c.shield.clicks = 1D;
        });
    }

    private static void breaks(int least, Consumer<ShieldDuel.Breaker> setup) {
        List<Fight> all = fights(12, 1200D, c -> {
            c.breaker = new ShieldDuel.Breaker();
            setup.accept(c.breaker);
        });
        long confirmed = all.stream().filter(f -> f.confirmed).count();
        assertTrue(confirmed >= least, "confirmed " + confirmed);
    }

    @Test
    void aProgramThatWaitsForTheShieldToStopHitsIsConfirmed() {
        breaks(11, b -> { });
        breaks(10, b -> b.axe = 1);
    }

    @Test
    void aProgramThatReadsTheRaisedArmIsConfirmed() {
        breaks(11, b -> b.stops = false);
        breaks(8, b -> {
            b.stops = false;
            b.axe = 2;
        });
    }
}
