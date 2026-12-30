package com.rajozost.anticheat.core.sim;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ground truth for a modern server (1.20+): the simulated client of each release fights a player whose moves come in
 * 1/4096 blocks and whose position syncs come in blocks, and who changes pose and scale, while the attacker's own scale
 * and reach change too. The core reconstructs every attack from the wire log.
 */
class ModernServerCombatTest {

    private static final double[][] NETWORK_PROFILES = {
            {0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200},
    };
    /** 1.20.1, 1.20.4, 1.20.5, 1.21, 1.21.2, 1.21.4, 1.21.5, 1.21.7, 1.21.9, 1.21.11, 26.1, 26.2, 26.3, 26.4. */
    private static final int[] RELEASES = {763, 765, 766, 767, 768, 769, 770, 772, 773, 774, 775, 776, 777, 778};

    private static VanillaCombatSimulation.Config config(int protocol, double[] net, long seed) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.protocol = protocol;
        cfg.serverProtocol = protocol;
        cfg.tickEnd = Protocols.sendsTickEnd(protocol);
        cfg.seed = 7919L * protocol + 31L * (long) net[0] + seed;
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1200;
        cfg.targetSpeed = (seed & 1) == 0 ? 0.22 : 0.012;
        cfg.teleportChance = 0.12;
        cfg.rotationChance = 0.35;
        return cfg;
    }

    private static void run(VanillaCombatSimulation.Config cfg, Consumer<AttackResult> sink) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        ctx.addAttackListener((player, attack) -> sink.accept(attack));
        new VanillaCombatSimulation(cfg).run(ctx);
    }

    /** What the server gets of the hits ({@code mitigation.validate-hits}): every one of an honest player. */
    private static void reachesTheServer(AttackResult r, String at) {
        assertEquals(HitValidator.ALLOW, HitValidator.verdict(CheckConfig.defaults(), r), at + "refused, " + r.status);
    }

    /** No legitimate hit of any release is out of its reach or off the box, and only the attacker's state is unknown. */
    @Test
    void everyReleaseIsJudgedOnWhatTheServerSent() {
        for (int protocol : RELEASES) {
            int[] judged = {0};
            Map<AttackResult.Status, Integer> statuses = new EnumMap<>(AttackResult.Status.class);
            for (double[] net : NETWORK_PROFILES) {
                for (int seed = 0; seed < 4; seed++) {
                    VanillaCombatSimulation.Config cfg = config(protocol, net, seed);
                    if (seed >= 2) {
                        cfg.poseChance = 0.1;
                        cfg.attributeChance = cfg.serverProtocol >= Protocols.V1_20_5 ? 0.1 : 0;
                    }
                    String at = protocol + " net " + net[0] + "/" + net[1] + " seed " + seed + " ";
                    run(cfg, r -> {
                        statuses.merge(r.status, 1, Integer::sum);
                        reachesTheServer(r, at);
                        if (r.status != AttackResult.Status.OK) {
                            return;
                        }
                        judged[0]++;
                        assertTrue(r.minRayDistance <= r.reachLimit, at + "ray " + r.minRayDistance + " > " + r.reachLimit);
                        assertTrue(r.minPointDistance <= r.reachLimit,
                                at + "point " + r.minPointDistance + " > " + r.reachLimit);
                        assertEquals(0.0, r.requiredExpansion, at + "expansion");
                    });
                }
            }
            System.out.printf("modern server %d: %d judged %s%n", protocol, judged[0], statuses);
            int attacker = statuses.getOrDefault(AttackResult.Status.NO_ATTACKER_STATE, 0)
                    + statuses.getOrDefault(AttackResult.Status.NOT_ON_CLIENT, 0);
            assertEquals(judged[0] + attacker, statuses.values().stream().mapToInt(Integer::intValue).sum(),
                    protocol + ": every attack judged " + statuses);
            assertTrue(judged[0] > 2_000, protocol + ": " + statuses);
        }
    }

    /** Where the client shows the target is one of the model's branches, to the last bits. */
    @Test
    void everyReleaseShowsTheTargetInsideABranch() {
        for (int protocol : RELEASES) {
            int[] ticks = {0};
            double widest = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (int seed = 0; seed < 2; seed++) {
                    VanillaCombatSimulation.Config cfg = config(protocol, net, 1000 + seed);
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    List<double[]> shown = sim.recordShownTarget();
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    String at = protocol + " net " + net[0] + "/" + net[1] + " seed " + seed + " tick ";
                    int[] tick = {0, 0};
                    double[] sum = {0};
                    ctx.addTickListener((player, nanos) -> {
                        double[] s = tick[0] < shown.size() ? shown.get(tick[0]++) : null;
                        TrackedPlayer t = player.entities().get(42);
                        if (s == null || s[3] == 0 || t == null
                                || !t.spawnedOnClient(player.latency().ackedSequence())) {
                            return;
                        }
                        assertTrue(!t.degraded(), at + tick[0] + " degraded");
                        double best = Double.POSITIVE_INFINITY;
                        for (int b = 0; b < t.branchCount(); b++) {
                            double dx = t.branchX(b) - s[0];
                            double dy = t.branchY(b) - s[1];
                            double dz = t.branchZ(b) - s[2];
                            best = Math.min(best, Math.sqrt(dx * dx + dy * dy + dz * dz) - t.branchRadius(b));
                        }
                        assertTrue(best <= 2e-9, at + tick[0] + " outside by " + best);
                        tick[1]++;
                        sum[0] += t.maxRadius();
                    });
                    sim.run(ctx);
                    ticks[0] += tick[1];
                    double radius = sum[0] / Math.max(1, tick[1]);
                    widest = Math.max(widest, radius);
                    double limit = (Protocols.skipsTicks(protocol, cfg.tickEnd) ? 0.05 : 0.01) * (net[1] <= 40 ? 1 : 6);
                    assertTrue(radius < limit, at + "mean radius " + radius);
                }
            }
            System.out.printf("modern server %d: %d ticks inside a branch, worst mean radius %.4f%n", protocol, ticks[0],
                    widest);
            assertTrue(ticks[0] > 12_000, protocol + ": " + ticks[0]);
        }
    }

    /**
     * A client of another release than its server (ViaVersion or ViaBackwards between them, which pass positions, poses
     * and attributes on as they are): no legitimate hit fails either.
     */
    @Test
    void aClientOfAnotherReleaseIsJudgedByItsOwnRules() {
        int[] judged = {0};
        for (int server : new int[]{763, 765, 766, 767, 768, 774, 776, 777, 778}) {
            for (int protocol : new int[]{763, 764, 765, 766, 767, 768, 770, 774, 776, 777, 778}) {
                if (protocol == server) {
                    continue;
                }
                for (double[] net : new double[][]{{20, 5}, {150, 40}, {80, 200}}) {
                    VanillaCombatSimulation.Config cfg = config(protocol, net, server);
                    cfg.serverProtocol = server;
                    cfg.tickEnd = Protocols.sendsTickEnd(protocol) && Protocols.sendsTickEnd(server);
                    cfg.poseChance = 0.1;
                    cfg.attributeChance = cfg.serverProtocol >= Protocols.V1_20_5 ? 0.1 : 0;
                    String at = protocol + " on " + server + " net " + net[0] + "/" + net[1] + " ";
                    run(cfg, r -> {
                        reachesTheServer(r, at);
                        if (r.status == AttackResult.Status.OK) {
                            judged[0]++;
                            assertTrue(r.minRayDistance <= r.reachLimit, at + "ray " + r.minRayDistance + " > " + r.reachLimit);
                            assertEquals(0.0, r.requiredExpansion, at + "expansion");
                        }
                    });
                }
            }
        }
        System.out.printf("clients of another release: %d judged%n", judged[0]);
        assertTrue(judged[0] > 20_000, "judged " + judged[0]);
    }

    /** Hits from 3.15 to 3.3 are measured beyond the limit as often as on a 1.8 server (86 to 88 %, there 74 to 92 %). */
    @Test
    void aLongerReachShows() {
        for (int[] server : new int[][]{{767, 767}, {774, 774}, {777, 777}, {778, 777}, {778, 778}}) {
            int protocol = server[0];
            int[] hits = {0, 0};
            for (double[] net : new double[][]{{20, 5}, {60, 20}, {150, 40}}) {
                VanillaCombatSimulation.Config cfg = config(protocol, net, 5000);
                cfg.serverProtocol = server[1];
                cfg.holdsItem = false;
                cfg.ticks = 8000;
                cfg.reach = 3.3;
                cfg.minHitDistance = 3.15;
                run(cfg, r -> {
                    if (r.status == AttackResult.Status.OK) {
                        hits[0]++;
                        if (r.minRayDistance > r.reachLimit) {
                            hits[1]++;
                        }
                    }
                });
            }
            System.out.printf("%d on a server of %d: %d of %d hits from beyond 3.15 measured beyond 3.0%n", protocol,
                    server[1], hits[1], hits[0]);
            assertTrue(hits[0] > 100 && hits[1] >= 0.8 * hits[0], protocol + ": " + hits[1] + " of " + hits[0]);
        }
    }

    private static VanillaCombatSimulation.Config spearSwap(int protocol, double[] net, int seed) {
        VanillaCombatSimulation.Config cfg = config(protocol, net, 9000 + seed);
        cfg.serverProtocol = Math.min(protocol, 776); // 26.3+ servers send moves of their own, not simulated here
        cfg.spearSwapChance = 0.25;
        cfg.clickChance = 0.3;
        if ((seed & 1) != 0) {
            cfg.moveAccel = 0.13; // sprinting
        }
        if (seed >= 2) {
            cfg.poseChance = 0.1;
            cfg.attributeChance = cfg.serverProtocol >= Protocols.V1_20_5 ? 0.1 : 0;
        }
        return cfg;
    }

    /**
     * A spear in the hand, the key of another weapon and the click in one tick: the attack hits what the spear aimed at,
     * from beyond the reach. No such hit fails, and the other hits stay on the reach.
     */
    @Test
    void aSpearChangedInTheClickHitsFromItsOwnRange() {
        for (int protocol : new int[]{774, 775, 776, 777, 778}) {
            int[] judged = {0};
            long hits = 0;
            double farthest = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (int seed = 0; seed < 4; seed++) {
                    String at = protocol + " net " + net[0] + "/" + net[1] + " seed " + seed + " ";
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    ctx.addAttackListener((player, r) -> {
                        double excess = player.lastAttackPointExcess();
                        assertTrue(Double.isNaN(excess) || excess <= 0.0, at + "at arrival " + excess);
                        reachesTheServer(r, at);
                        if (r.status == AttackResult.Status.OK) {
                            judged[0]++;
                            assertTrue(r.minRayDistance <= r.reachLimit, at + "ray " + r.minRayDistance + " > " + r.reachLimit);
                            assertTrue(r.minPointDistance <= r.reachLimit,
                                    at + "point " + r.minPointDistance + " > " + r.reachLimit);
                            assertEquals(0.0, r.requiredExpansion, at + "expansion");
                        }
                    });
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(spearSwap(protocol, net, seed));
                    sim.run(ctx);
                    hits += sim.spearHits();
                    farthest = Math.max(farthest, sim.farthestSpearHit());
                }
            }
            System.out.printf("spear changed in the click, %d: %d judged, %d hits of the spear's range, the farthest %.3f%n",
                    protocol, judged[0], hits, farthest);
            assertTrue(hits > 2_000 && farthest > 4.4, protocol + ": " + hits + " hits, farthest " + farthest);
        }
    }

    /** The same change with a ray a block longer: what lies beyond the spear's range is measured beyond the reach. */
    @Test
    void aLongerSpearShows() {
        int[] hits = {0, 0};
        for (double[] net : NETWORK_PROFILES) {
            for (int seed = 0; seed < 4; seed++) {
                VanillaCombatSimulation.Config cfg = spearSwap(774, net, seed);
                cfg.clickChance = 0;
                cfg.attributeChance = 0;
                cfg.ticks = 5000;
                cfg.spearExcess = 1.0;
                cfg.minHitDistance = 4.85;
                run(cfg, r -> {
                    if (r.status == AttackResult.Status.OK) {
                        hits[0]++;
                        if (r.minRayDistance > r.reachLimit) {
                            hits[1]++;
                        }
                    }
                });
            }
        }
        System.out.printf("%d of %d hits from beyond 4.85 measured beyond the spear's range%n", hits[1], hits[0]);
        assertTrue(hits[0] > 50 && hits[1] >= 0.8 * hits[0], hits[1] + " of " + hits[0]);
    }
}
