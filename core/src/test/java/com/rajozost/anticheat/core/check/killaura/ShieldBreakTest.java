package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import com.rajozost.anticheat.core.sim.ShieldDuel;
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

    /** {@link FirstChanceTest#player} against one with a shield, which it breaks as well as any hand does. */
    static Config player(int seed, double seconds) {
        Config c = FirstChanceTest.player(seed, seconds);
        c.shields = true;
        c.shield = ShieldDuel.Skill.random(new Random(seed * 31L + 7L));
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
