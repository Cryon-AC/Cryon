package com.rajozost.anticheat.core.check.scaffold;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.sim.AnchorSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation;
import com.rajozost.anticheat.core.sim.CrystalSimulation.Aura;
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

/** ScaffoldD and ScaffoldI on a modern server, on the clicks of crystal and anchor fights. */
class SilentClickChecksTest {

    private static final int[] VERSIONS = {Protocols.V1_12, Protocols.V1_16_2, Protocols.V1_20, Protocols.V1_21,
            Protocols.V1_21_2, Protocols.V1_21_5, Protocols.V1_21_11};

    private static SilentClickChecks crystals(int seed, Consumer<CrystalSimulation.Config> tweak) {
        Random r = new Random(seed);
        CrystalSimulation.Config c = new CrystalSimulation.Config();
        c.seed = seed;
        c.oneWay = 5D + r.nextInt(90);
        c.jitter = new double[]{0.3D, 1.5D, 4D, 8D}[r.nextInt(4)];
        c.fps = new double[]{30D, 60D, 60D, 100D, 144D, 240D}[r.nextInt(6)];
        c.cps = 6D + r.nextDouble() * 8D;
        c.spread = 6D + r.nextDouble() * 25D;
        c.protocol = VERSIONS[seed % VERSIONS.length];
        tweak.accept(c);
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
        SilentClickChecks checks = new SilentClickChecks(CheckConfig::defaults, v -> { });
        ctx.addListeners(checks);
        new CrystalSimulation(c, ctx).run();
        return checks;
    }

    private static List<SilentClickChecks> fights(int runs, Consumer<CrystalSimulation.Config> tweak) {
        return IntStream.range(0, runs).parallel().mapToObj(seed -> crystals(seed, tweak)).collect(Collectors.toList());
    }

    private static long confirmed(List<SilentClickChecks> fights, CheckType type) {
        return fights.stream().filter(f -> f.violations(type) > 0).count();
    }

    /** Hands that flick from block to block and back up to three times a second, down to 8 frames per second. */
    @Test
    void handsThatFlickNeverFlag() {
        double[] rates = {8D, 12D, 17D, 25D, 40D, 60D, 144D};
        List<SilentClickChecks> fights = fights(49, c -> {
            c.human = HumanHand.CORPUS[(int) (c.seed % HumanHand.CORPUS.length)];
            c.fps = rates[(int) (c.seed / 7L)];
            c.flicks = c.seed % 3L == 0L ? 0.15D : 0.03D;
            c.explosionFrame = c.seed % 2L == 0L ? 6D : 30D;
        });
        assertEquals(0L, confirmed(fights, CheckType.SCAFFOLD_D));
        assertEquals(0L, confirmed(fights, CheckType.SCAFFOLD_I));
        long judged = fights.stream().mapToLong(f -> f.judged(CheckType.SCAFFOLD_D)).sum();
        long failed = fights.stream().mapToLong(f -> f.failures(CheckType.SCAFFOLD_D)).sum();
        assertTrue(judged > 10_000L, "judged " + judged);
        assertTrue(failed < judged / 3_000L, failed + " of " + judged);
        assertEquals(0L, fights.stream().mapToLong(f -> f.failures(CheckType.SCAFFOLD_I)).sum());
        assertEquals(0L, fights.stream().mapToLong(f -> f.failures(CheckType.SCAFFOLD_E)).sum());
        long moved = fights.stream().mapToLong(f -> f.judged(CheckType.SCAFFOLD_E)).sum();
        assertTrue(moved > 1_000L, "aim moved for " + moved);
    }

    /** Slower than a hand and never at the middle, but turned to each block for the click only (held: see below). */
    @Test
    void crystalAurasAreCaught() {
        for (int hold = 0; hold < 3; hold++) {
            int held = hold;
            assertEquals(14L, confirmed(fights(14, c -> {
                c.aura = Aura.FULL;
                c.aimError = 1D;
                c.hold = held;
                c.late = c.seed % 2L == 0L;
                c.hitDelayMin = 8;
                c.hitDelayMax = 20;
                c.placeDelayMin = 8;
                c.placeDelayMax = 20;
                c.protocol = held < 2 ? c.protocol : VERSIONS[4 + (int) (c.seed % 3L)];
            }), CheckType.SCAFFOLD_D), "held " + hold);
        }
    }

    /**
     * Held up to 4 ticks. A client that sends nothing in the ticks that hold the look may have run them in one slow
     * frame, as a flicking hand's: those versions hand the look back at once here.
     */
    @Test
    void anchorAurasAreCaught() {
        for (int seed = 0; seed < 16; seed++) {
            AnchorSimulation.Config c = new AnchorSimulation.Config();
            c.seed = seed;
            c.protocol = VERSIONS[1 + seed % 6];
            c.delayMin = 6;
            c.delayMax = 16;
            c.turns = 1D;
            c.hold = Protocols.sendsTickEnd(c.protocol) ? seed % 5 : 0;
            PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "t");
            SilentClickChecks checks = new SilentClickChecks(CheckConfig::defaults, v -> { });
            ctx.addListeners(checks);
            new AnchorSimulation(c, ctx).run();
            assertTrue(checks.violations(CheckType.SCAFFOLD_D) > 0, "hold " + c.hold + " on " + c.protocol + ": "
                    + checks.failures(CheckType.SCAFFOLD_D) + " of " + checks.judged(CheckType.SCAFFOLD_D));
        }
    }
}
