package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.ChargedFightSimulation;
import com.rajozost.anticheat.core.sim.ChargedHand;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.sim.TrapServer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TriggerBotC in sword fights on a modern server, one on one, where somebody is near all the time. */
class TriggerTrapFightTest {

    private static final int FIGHTS = 24;
    private static final double SECONDS = 600D;
    private static final double[] ONE_WAY = {10, 25, 50, 90};
    private static final double[] FPS = {60, 144, 240};

    private static final class Fight {
        final TriggerTrapChecks trap;
        final TrapServer server;
        final int hits;

        /** {@code slowest}: ticks a triggerbot waits at most, drawn anew for each hit; -1: the hand clicks. */
        Fight(int seed, int slowest) {
            Random random = new Random(seed * 7919L + 1);
            ChargedFightSimulation.Config c = new ChargedFightSimulation.Config();
            c.seed = seed;
            c.seconds = SECONDS;
            c.aim = HumanHand.CORPUS[seed % HumanHand.CORPUS.length];
            c.hand = ChargedHand.Skill.random(random);
            c.oneWay = ONE_WAY[seed % ONE_WAY.length];
            c.jitter = c.oneWay / 15D;
            c.fps = FPS[seed % FPS.length];
            c.spacing = random.nextDouble();
            PlayerContext player = new PlayerContext(new UUID(1L, seed), "t");
            KillAuraChecks others = new KillAuraChecks(CheckConfig::defaults, v -> { });
            player.addListeners(others);
            trap = new TriggerTrapChecks(CheckConfig::defaults, v -> { }, others);
            player.addListeners(trap);
            server = new TrapServer(player, trap, seed * 131L + 9);
            if (slowest >= 0) {
                c.module = new ChargedFightSimulation.Module();
                c.module.maxDelay = slowest;
                server.triggerbot(0, slowest);
            }
            ChargedFightSimulation fight = new ChargedFightSimulation(c, server.events());
            fight.run();
            hits = fight.hits;
        }

        boolean confirmed() {
            return trap.violations(CheckType.TRIGGERBOT_C) > 0;
        }
    }

    private static List<Fight> fights(int slowest) {
        return IntStream.range(0, FIGHTS).parallel().mapToObj(seed -> new Fight(seed, slowest))
                .collect(Collectors.toList());
    }

    private static void allCaught(int slowest) {
        long caught = fights(slowest).stream().filter(Fight::confirmed).count();
        assertTrue(caught >= FIGHTS - 2, caught + " of " + FIGHTS + ", waiting up to " + slowest + " ticks");
    }

    @Test
    void triggerbotsFail() {
        allCaught(0);
    }

    /** What no rule about the rhythm of the hits sees through. */
    @Test
    void triggerbotsWithARandomDelayFail() {
        allCaught(3);
        allCaught(5);
    }

    /** No report, nobody pushed for more than a tick now and then, and hardly a hit lost to one that stood before it. */
    @Test
    void handsPassAndKeepTheirHits() {
        List<Fight> hands = fights(-1);
        int shown = 0;
        int hits = 0;
        int stolen = 0;
        int touches = 0;
        for (Fight f : hands) {
            assertEquals(0, f.trap.failures(CheckType.TRIGGERBOT_C));
            shown += (int) f.trap.shown();
            hits += f.hits;
            stolen += f.server.stolen();
            touches += f.server.touches();
        }
        assertTrue(shown > FIGHTS * 20, shown + " shown");
        assertTrue(stolen <= hits / 400, stolen + " of " + hits + " hits stolen");
        assertTrue(touches <= shown / 200, touches + " ticks pushed, " + shown + " shown");
    }
}
