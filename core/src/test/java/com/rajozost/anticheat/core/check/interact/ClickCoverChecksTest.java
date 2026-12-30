package com.rajozost.anticheat.core.check.interact;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sight.Occluders;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * InteractB on a modern server: in a fight with a bystander, the client clicks and digs blocks along its look. Vanilla
 * does so only where nobody it shows is nearer.
 */
class ClickCoverChecksTest {

    private static final double[][] NETWORK_PROFILES = {{0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200}};
    private static final int[][] RELEASES = {{Protocols.V1_20, Protocols.V1_20}, {Protocols.V1_20_5, Protocols.V1_20_5},
            {Protocols.V1_21_11, Protocols.V1_20_3}, {Protocols.V1_20_5, Protocols.V1_21_11},
            {Protocols.V1_21_11, Protocols.V1_21_11}, {Protocols.V26_4, Protocols.V26_4}};

    private static final class Run {
        final List<Violation> raised = new ArrayList<>();
        ClickCoverChecks checks;
        VanillaCombatSimulation sim;
    }

    private static Run run(int[] on, double[] net, long seed, boolean cheat, boolean digs) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.protocol = on[0];
        cfg.serverProtocol = on[1];
        cfg.tickEnd = Protocols.sendsTickEnd(on[0]);
        cfg.postTransaction = true;
        cfg.seed = seed * 7919 + (long) net[0] + 31L * on[0];
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1500;
        cfg.throughWalls = cheat;
        cfg.blockChance = 0.3;
        cfg.digShare = digs ? 1.0 : 0.0;
        cfg.poseChance = seed % 2 == 0 ? 0.03 : 0.0;
        cfg.attributeChance = seed % 2 == 0 ? 0.03 : 0.0;
        cfg.moveAccel = seed % 3 == 0 ? cfg.moveAccel : 0;
        cfg.bystander = new double[]{0.9, 0.6};
        Run r = new Run();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        r.checks = new ClickCoverChecks(CheckConfig::defaults, r.raised::add, Occluders.PACKETS_ONLY);
        ctx.addListeners(r.checks);
        r.sim = new VanillaCombatSimulation(cfg);
        r.sim.run(ctx);
        return r;
    }

    @Test
    void onlyClicksThroughPlayersFail() {
        for (int[] on : RELEASES) {
            for (boolean digs : new boolean[] {false, true}) {
                judge(on, digs);
            }
        }
    }

    private static void judge(int[] on, boolean digs) {
        String where = Protocols.name(on[0]) + " on " + Protocols.name(on[1]) + (digs ? ", digs" : ", clicks");
        long judged = 0;
        long through = 0;
        long failed = 0;
        long passed = 0;
        int confirmed = 0;
        int runs = 0;
        for (double[] net : NETWORK_PROFILES) {
            for (long seed = 1; seed <= 6; seed++) {
                Run r = run(on, net, seed, false, digs);
                judged += r.checks.judged();
                assertEquals(0L, r.checks.failures(), where + " at " + net[0] + "/" + net[1] + " ms, seed " + seed
                        + ": " + r.raised);
                Run cheat = run(on, net, seed, true, digs);
                through += cheat.sim.blocksThrough();
                failed += cheat.checks.failures();
                passed += cheat.checks.judged() - cheat.checks.failures();
                confirmed += cheat.checks.violations() > 0L ? 1 : 0;
                runs++;
            }
        }
        System.out.printf("%s: %d judged; through somebody %d, failed %d, passed %d, confirmed %d of %d%n", where, judged,
                through, failed, passed, confirmed, runs);
        assertTrue(judged > (digs ? 1000 : 100), where + ": judged " + judged);
        assertTrue(failed > (digs ? 0.1D : 0.4D) * through && confirmed > 0.9D * runs, where + ": failed " + failed
                + " of " + through + ", confirmed " + confirmed + " of " + runs);
    }
}
