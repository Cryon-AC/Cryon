package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.scaffold.EdgeSneakChecks;
import com.rajozost.anticheat.core.sim.BridgeSimulation;
import com.rajozost.anticheat.core.sim.BridgeSimulation.Technique;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ScaffoldJ on the bridging simulator: hands that time their own sneak, also as late as they dare, against a module
 * that presses it. {@code -Dedge.seeds=<n>} runs more seeds of 5 minutes each and prints every row.
 */
class EdgeSneakSimulationTest {

    private static final int SEEDS = Integer.getInteger("edge.seeds", 6);
    private static final int TICKS = 6_000;

    /** Judged bridge blocks, those timed like a module, confirmed failures, blocks placed, falls. */
    static long[] run(long seed, Technique t, Consumer<BridgeSimulation> knobs) {
        CheckConfig cfg = CheckConfig.defaults();
        int[] confirmed = new int[1];
        EdgeSneakChecks check = new EdgeSneakChecks(() -> cfg, v -> confirmed[0] += v.confirmed ? 1 : 0);
        PlayerContext ctx = new PlayerContext(new UUID(0, seed), "sim");
        ctx.addListeners(check);
        BridgeSimulation sim = new BridgeSimulation(seed, TICKS, t, ctx);
        knobs.accept(sim);
        sim.run();
        return new long[]{check.judged(), check.timed(), confirmed[0], sim.placed, sim.falls};
    }

    @Test
    void handsThatTimeTheirOwnSneakAreNotConfirmed() {
        assertEquals(0L, row("ninja", Technique.NINJA, s -> { })[0]);
        assertEquals(0L, row("speed", Technique.SPEED, s -> { })[0]);
        // The key pressed once the feet are this far past the edge, give or take 25 and 37 ms at walking speed.
        for (Technique t : new Technique[]{Technique.NINJA, Technique.SPEED}) {
            for (double at : new double[]{-0.1D, -0.05D, 0.05D}) {
                for (double sd : new double[]{0.1D, 0.15D}) {
                    assertEquals(0L, row(t + " late " + at + " sd " + sd, t, s -> {
                        s.lateSneak = at;
                        s.lateSneakSd = sd;
                    })[0]);
                }
            }
        }
    }

    @Test
    void sneakPressedByAModuleIsConfirmed() {
        for (Technique t : new Technique[]{Technique.NINJA, Technique.SPEED}) {
            assertEquals(SEEDS, row(t + " module", t, s -> s.eagle = true)[1]);
            assertEquals(SEEDS, row(t + " module on 97 % of the edges", t, s -> s.eagleShare = 0.97D)[1]);
        }
        assertTrue(row("module on half of the edges", Technique.NINJA, s -> s.eagleShare = 0.5D)[0] == 0L);
    }

    /** Confirmed failures and the seeds with one, over {@link #SEEDS} seeds. */
    private static long[] row(String name, Technique t, Consumer<BridgeSimulation> knobs) {
        long judged = 0;
        long timed = 0;
        long confirmed = 0;
        long placed = 0;
        long falls = 0;
        long seeds = 0;
        for (long seed = 1; seed <= SEEDS; seed++) {
            long[] r = run(seed, t, knobs);
            judged += r[0];
            timed += r[1];
            confirmed += r[2];
            placed += r[3];
            falls += r[4];
            seeds += r[2] > 0 ? 1 : 0;
        }
        System.out.printf("EDGE %-36s placed %6d falls %5d judged %6d timed %6d (%.3f) confirmed %5d on %d/%d%n",
                name, placed, falls, judged, timed, judged == 0 ? 0.0D : (double) timed / judged, confirmed, seeds,
                SEEDS);
        return new long[]{confirmed, seeds};
    }
}
