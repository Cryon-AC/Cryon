package com.rajozost.anticheat.core.check.wall;

import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.sight.RayShapes;
import com.rajozost.anticheat.core.sim.VanillaCombatSimulation;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.geometry.Intersections;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Wall family on every release (1.8.9 as the reference, 1.9-1.21 through ViaVersion): fights among random blocks
 * and beside a sneaking bystander, on six network profiles. A client that picks as its release does (blocks and other
 * players first, its own eye, border and look formula) fails none of the checks; one that attacks through them is
 * caught.
 */
class ViaWallFightTest {

    private static final double[][] NETWORK_PROFILES = {{0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200}};
    private static final int[] RELEASES = {47, 107, 316, 340, 404, 498, 754, 763, 767, 769, 774};

    /** What stands around: stone, and the shapes that differ between releases. */
    private static final int[] STATES = {ShapedWorld.STONE, ShapedWorld.STONE, 85 << 4, 85 << 4, 113 << 4, 101 << 4,
            102 << 4, 160 << 4 | 3, 139 << 4, 107 << 4, 107 << 4 | 1, 53 << 4, 53 << 4 | 1, 53 << 4 | 2, 53 << 4 | 7,
            44 << 4, 44 << 4 | 8, 30 << 4, 31 << 4 | 1, 37 << 4, 81 << 4, 26 << 4, 145 << 4, 145 << 4 | 1, 118 << 4,
            154 << 4, 106 << 4 | 5, 106 << 4 | 1, 6 << 4, 59 << 4 | 7, 20 << 4, 120 << 4, 111 << 4, 65 << 4 | 3};

    private static final class Run {
        final List<Violation> raised = new ArrayList<>();
        WallChecks walls;
        EntityWallChecks players;
        int attacks;

        long failures() {
            return walls.failures() + walls.failures(CheckType.WALL_C) + walls.failures(CheckType.WALL_D) + players.failures()
                    + players.aimedFailures();
        }
    }

    private static ShapedWorld rubble(int protocol, int links, long seed, double density) {
        ShapedWorld world = new ShapedWorld();
        world.protocol = protocol;
        world.links = links;
        Random random = new Random(seed);
        for (int x = -24; x < 24; x++) {
            for (int z = -24; z < 24; z++) {
                if (random.nextDouble() >= density) {
                    continue;
                }
                // Mostly two high and in short rows, as fences and walls are built.
                int state = STATES[random.nextInt(STATES.length)];
                int length = 1 + random.nextInt(3);
                boolean alongX = random.nextBoolean();
                for (int i = 0; i < length; i++) {
                    for (int y = 64; y < 65 + random.nextInt(3); y++) {
                        world.set(alongX ? x + i : x, y, alongX ? z : z + i, state);
                    }
                }
            }
        }
        return world;
    }

    /** Where the client's own block trace stops in the shapes the checks count on (the real ones only hide more). */
    private static double stop(ShapedWorld world, double ex, double ey, double ez, double lx, double ly, double lz) {
        double best = Double.POSITIVE_INFINITY;
        Aabb box = new Aabb();
        for (int x = (int) Math.floor(ex - 4); x <= ex + 4; x++) {
            for (int z = (int) Math.floor(ez - 4); z <= ez + 4; z++) {
                for (int y = 63; y <= 67; y++) {
                    int state = world.state(x, y, z);
                    if (state == 0) {
                        continue;
                    }
                    double[] b = state == ShapedWorld.STONE ? new double[]{0, 0, 0, 1, 1, 1}
                            : RayShapes.boxes(world.shapeAt(x, y, z));
                    for (int i = 0; i < b.length; i += 6) {
                        box.set(x + b[i], y + b[i + 1], z + b[i + 2], x + b[i + 3], y + b[i + 4], z + b[i + 5]);
                        best = Math.min(best, Intersections.rayEntryDistance(ex, ey, ez, lx, ly, lz, box));
                    }
                }
            }
        }
        return best;
    }

