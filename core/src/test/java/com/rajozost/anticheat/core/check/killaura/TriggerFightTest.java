package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.HumanClicks;
import com.rajozost.anticheat.core.sim.HumanHand;
import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TriggerBotA over ten-minute sessions of fitted hands and clicks ({@link HumanHand}, {@link HumanClicks}) against
 * opponents that stand still, where a hand misses least. Moving opponents: the simulator's {@code sim-legit-fight-*}
 * and {@code sim-triggerbot-hand}.
 */
class TriggerFightTest {

    private static final int SESSIONS = 16;
    /** From here, three of the sixteen failed when a break between two fights still counted (seeds 133, 135 and 139). */
    private static final int FIRST = 128;
    private static final double[][] LINES = {{40, 10}, {80, 20}, {150, 40}};
    private static final double[] FPS = {15, 60, 144, 240};

    /** Sessions of {@code SESSIONS} with a failure, or a confirmed one. */
    private static long sessions(boolean confirmed, Consumer<KillAuraSimulation.Profile> tweak) {
        return sessions(FIRST, SESSIONS, confirmed, tweak);
    }

    private static long sessions(int first, int count, boolean confirmed,
                                 Consumer<KillAuraSimulation.Profile> tweak) {
        return IntStream.range(first, first + count).parallel().filter(seed -> {
            Random random = new Random(seed * 7919L + 3);
            KillAuraSimulation.Profile p = new KillAuraSimulation.Profile();
            p.human(HumanHand.CORPUS[seed % HumanHand.CORPUS.length],
                    HumanClicks.CORPUS[random.nextInt(HumanClicks.CORPUS.length)]);
            double[] line = LINES[random.nextInt(LINES.length)];
            p.pingMs = line[0];
            p.jitterMs = line[1];
            p.fps = FPS[random.nextInt(FPS.length)];
            p.fightMinMs = 2_000;
            p.fightMaxMs = 12_000;
            p.durationMs = 600_000;
            tweak.accept(p);
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            KillAuraChecks checks = new KillAuraChecks(CheckConfig::defaults, v -> { });
            ctx.addListeners(checks);
            new KillAuraSimulation(p, 5_000 + seed).run(ctx);
            return (confirmed ? checks.violations(CheckType.TRIGGERBOT_A) : checks.failures(CheckType.TRIGGERBOT_A)) > 0;
        }).count();
    }

    /** The crosshair is off between two fights, and the clicks may stop and start right beside that. */
    @Test
    void handsBetweenFightsPass() {
        assertEquals(0, sessions(false, p -> { }));
    }

    /** A hand that stops clicking as soon as it sees its crosshair off: no click there is what it would do. */
    @Test
    void handsThatStopWhenTheyMissPass() {
        assertEquals(0, sessions(false, p -> p.stopsAfterMs = 150));
    }

    /**
     * An hour each of hands that also stop when the fight does, and turn away after that. Seed 210 was confirmed when such
     * a slip counted.
     */
    @Test
    void handsPassForAnHour() {
        assertEquals(0, sessions(208, 4, false, p -> {
            p.stopsAfterMs = 200;
            p.durationMs = 3_600_000;
        }));
    }

    /** No hand has seen after 50 ms that its crosshair is off. */
    @Test
    void clicksThatStopBeforeAHandCouldFail() {
        int count = 8;
        long caught = sessions(FIRST, count, true, p -> {
            p.stopsAfterMs = 50;
            p.durationMs = 1_800_000;
        });
        assertTrue(caught >= count * 3 / 4, caught + " of " + count);
    }

    /** One click in ten on a player swings at nothing, so that not every click hits. */
    @Test
    void triggerbotsThatMissOnPurposeFail() {
        long caught = sessions(true, p -> {
            p.aura(KillAuraSimulation.Aura.TRIGGER);
            p.triggerMissShare = 0.1D;
        });
        assertTrue(caught >= SESSIONS * 3 / 4, caught + " of " + SESSIONS);
    }
}
