package com.rajozost.anticheat.core.check.crystalaura;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Aura;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Hand;
import com.rajozost.anticheat.core.sim.HumanHand;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** CrystalAuraA and B on {@link CrystalSimulation}: fights of 5 minutes on lines and frame rates of every kind. */
class CrystalAuraChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_9, Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_20,
            Protocols.V1_21, Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11};

    private static final class Result {
        private int seed;
        private int hits;
        private long judged;
        private int failures;
        private boolean confirmed;
        /** Hits that followed the crystal, and that did not. */
        private long followed;
        private long against;
        private String last = "";
    }

    private static List<Result> fights(int runs, Consumer<CrystalSimulation.Config> tweak) {
        return IntStream.range(0, runs).parallel().mapToObj(seed -> {
            Random r = new Random(seed);
            CrystalSimulation.Config c = new CrystalSimulation.Config();
            c.seed = seed;
            c.oneWay = 5D + r.nextInt(90);
            c.jitter = new double[]{0.3D, 1.5D, 4D, 8D}[r.nextInt(4)];
            c.fps = new double[]{30D, 60D, 60D, 100D, 144D, 240D}[r.nextInt(6)];
            c.frameSpread = r.nextInt(3) * 0.1D;
            c.cps = 6D + r.nextDouble() * 8D;
            c.spread = 6D + r.nextDouble() * 25D;
            tweak.accept(c);
            return fight(c);
        }).collect(Collectors.toList());
    }

    private static Result fight(CrystalSimulation.Config c) {
        Result result = new Result();
        result.seed = (int) c.seed;
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        CrystalAuraChecks checks = new CrystalAuraChecks(CheckConfig::defaults, v -> {
            result.failures++;
            result.last = v.detail;
            assertEquals(CheckType.CRYSTALAURA_A, v.check);
            result.confirmed |= v.confirmed;
        });
        ctx.addListeners(checks);
        CrystalSimulation sim = new CrystalSimulation(c, ctx);
        sim.run();
        result.hits = sim.hits;
        result.judged = checks.judged(true) + checks.judged(false);
        result.followed = checks.followed(true);
        result.against = checks.against(true);
        return result;
    }

    private static void legit(int runs, Consumer<CrystalSimulation.Config> tweak) {
        long judged = 0L;
        for (Result f : fights(runs, tweak)) {
            assertEquals(0, f.failures, "seed " + f.seed + ": " + f.last);
            judged += f.judged;
        }
        assertTrue(judged > runs * 100L, "judged " + judged);
    }

    private static long confirmed(List<Result> fights) {
        return fights.stream().filter(f -> f.confirmed).count();
    }

    @Test
    void handsOfEveryKindNeverFlag() {
        legit(40, c -> {
            c.hand = Hand.values()[(int) (c.seed % Hand.values().length)];
            c.protocol = VERSIONS[(int) (c.seed % VERSIONS.length)];
            c.proxy = c.seed % 3 == 0;
        });
    }

    /** What the hand and the network share: long frames, frames an explosion costs, a ping the hand follows. */
    @Test
    void steadyHandsWithLowFrameRatesNeverFlag() {
        legit(24, c -> {
            c.spread = 6D;
            c.fps = new double[]{20D, 25D, 30D}[(int) (c.seed % 3)];
            c.explosionFrame = 40D;
        });
    }

    @Test
    void handsThatFollowTheirPingNeverFlag() {
        legit(24, c -> {
            c.hand = c.seed % 2 == 0 ? Hand.TRACK : Hand.RHYTHM;
            c.spread = 6D;
            c.swing = 20D + 10D * (c.seed % 8);
            c.swingSeconds = 1D + c.seed % 3;
        });
    }

    /** Hits to a beat that never drifts, off by 12 ms, slower than a module's pace has to be to count. */
    @Test
    void drummersNeverFlag() {
        legit(24, c -> {
            c.hand = Hand.BEAT;
            c.cps = 1.7D + c.seed % 8 * 0.2D;
            c.spread = 12D;
        });
    }

    /** The hand aims and places, the module hits what it sees, but never sooner than half a second after its last hit. */
    @Test
    void aurasWithAPaceOfTheirOwnAreCaught() {
        List<Result> fights = fights(12, c -> {
            c.aura = Aura.BREAK;
            c.rotate = false;
            c.hitEvery = 10;
            c.ticks = 12_000;
            c.jitter = 1.5D;
            c.protocol = c.seed % 2 == 0 ? Protocols.V1_21_11 : Protocols.V1_20;
        });
        assertTrue(confirmed(fights) >= 9, "caught " + confirmed(fights) + " of 12");
    }

    @Test
    void aurasWithoutDelayAreCaught() {
        assertEquals(12, confirmed(fights(12, c -> c.aura = Aura.FULL)));
    }

    @Test
    void aurasWithRandomDelaysAreCaught() {
        assertEquals(12, confirmed(fights(12, c -> {
            c.aura = Aura.FULL;
            c.hitDelayMax = 1;
            c.placeDelayMax = 1;
        })));
    }

    /** Slower than a hand, so what it sees and when says nothing; it turns to the middle of every crystal. */
    @Test
    void slowAurasAreCaughtByTheirAim() {
        assertEquals(12, confirmed(fights(12, c -> {
            c.aura = Aura.FULL;
            c.hitDelayMin = 4;
            c.hitDelayMax = 12;
            c.placeDelayMin = 4;
            c.placeDelayMax = 12;
            c.mouseStep = c.seed % 2 * 0.15D;
            c.late = c.seed % 4 > 1;
        })));
    }

    /** Real hands on the mouse, that flick from block to block. */
    @Test
    void aimingHandsNeverFlag() {
        legit(42, c -> {
            c.human = HumanHand.CORPUS[(int) (c.seed % HumanHand.CORPUS.length)];
            c.flicks = c.seed % 3 * 0.02D;
            c.aimSpread = 0.05D + c.seed % 4 * 0.05D;
        });
    }

    /** The hand places and aims, the module hits what is under the crosshair. */
    @Test
    void crystalTriggerbotsAreCaught() {
        List<Result> fights = fights(12, c -> {
            c.aura = Aura.BREAK;
            c.rotate = false;
            c.protocol = c.seed % 2 == 0 ? Protocols.V1_21_11 : Protocols.V1_20;
        });
        long followed = 0L;
        long against = 0L;
        int caught = 0;
        for (Result f : fights) {
            followed += f.followed;
            against += f.against;
            caught += f.confirmed ? 1 : 0;
        }
        assertTrue(caught >= 8, "caught " + caught + " of 12");
        assertTrue(followed > 20L * against, followed + " followed, " + against + " against");
    }
}
