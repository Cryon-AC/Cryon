package com.rajozost.anticheat.core.check.killaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.GlideFightSimulation;
import com.rajozost.anticheat.core.sim.GlideFightSimulation.Config;
import com.rajozost.anticheat.core.sim.GlideFightSimulation.Module;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** AimR: modules that turn a gliding player to its opponent every tick, against hands on a mouse. */
class GlideAimTest {

    private static final CheckConfig CONFIG = CheckConfig.defaults();
    private static final int[] RELEASES = {Protocols.V1_20, Protocols.V1_20_5, Protocols.V1_21, Protocols.V1_21_4,
            Protocols.V1_21_11};
    private static final double[] FPS = {60D, 144D, 240D};
    /** Sees everything a tenth, or a twentieth, of a second late and guesses the way on perfectly: better than anybody. */
    private static final HumanHand.Skill BEST = best(100D, 0.3D);
    private static final HumanHand.Skill BEYOND = best(50D, 0.1D);

    private static HumanHand.Skill best(double delay, double noise) {
        return new HumanHand.Skill("best", 0.4F, delay, 1D, 1D, noise, 30D, 0.05D, 0D, 0.5D, 2000D, 1D, 0D, 0D, 40D, 0D,
                0D, 0D);
    }

    /** What the check has against the hand of one fight, and how often it told. */
    private static final class Fight {
        private int reports;
        private boolean confirmed;
        private double evidence;
        private long judged;

        Fight(Config c) {
            PlayerContext player = new PlayerContext(UUID.randomUUID(), "glider");
            KillAuraChecks checks = new KillAuraChecks(() -> CONFIG, v -> {
                assertEquals(CheckType.AIM_R, v.check, v::toString);
                reports++;
                confirmed |= v.confirmed;
            });
            player.addListeners(checks);
            new GlideFightSimulation(c, player).run();
            evidence = checks.glideAimEvidence();
            judged = checks.judged(CheckType.AIM_R);
        }
    }

    private static Fight[] fights(int count, double seconds, Consumer<Config> as) {
        return IntStream.range(0, count).parallel().mapToObj(seed -> {
            Config c = new Config();
            c.seed = seed;
            c.seconds = seconds;
            c.protocol = RELEASES[seed % RELEASES.length];
            c.fps = FPS[seed % FPS.length];
            c.aim = HumanHand.CORPUS[seed % HumanHand.CORPUS.length];
            as.accept(c);
            return new Fight(c);
        }).toArray(Fight[]::new);
    }

    /** None of them is ever halfway to a report. */
    private static void clean(String name, Consumer<Config> as) {
        Fight[] fights = fights(20, 300D, as);
        double most = Arrays.stream(fights).mapToDouble(f -> f.evidence).max().orElse(0D);
        assertEquals(0, Arrays.stream(fights).mapToInt(f -> f.reports).sum(), name);
        assertTrue(most < 7D, name + ": " + most);
        assertTrue(Arrays.stream(fights).mapToLong(f -> f.judged).sum() > 10_000L, name);
    }

    private static void caught(String name, Consumer<Module> as) {
        Fight[] fights = fights(15, 120D, c -> {
            c.module = new Module();
            as.accept(c.module);
        });
        long confirmed = Arrays.stream(fights).filter(f -> f.confirmed).count();
        assertEquals(fights.length, confirmed, name);
    }

    @Test
    void handsAreClean() {
        clean("any hand", c -> { });
        clean("any hand that aims ahead", c -> {
            c.follows = 1D;
            c.lead = 1D + c.seed % 3;
        });
        clean("on a bad connection", c -> {
            c.oneWay = 60D;
            c.jitter = 20D;
            c.hitches = 1D;
        });
    }

    @Test
    void theBestHandsAreClean() {
        clean("best", c -> {
            c.aim = BEST;
            c.follows = 1D;
            c.lead = c.seed % 4;
        });
        clean("better than anybody", c -> {
            c.aim = BEYOND;
            c.follows = 1D;
            c.lead = 1D;
        });
    }

    /** A hand can follow a steady turn without seeing anything new. */
    @Test
    void steadyCirclesAndPlayersOnFootAreClean() {
        clean("round and round", c -> {
            c.aim = c.seed % 2 == 0L ? BEST : BEYOND;
            c.follows = 1D;
            c.lead = c.seed % 3;
            c.circles = 1D + c.seed % 8;
        });
        clean("on foot", c -> {
            c.aim = c.seed % 2 == 0L ? BEST : HumanHand.CORPUS[(int) c.seed % HumanHand.CORPUS.length];
            c.follows = 1D;
            c.walks = true;
        });
    }

    @Test
    void modulesAreCaught() {
        caught("exact", m -> { });
        caught("after the own move, in counts of the mouse", m -> {
            m.late = true;
            m.counts = true;
        });
        caught("ahead of it, with noise, from the feet", m -> {
            m.leadMin = 1.8D;
            m.leadMax = 2D;
            m.noise = 0.2D;
            m.feet = true;
        });
        caught("ahead of it, no faster than 30 degrees a tick", m -> {
            m.leadMin = 3D;
            m.leadMax = 3D;
            m.most = 30D;
        });
    }

    @Test
    void modulesAreCaughtRoundAPlayerOnFoot() {
        Fight[] fights = fights(15, 120D, c -> {
            c.module = new Module();
            c.walks = true;
        });
        assertTrue(Arrays.stream(fights).allMatch(f -> f.confirmed));
    }
}