    private static Run run(int protocol, int links, double[] net, long seed, boolean cheat, boolean blocks) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.protocol = protocol;
        cfg.tickEnd = protocol >= Protocols.V1_21_2;
        cfg.seed = seed * 6151 + (long) net[0] + 31L * protocol;
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1500;
        cfg.throughWalls = cheat;
        if (seed % 2 == 0) {
            cfg.moveAccel = 0.13;
        }
        if (Protocols.skipsTicks(protocol, cfg.tickEnd)) {
            cfg.idleChance = 0.05;
            cfg.idleTicksMax = 12;
            cfg.stallChance = 0.005;
            cfg.stallMs = 200;
        }
        ShapedWorld world = rubble(protocol, links, cfg.seed, blocks ? 0.12 : 0.0);
        if (blocks) {
            cfg.blocks = (ex, ey, ez, lx, ly, lz) -> stop(world, ex, ey, ez, lx, ly, lz);
        } else {
            // Without a push the attacker stays about here and the target circles: the bystander is often between.
            cfg.moveAccel = 0;
            cfg.bystander = new double[]{0.9, 0.6};
            cfg.bystanderStaysLow = seed % 2 == 0;
        }
        Run r = new Run();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        r.walls = new WallChecks(CheckConfig::defaults, r.raised::add);
        r.players = new EntityWallChecks(CheckConfig::defaults, r.raised::add);
        ctx.addListeners(r.walls);
        ctx.addListeners(r.players);
        long[] mark = {0};
        ctx.addTickListener((player, nanos) -> {
            r.walls.drain(world, nanos, WallChecks.NEVER, ++mark[0], mark[0]);
        });
        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
        sim.run(ctx);
        r.attacks = sim.attacks().size();
        return r;
    }

    /** On a modern server: the target and the bystander in every pose and scale, and the player with every reach. */
    private static Run modern(int protocol, int server, double[] net, long seed, boolean cheat) {
        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
        cfg.protocol = protocol;
        cfg.serverProtocol = server;
        cfg.tickEnd = Protocols.sendsTickEnd(protocol);
        cfg.postTransaction = true;
        cfg.seed = seed * 6151 + (long) net[0] + 31L * protocol;
        cfg.baseLatencyMs = net[0];
        cfg.jitterMs = net[1];
        cfg.ticks = 1500;
        cfg.throughWalls = cheat;
        cfg.poseChance = seed % 2 == 0 ? 0.03 : 0.0;
        cfg.attributeChance = seed % 2 == 0 ? 0.03 : 0.0;
        cfg.moveAccel = 0;
        cfg.bystander = new double[]{0.9, 0.6};
        Run r = new Run();
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        r.players = new EntityWallChecks(CheckConfig::defaults, r.raised::add);
        ctx.addListeners(r.players);
        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
        sim.run(ctx);
        r.attacks = sim.attacks().size();
        return r;
    }

    @Test
    void onAModernServerOnlyAttacksThroughPlayersFail() {
        for (int[] on : new int[][]{{Protocols.V1_20_5, Protocols.V1_20_5}, {Protocols.V1_21_11, Protocols.V1_20_5},
                {Protocols.V1_20_5, Protocols.V1_21_11}, {Protocols.V1_21_11, Protocols.V1_21_11},
                {Protocols.V26_4, Protocols.V26_4}}) {
            String where = Protocols.name(on[0]) + " on " + Protocols.name(on[1]);
            long judged = 0;
            int caught = 0;
            int runs = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 6; seed++) {
                    Run r = modern(on[0], on[1], net, seed, false);
                    judged += r.players.judged() + r.players.aimedJudged();
                    assertEquals(0L, r.players.failures() + r.players.aimedFailures(), where + " at " + net[0] + "/"
                            + net[1] + " ms, seed " + seed + ": " + r.raised);
                    caught += confirmed(modern(on[0], on[1], net, seed, true)) ? 1 : 0;
                    runs++;
                }
            }
            System.out.printf("%s: WallB/E judged %d, caught %d of %d%n", where, judged, caught, runs);
            assertTrue(judged > 1500 && caught >= runs * 3 / 4, where + ": judged " + judged + ", caught " + caught
                    + " of " + runs);
        }
    }

    private static int[] links(int protocol) {
        return protocol >= Protocols.V1_13
                ? new int[]{RayShapes.LINKS_ALL, RayShapes.LINKS_DOORS, RayShapes.LINKS_NONE}
                : new int[]{RayShapes.LINKS_ALL};
    }

    @Test
    void aClientThatPicksAsItsReleaseDoesFailsNothing() {
        for (int protocol : RELEASES) {
            long judged = 0;
            long shaped = 0;
            long covers = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (int links : links(protocol)) {
                    for (long seed = 1; seed <= 2; seed++) {
                        for (boolean blocks : new boolean[]{true, false}) {
                            Run r = run(protocol, links, net, seed, false, blocks);
                            judged += r.walls.judged(CheckType.WALL_A);
                            shaped += r.walls.judged(CheckType.WALL_D);
                            covers += r.players.judged() + r.players.aimedJudged();
                            assertEquals(0L, r.failures(), Protocols.name(protocol) + " at " + net[0] + "/" + net[1]
                                    + " ms, seed " + seed + ", links " + links + ": " + r.raised);
                        }
                    }
                }
            }
            System.out.printf("%s legit: WallA judged %d, WallD %d, WallB/E %d%n", Protocols.name(protocol), judged,
                    shaped, covers);
            assertTrue(judged > 10_000 && shaped > 10_000 && covers > 1500, Protocols.name(protocol) + ": too few judged: "
                    + judged + ", " + shaped + ", " + covers);
        }
    }

    @Test
    void attacksThroughBlocksAndPlayersAreCaught() {
        for (int protocol : RELEASES) {
            int caughtBlocks = 0;
            int caughtPlayers = 0;
            int runs = 0;
            long walls = 0;
            long shapes = 0;
            long players = 0;
            long attacks = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 2; seed++) {
                    Run r = run(protocol, RayShapes.LINKS_ALL, net, seed, true, true);
                    attacks += r.attacks;
                    walls += r.walls.failures() + r.walls.failures(CheckType.WALL_C);
                    shapes += r.walls.failures(CheckType.WALL_D);
                    caughtBlocks += confirmed(r) ? 1 : 0;
                    r = run(protocol, RayShapes.LINKS_ALL, net, seed, true, false);
                    players += r.players.failures() + r.players.aimedFailures();
                    caughtPlayers += confirmed(r) ? 1 : 0;
                    runs++;
                }
            }
            System.out.printf("%s through walls: %d attacks, WallA/C %d, WallD %d, caught %d of %d; WallB/E %d, caught %d%n",
                    Protocols.name(protocol), attacks, walls, shapes, caughtBlocks, runs, players, caughtPlayers);
            assertTrue(caughtBlocks >= runs * 2 / 3 && caughtPlayers >= runs * 3 / 4, Protocols.name(protocol) + ": caught "
                    + caughtBlocks + " and " + caughtPlayers + " of " + runs);
            assertTrue(walls > 20 && shapes > 100 && players > 100, Protocols.name(protocol) + ": too few failures: "
                    + walls + ", " + shapes + ", " + players);
        }
    }

    private static boolean confirmed(Run r) {
        for (Violation v : r.raised) {
            if (v.confirmed) {
                return true;
            }
        }
        return false;
    }
}
