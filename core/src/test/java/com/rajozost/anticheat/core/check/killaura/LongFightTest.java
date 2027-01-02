package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation.Config;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntFunction;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Hands that fight by the charge of their weapon for an hour on end ({@link FirstChanceTest#player}). A rule that asks
 * again and again, or adds up what it sees, must stand that too: ten minutes do not show it.
 */
class LongFightTest {

    /** Not even one report of these: they are exact, or weigh evidence against a hand over the whole session. */
    private static final Set<CheckType> NEVER =
            EnumSet.of(CheckType.KILLAURA_A, CheckType.AIM_P, CheckType.TRIGGERBOT_A, CheckType.TRIGGERBOT_B,
                    CheckType.TRIGGERBOT_D, CheckType.KILLAURA_R);

    private static String flags(Config c) {
        StringBuilder flags = new StringBuilder();
        PlayerContext player = new PlayerContext(new UUID(9L, c.seed), "sim");
        player.addListeners(new KillAuraChecks(CheckConfig::defaults, v -> {
            if (v.confirmed || NEVER.contains(v.check)) {
                flags.append(c.seed).append(": ").append(v.check.id()).append(' ').append(v.detail).append('\n');
            }
        }));
        new ChargedFightSimulation(c, player).run();
        return flags.toString();
    }

    private static void pass(int from, int to, IntFunction<Config> player) {
        assertEquals("", IntStream.range(from, to).parallel().mapToObj(seed -> flags(player.apply(seed)))
                .collect(Collectors.joining()));
    }

    /** A sum of a hand's reflex scores, asked every 20 seconds, reported AimP on seeds 110 and 117. */
    @Test
    void swordsPassForAnHour() {
        pass(110, 118, seed -> FirstChanceTest.player(seed, 3_600D));
    }

    /** The few waits that a click ended were taken for the whole rhythm: TriggerBotA on seeds 137 and 140. */
    @Test
    void quickWeaponsPass() {
        pass(136, 142, seed -> {
            Config c = FirstChanceTest.player(seed, 1_800D);
            c.attackSpeed = 6D;
            return c;
        });
    }

    /** An axe between the sword's hits breaks their rhythm: TriggerBotA on seed 115. */
    @Test
    void shieldsPassForAnHour() {
        pass(112, 118, seed -> ShieldBreakTest.player(seed, 3_600D));
    }
}
