package com.rajozost.anticheat.core.sim;

import java.util.Random;
import com.rajozost.anticheat.geometry.Vec3;
import com.rajozost.anticheat.geometry.Intersections;
import com.rajozost.anticheat.geometry.Aabb;
import com.rajozost.anticheat.core.combat.AttackGeometry;
import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.combat.AttackResult;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
import com.rajozost.anticheat.core.version.Protocols;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Ground-truth tests: a simulated 1.8.9 client fights through a simulated network, and the core reconstructs every
 * attack from the server-side wire log only.
 */
class AttackGeometrySimulationTest {

    private static final double[][] NETWORK_PROFILES = {
            // base RTT ms, jitter ms
            {0, 0}, {20, 5}, {60, 20}, {150, 40}, {300, 120}, {80, 200},
    };

    private static final class Collected {
        final List<AttackResult> results = new ArrayList<>();
        int ok;
    }

    private static Collected run(VanillaCombatSimulation.Config cfg) {
        return runSim(new VanillaCombatSimulation(cfg), true);
    }

    private static void collect(Collected c, AttackResult attack) {
        AttackResult copy = new AttackResult();
        copy.copyFrom(attack);
        c.results.add(copy);
        if (attack.status == AttackResult.Status.OK) {
            c.ok++;
        }
    }

    /**
     * {@code allResolved}: else the attacks of a last idle stretch may wait for a flying packet the run ends before
     * (at most one a tick of {@link VanillaCombatSimulation.Config#idleTicksMax}).
     */
    private static Collected runSim(VanillaCombatSimulation sim, boolean allResolved) {
        return runSim(sim, allResolved, ctx -> ctx);
    }

    private static Collected runSim(VanillaCombatSimulation sim, boolean allResolved,
                                    java.util.function.Function<PlayerContext, ConnectionEvents> before) {
        PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
        Collected c = new Collected();
        ctx.addAttackListener(new com.rajozost.anticheat.core.combat.AttackListener() {
            @Override
            public boolean acceptsMobs() {
                return true;
            }

            @Override
            public void onAttack(PlayerContext player, AttackResult attack) {
                collect(c, attack);
            }
        });
        sim.run(before.apply(ctx));
        if (allResolved) {
            assertEquals(sim.attacks().size(), c.results.size(), "every simulated attack must be resolved");
        } else {
            assertTrue(sim.attacks().size() - c.results.size() <= 14,
                    "only the last attacks may wait: " + sim.attacks().size() + " made, " + c.results.size() + " resolved");
        }
        return c;
    }

    @Test
    void legitimateClientNeverExceedsVanillaReachOrMissesTheBox() {
        int total = 0;
        int ok = 0;
        double worst = 0;
        for (double[] net : NETWORK_PROFILES) {
            for (long seed = 1; seed <= 6; seed++) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.seed = seed * 7919 + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                Collected c = run(cfg);
                for (AttackResult r : c.results) {
                    total++;
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    ok++;
                    worst = Math.max(worst, r.minRayDistance);
                    assertTrue(r.minRayDistance <= 3.0, "legit attack measured at " + r + " net=" + net[0] + "/" + net[1]);
                    assertTrue(r.minPointDistance <= 3.0, "legit attack point distance " + r);
                    assertEquals(0.0, r.requiredExpansion, "legit attack needed expansion " + r);
                }
            }
        }
        System.out.printf("legit: %d attacks, %d evaluated, worst favourable ray distance %.4f%n", total, ok, worst);
        assertTrue(ok > total * 0.8, "too many attacks could not be evaluated: " + ok + "/" + total);
    }

    @Test
    void reachCheatIsMeasuredAboveVanillaLimit() {
        for (double reach : new double[]{3.3, 3.6, 4.0}) {
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.seed = 99 + (long) (reach * 100) + (long) net[0];
                cfg.reach = reach;
                cfg.minHitDistance = 3.1;
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 3000;
                Collected c = run(cfg);
                int over = 0;
                for (AttackResult r : c.results) {
                    if (r.status == AttackResult.Status.OK && r.minRayDistance > 3.0) {
                        over++;
                    }
                }
                System.out.printf("reach %.1f net %3.0f/%3.0f: %d cheating hits, %d evaluated, %d measured > 3.0 (%.1f%%)%n",
                        reach, net[0], net[1], c.results.size(), c.ok, over, c.ok == 0 ? 0 : 100.0 * over / c.ok);
                assertTrue(c.ok > 0);
            }
        }
    }

    /**
     * Newer clients through ViaVersion 5.13+ that end every tick with a flying packet (1.21.2+: 1.21.4, 1.21.11 with the
     * double table index): a legitimate one is never out of reach or off its box on its own geometry, and one that
     * hits the box grown by 1.8's 0.1 border (what the 1.8 model would allow it) is caught.
     */
    @Test
    void modernClientsAreJudgedOnTheirOwnGeometry() {
        for (int protocol : new int[]{769, 774}) {
            int ok = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.tickEnd = true;
                cfg.seed = 31 * protocol + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                for (AttackResult r : run(cfg).results) {
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    ok++;
                    assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                    assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                    assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                }

                cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.tickEnd = true;
                cfg.seed = 17 * protocol + (long) net[0];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                cfg.hitboxExpand = 0.1;
                cfg.reach = 3.1;
                int caught = 0;
                int judged = 0;
                for (AttackResult r : run(cfg).results) {
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    judged++;
                    if (r.requiredExpansion > 0.0 || r.minRayDistance > 3.0) {
                        caught++;
                    }
                }
                System.out.printf("protocol %d net %3.0f/%3.0f: 1.8 border on a modern client, %d of %d hits caught%n",
                        protocol, net[0], net[1], caught, judged);
                // Only the hits that land on the border alone are cheating (most land inside the box anyway).
                assertTrue(caught > 0, protocol + ": " + caught + " of " + judged);
            }
            assertTrue(ok > 100, protocol + ": legit hits judged " + ok);
        }
    }

    /**
     * Every release's own handling of the target's updates (1.7's lifted teleports, the near-teleport rule up to 1.16.1,
     * rotation-only packets that restart, stop or keep the interpolation, 1.20.2+ rounding, 1.21.9+ restated targets,
     * ViaVersion's rotation-only packet after a teleport to 1.9-1.14.4): slow and fast targets, frequent teleports and
     * rotation-only packets. A legitimate client's hits are never out of reach or off its box, and every one is judged on
     * the target's exact view.
     */
    @Test
    void everyReleaseSeesTheTargetWhereTheModelDoes() {
        int[] protocols = {5, 47, 107, 340, 498, 573, 578, 736, 751, 754, 763, 764, 765, 767, 768, 769, 770, 772, 773, 774,
                777, 778, 779};
        for (int protocol : protocols) {
            int judged = 0;
            java.util.Map<AttackResult.Status, Integer> statuses = new java.util.EnumMap<>(AttackResult.Status.class);
            for (double[] net : NETWORK_PROFILES) {
                for (int variant = 0; variant < 6; variant++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.tickEnd = protocol >= 768;
                    cfg.seed = 7919L * protocol + 31L * (long) net[0] + variant;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1200;
                    cfg.targetSpeed = (variant & 1) == 0 ? 0.22 : 0.012;
                    cfg.teleportChance = 0.12;
                    cfg.rotationChance = 0.35;
                    cfg.viaTeleportRotation = (variant & 2) != 0;
                    if (variant >= 4) {
                        // Mobs (26.4+: a rotation-only packet's step weighs their update interval, 3) with each
                        // release's own box: a zombie (1.7: 1.8 high), a cow (1.9+: 1.4 high), a villager (1.9+: 1.95).
                        cfg.mobType = variant == 4 ? 54 : (protocol & 1) == 0 ? 92 : 120;
                    }
                    for (AttackResult r : run(cfg).results) {
                        statuses.merge(r.status, 1, Integer::sum);
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        judged++;
                        String at = protocol + " net " + net[0] + "/" + net[1] + " variant " + variant;
                        assertTrue(r.minRayDistance <= 3.0, at + " legit ray " + r.minRayDistance);
                        assertTrue(r.minPointDistance <= 3.0, at + " legit point " + r.minPointDistance);
                        assertEquals(0.0, r.requiredExpansion, at + " legit expansion");
                    }
                }
            }
            System.out.printf("protocol %d: %d judged %s%n", protocol, judged, statuses);
            // Only the attacker's own state may be unknown (its teleports), never the target's view.
            int attacker = statuses.getOrDefault(AttackResult.Status.NO_ATTACKER_STATE, 0)
                    + statuses.getOrDefault(AttackResult.Status.NOT_ON_CLIENT, 0);
            assertEquals(judged + attacker, statuses.values().stream().mapToInt(Integer::intValue).sum(),
                    protocol + ": every attack judged " + statuses);
            assertTrue(attacker <= 20, protocol + ": " + statuses);
        }
    }

    /**
     * 1.21.11 and 26.4.1 holding an item: ViaVersion's attack range (Protocols.picksWithItemRange) picks first, with the
     * head yaw, the box grown by 0.1, a ray of 3 plus the client's motion along the look and the hit point within 3.1
     * (VanillaCombatSimulation.itemPick, the client's own code). Standing, walking and sprinting at the target, with and
     * without the tick-end packet: never out of reach or off the box, though many hits land beyond 3.0. With fists the
     * normal pick holds alone.
     */
    @Test
    void itemPickOfNewClientsIsLegit() {
        int beyond = 0;
        int ok = 0;
        for (int protocol : new int[]{774, 779}) {
            for (boolean item : new boolean[]{true, false}) {
                for (double accel : new double[]{0.0, 0.13}) {
                    for (boolean tickEnd : new boolean[]{true, false}) {
                        for (double[] net : NETWORK_PROFILES) {
                            VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                            cfg.protocol = protocol;
                            cfg.holdsItem = item;
                            cfg.tickEnd = tickEnd;
                            cfg.moveAccel = accel;
                            cfg.idleChance = tickEnd ? 0.0 : 0.05;
                            cfg.seed = 29 * protocol + (long) net[0] + (item ? 7 : 0) + (long) (accel * 1000)
                                    + (tickEnd ? 0 : 3);
                            cfg.baseLatencyMs = net[0];
                            cfg.jitterMs = net[1];
                            cfg.ticks = 1200;
                            VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                            Collected c = runSim(sim, tickEnd);
                            String at = protocol + (item ? " item" : " fist") + " accel " + accel + " tickEnd "
                                    + tickEnd + " net " + net[0];
                            for (AttackResult r : c.results) {
                                if (r.status != AttackResult.Status.OK) {
                                    continue;
                                }
                                ok++;
                                assertTrue(r.minRayDistance <= 3.0, at + " legit ray " + r.minRayDistance);
                                assertTrue(r.minPointDistance <= 3.0, at + " legit point " + r.minPointDistance);
                                assertEquals(0.0, r.requiredExpansion, at + " legit expansion");
                            }
                            for (VanillaCombatSimulation.TrueAttack a : sim.attacks()) {
                                if (a.distance > 3.0) {
                                    assertTrue(item, at + ": a fist hit beyond 3.0 " + a.distance);
                                    beyond++;
                                }
                            }
                        }
                    }
                }
            }
        }
        System.out.printf("1.21.11+ item pick: %d legit hits judged, %d of them beyond 3.0%n", ok, beyond);
        assertTrue(ok > 1000, "judged " + ok);
        assertTrue(beyond > 50, "hits beyond 3.0 " + beyond);
    }

    /**
     * {@code AttackGeometry.itemHitDistance} against the client's own item pick ({@code VanillaCombatSimulation.itemPick})
     * on random eyes, boxes, looks and ray lengths 3 to 4 (the motion along the look): every attack the client sends
     * (hit point within 3.1F) is within that limit for the geometry too.
     */
    @Test
    void itemHitDistanceAdmitsEveryClientAttack() {
        Random random = new Random(1211);
        Aabb scratch = new Aabb();
        int sent = 0;
        int margin = 0;
        int lenient = 0;
        for (int i = 0; i < 400_000; i++) {
            double angle = random.nextDouble() * 2.0 * Math.PI;
            double far = 1.0 + random.nextDouble() * 3.0;
            double fx = Math.cos(angle) * far;
            double fz = Math.sin(angle) * far;
            double fy = (random.nextDouble() - 0.5) * 4.0;
            Aabb real = new Aabb().setPlayer(fx, fy, fz);
            double ey = (double) 1.62F;
            // Aim at a point around the box, often just beside it (the margin).
            double tx = fx + (random.nextDouble() - 0.5) * 1.0;
            double ty = fy + random.nextDouble() * 2.2 - 0.2;
            double tz = fz + (random.nextDouble() - 0.5) * 1.0;
            double dx = tx;
            double dy = ty - ey;
            double dz = tz;
            double n = Math.sqrt(dx * dx + dy * dy + dz * dz);
            Vec3 look = new Vec3();
            look.x = dx / n;
            look.y = dy / n;
            look.z = dz / n;
            double length = 3.0 + random.nextDouble();
            double[] p = VanillaCombatSimulation.itemPick(0.0, ey, 0.0, look, real, length);
            if (p == null) {
                continue;
            }
            double client = Math.sqrt(p[0] * p[0] + (p[1] - ey) * (p[1] - ey) + p[2] * p[2]);
            double model = AttackGeometry.itemHitDistance(0.0, ey, 0.0, look.x,
                    look.y, look.z, real, scratch);
            if (client <= AttackGeometry.ITEM_LIMIT) {
                sent++;
                if (Intersections.rayEntryDistance(0.0, ey, 0.0, look.x, look.y, look.z, real) == Intersections.MISS) {
                    margin++;
                }
                assertTrue(model <= AttackGeometry.ITEM_LIMIT + 1.0e-12,
                        "client sent a hit at " + client + ", model " + model);
            } else if (model <= AttackGeometry.ITEM_LIMIT) {
                lenient++;
            }
        }
        System.out.printf("item pick: %d attacks the client sends (%d on the margin only), all admitted; %d more admitted"
                + " for another ray length%n", sent, margin, lenient);
        assertTrue(sent > 50_000 && margin > 5_000, sent + " / " + margin);
    }

    /**
     * Cheats on top of the item pick are caught: a longer reach (3.4, only its hits beyond 3.15 taken: a vanilla hit
     * point is within 3.1) nearly always, and a box grown by 0.15 more than the margin now and then (most of its hits
     * land inside the legitimate envelope anyway).
     */
    @Test
    void cheatsOnTheItemPickAreCaught() {
        for (int protocol : new int[]{774, 779}) {
            for (double[] cheat : new double[][]{{3.4, 0.0, 3.15}, {3.0, 0.15, 0.0}}) {
                int caught = 0;
                int judged = 0;
                for (double[] net : NETWORK_PROFILES) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.tickEnd = true;
                    cfg.seed = 41 * protocol + (long) net[0] + (long) (cheat[1] * 100);
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1500;
                    cfg.reach = cheat[0];
                    cfg.hitboxExpand = cheat[1];
                    cfg.minHitDistance = cheat[2];
                    for (AttackResult r : run(cfg).results) {
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        judged++;
                        if (r.requiredExpansion > 0.0 || r.minRayDistance > 3.0) {
                            caught++;
                        }
                    }
                }
                System.out.printf("protocol %d reach %.1f hitbox +%.2f over the item pick: %d of %d hits caught%n",
                        protocol, cheat[0], cheat[1], caught, judged);
                assertTrue(judged > 50, protocol + " judged " + judged);
                assertTrue(caught > (cheat[2] > 0 ? 0.8 : 0.0) * judged, protocol + " " + cheat[0] + "/" + cheat[1]
                        + ": " + caught + " of " + judged);
            }
        }
    }

    /**
     * As {@link #everyReleaseSeesTheTargetWhereTheModelDoes}, after every client tick instead of at the hits: where the
     * client shows the target is inside a branch, to the last bits.
     */
    @Test
    void everyReleaseShowsTheTargetInsideABranch() {
        for (int protocol : new int[]{5, 47, 340, 573, 754, 765, 768, 770, 774, 777, 778}) {
            int ticks = 0;
            double widest = 0;
            for (double[] net : NETWORK_PROFILES) {
                // The last ones with teleports of more than 64 blocks, on a 1.8 server and on one of the release's own;
                // 26.3's queue of steps is followed on the box of where it can be then.
                for (int variant = 0; variant < (protocol < 766 ? 4 : 5); variant++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.tickEnd = protocol >= 768;
                    cfg.seed = 104729L * protocol + 31L * (long) net[0] + variant;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1200;
                    cfg.targetSpeed = variant == 1 ? 0.012 : 0.22;
                    cfg.teleportChance = 0.12;
                    cfg.rotationChance = 0.35;
                    cfg.viaTeleportRotation = variant == 1;
                    cfg.mobType = variant == 2 ? 54 : cfg.mobType;
                    cfg.farTeleportChance = variant > 2 ? 0.03 : 0.0;
                    cfg.serverProtocol = variant == 4 ? protocol : 47;
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    List<double[]> shown = sim.recordShownTarget();
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    String at = protocol + " net " + net[0] + "/" + net[1] + " variant " + variant + " tick ";
                    int[] tick = {0, 0, 0};
                    double[] sum = {0};
                    ctx.addTickListener((player, nanos) -> {
                        double[] s = tick[0] < shown.size() ? shown.get(tick[0]++) : null;
                        TrackedPlayer t = (cfg.mobType >= 0 ? player.mobs() : player.entities()).get(42);
                        if (s == null || s[3] == 0 || t == null
                                || !t.spawnedOnClient(player.latency().ackedSequence())) {
                            return;
                        }
                        if (t.degraded() && cfg.farTeleportChance > 0) {
                            Aabb box = new Aabb();
                            assertTrue(t.hullBox(box), at + tick[0] + " no box");
                            box.expand(2e-9);
                            assertTrue(box.minX <= s[0] - t.halfWidth() && box.minY <= s[1]
                                    && box.minZ <= s[2] - t.halfWidth() && box.maxX >= s[0] + t.halfWidth()
                                    && box.maxY >= s[1] + t.height() && box.maxZ >= s[2] + t.halfWidth(),
                                    at + tick[0] + " outside " + box);
                            tick[2]++;
                            if (t.queued()) {
                                return;
                            }
                        } else {
                            assertTrue(!t.degraded(), at + tick[0] + " degraded");
                        }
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
                    ticks += tick[1];
                    double radius = sum[0] / Math.max(1, tick[1]);
                    if (variant > 2) {
                        assertTrue(protocol < Protocols.V1_21_2 ? tick[2] == 0 : tick[2] < 0.4 * tick[0],
                                at + "box for " + tick[2] + " ticks");
                        continue;
                    }
                    widest = Math.max(widest, radius);
                    // 26.3 queues what is uncertain, and 1.9-1.21.1 may have left out any tick's packet.
                    double limit = (protocol == 777 || Protocols.skipsTicks(protocol, cfg.tickEnd) ? 0.05 : 0.01)
                            * (net[1] <= 40 ? 1 : 6);
                    assertTrue(radius < limit, at + "mean radius " + radius);
                }
            }
            System.out.printf("protocol %d: %d ticks inside a branch, worst mean radius %.4f%n", protocol, ticks,
                    widest);
            assertTrue(ticks > 18_000, protocol + ": " + ticks);
        }
    }

    /**
     * A target that is put more than 64 blocks away and back, now and then: a 1.21.2+ client shows it there before its
     * next tick, with what was left of its way. Such hits are judged on the box of all positions until the client has
     * ticked with it, the others exactly, and none fails.
     */
    @Test
    void hitsAroundFarTeleportsFailNothing() {
        for (int protocol : new int[]{765, 768, 770, 774, 777, 778}) {
            int judged = 0;
            int boxed = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (int server : new int[]{47, protocol}) {
                    if (server == 765) {
                        continue;
                    }
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.serverProtocol = server;
                    cfg.tickEnd = protocol >= 768;
                    cfg.seed = 7919L * protocol + 31L * (long) net[0] + server;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 2000;
                    cfg.teleportChance = 0.12;
                    cfg.rotationChance = 0.35;
                    cfg.farTeleportChance = 0.03;
                    PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "sim");
                    int[] count = new int[2];
                    ctx.addAttackListener((player, r) -> {
                        String at = protocol + " on " + server + " net " + net[0] + "/" + net[1];
                        if (r.status == AttackResult.Status.OK) {
                            count[0]++;
                            assertEquals(0.0, r.requiredExpansion, at);
                            assertTrue(r.minRayDistance <= AttackResult.SURVIVAL_REACH, at + " " + r.minRayDistance);
                        } else if (r.status == AttackResult.Status.DEGRADED) {
                            count[1]++;
                            assertTrue(r.minPointDistance <= AttackResult.SURVIVAL_REACH, at + " " + r.minPointDistance);
                        }
                    });
                    new VanillaCombatSimulation(cfg).run(ctx);
                    judged += count[0];
                    boxed += count[1];
                }
            }
            System.out.printf("protocol %d: %d hits judged exactly, %d on the box%n", protocol, judged, boxed);
            assertTrue(judged > 500, protocol + " judged " + judged);
            assertTrue(boxed < judged / 5, protocol + " boxed " + boxed);
        }
    }

    /**
     * 1.12.2, 1.18.2 and 1.21.4 without the tick-end flying packet (ViaVersion before 5.13) skip idle ticks. With idle
     * stretches (no movement, no turning: no flying packet) and frame stalls (missed ticks run in one frame), every
     * attack is judged (the entity model follows the ticks the client may have skipped as optional ticks), and a
     * legitimate client's hits are never out of reach or off its box.
     */
    @Test
    void tickSkippingClientsAreAllJudgedAndFailNothing() {
        for (int protocol : new int[]{340, 758, 769, 777}) {
            int judged = 0;
            int attacks = 0;
            long skips = 0;
            java.util.Map<AttackResult.Status, Integer> statuses = new java.util.EnumMap<>(AttackResult.Status.class);
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 3; seed++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.seed = 13 * protocol + (long) net[0] + 1000 * seed;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1500;
                    cfg.idleChance = 0.05;
                    cfg.idleTicksMax = 12;
                    cfg.stallChance = 0.005;
                    cfg.stallMs = 200;
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    Collected c = runSim(sim, false);
                    for (AttackResult r : c.results) {
                        statuses.merge(r.status, 1, Integer::sum);
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                        assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                        assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                    }
                    judged += c.ok;
                    attacks += c.results.size();
                    skips += sim.idleSkips();
                }
            }
            System.out.printf("protocol %d: %d of %d attacks judged, %d idle ticks without a flying packet %s%n",
                    protocol, judged, attacks, skips, statuses);
            assertTrue(skips > 1000, protocol + ": idle ticks " + skips);
            assertTrue(judged > 0.9 * attacks, protocol + ": judged " + judged + " of " + attacks);
        }
    }

    /**
     * Long idle stretches (up to 2 s, more ticks without a flying packet than the model follows one by one) and long
     * frame stalls: still every attack judged and no legitimate failure.
     */
    @Test
    void longIdleStretchesAndStallsFailNothing() {
        int judged = 0;
        int attacks = 0;
        for (int protocol : new int[]{340, 769, 777}) {
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 2; seed++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.seed = 7 * protocol + (long) net[1] + 100 * seed;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 2000;
                    cfg.idleChance = 0.03;
                    cfg.idleTicksMax = 40;
                    cfg.stallChance = 0.01;
                    cfg.stallMs = 450;
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    Collected c = runSim(sim, false);
                    for (AttackResult r : c.results) {
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                        assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                        assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                    }
                    judged += c.ok;
                    attacks += c.results.size();
                }
            }
        }
        System.out.printf("long idle and stalls: %d of %d attacks judged%n", judged, attacks);
        assertTrue(judged > 0.9 * attacks, "judged " + judged + " of " + attacks);
    }

    /**
     * A client that skips idle ticks, where its packets' timing proves a span of one tick: the eye is exactly where this
     * client had it, not only within the move it leaves out (0.03 up to 1.18.1), and the rotation of that tick alone
     * explains the hit. Moving, stopping and lagging fights on every network.
     */
    @Test
    void provenSpansHaveTheClientsOwnEyeAndRotation() {
        for (int protocol : new int[]{107, 340, 404, 477, 757, 758, 767}) {
            int judged = 0;
            int exact = 0;
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 2; seed++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.seed = 19 * protocol + (long) net[1] + 1000 * seed;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1500;
                    cfg.aimNoiseDeg = 6;
                    cfg.moveAccel = seed == 1 ? 0.098 : 0.02;
                    cfg.idleChance = seed == 1 ? 0.01 : 0.03;
                    cfg.idleTicksMax = seed == 1 ? 3 : 30;
                    cfg.stallChance = seed == 1 ? 0 : 0.01;
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    for (AttackResult r : runSim(sim, false).results) {
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        r.standUp();
                        judged++;
                        assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                        assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                        if (!r.attackerPositionApproximate) {
                            VanillaCombatSimulation.TrueAttack truth = sim.attacks().get((int) r.serial - 1);
                            assertEquals(truth.feetX, r.eyeX, protocol + " eye x");
                            assertEquals(truth.feetY, r.eyeY, protocol + " eye y");
                            assertEquals(truth.feetZ, r.eyeZ, protocol + " eye z");
                            exact++;
                        }
                    }
                }
            }
            System.out.printf("protocol %d: %d of %d attacks on proven one-tick spans%n", protocol, exact, judged);
            assertTrue(exact > judged / 10, protocol + ": " + exact + " of " + judged);
        }
    }

    /**
     * A swimmer (1.13+: sprinting, eyes 0.4 over its feet) fails nothing while the swimming pose is allowed, and
     * {@link AttackResult#standUp} takes that pose away again: the same hits then miss from the standing eye.
     */
    @Test
    void swimmersFailNothingUnlessTheyCannotHaveSwum() {
        for (int protocol : new int[]{404, 477, 758, 767, 774}) {
            int judged = 0;
            int asked = 0;
            int failed = 0;
            for (double[] net : NETWORK_PROFILES) {
                VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                cfg.protocol = protocol;
                cfg.seed = 23 * protocol + (long) net[1];
                cfg.baseLatencyMs = net[0];
                cfg.jitterMs = net[1];
                cfg.ticks = 1500;
                cfg.swimming = true;
                VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                for (AttackResult r : runSim(sim, false).results) {
                    if (r.status != AttackResult.Status.OK) {
                        continue;
                    }
                    judged++;
                    assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                    assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                    assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                    if (r.swimEye) {
                        asked++;
                        r.standUp();
                        if (r.requiredExpansion > 0.0 || r.minRayDistance > 3.0) {
                            failed++;
                        }
                    }
                }
            }
            System.out.printf("protocol %d swimmer: %d of %d hits need the swimming eye%n", protocol, asked, judged);
            assertTrue(asked > judged / 4, protocol + ": " + asked + " of " + judged);
            assertEquals(asked, failed, protocol + ": every hit that needs the swimming eye misses without it");
        }
    }

    /**
     * The same with ground movement: running in every direction around the target (sprinting and walking), stopping in
     * the idle stretches. A tick after skipped ones starts nearly at rest, so a move larger than such a tick can make
     * proves that no tick was skipped ({@code IdleSkips}): every legitimate stop and start must stay within it.
     */
    @Test
    void runningAndStoppingClientsFailNothing() {
        int judged = 0;
        int attacks = 0;
        long skips = 0;
        for (int protocol : new int[]{340, 758, 769, 777}) {
            for (double accel : new double[]{0.13, 0.098}) {
                for (double[] net : NETWORK_PROFILES) {
                    for (long seed = 1; seed <= 2; seed++) {
                        VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                        cfg.protocol = protocol;
                        cfg.seed = 17 * protocol + (long) net[0] + 1000 * seed + (long) (accel * 1000);
                        cfg.baseLatencyMs = net[0];
                        cfg.jitterMs = net[1];
                        cfg.ticks = 1500;
                        cfg.moveAccel = accel;
                        cfg.idleChance = 0.05;
                        cfg.idleTicksMax = 12;
                        cfg.stallChance = 0.005;
                        cfg.stallMs = 200;
                        VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                        Collected c = runSim(sim, false);
                        for (AttackResult r : c.results) {
                            if (r.status != AttackResult.Status.OK) {
                                continue;
                            }
                            assertTrue(r.minRayDistance <= 3.0, protocol + "/" + accel + " legit ray " + r.minRayDistance);
                            assertTrue(r.minPointDistance <= 3.0, protocol + "/" + accel + " legit point "
                                    + r.minPointDistance);
                            assertEquals(0.0, r.requiredExpansion, protocol + "/" + accel + " legit expansion");
                        }
                        judged += c.ok;
                        attacks += c.results.size();
                        skips += sim.idleSkips();
                    }
                }
            }
        }
        System.out.printf("running and stopping: %d of %d attacks judged, %d idle ticks without a flying packet%n",
                judged, attacks, skips);
        assertTrue(skips > 1000, "idle ticks " + skips);
        assertTrue(judged > 0.9 * attacks, "judged " + judged + " of " + attacks);
    }

    /**
     * Red team: a reach cheat on a client that skips idle ticks leaves out flying packets on purpose while it runs (one
     * a second, or every fifth), so the server cannot know its ticks from the packets (until 2026-12-21 every hit after
     * such a gap was dropped). Every hit is judged. Sprinting, the moves prove no vanilla client skipped those ticks
     * ({@code IdleSkips}): the view follows a tick per packet and most hits beyond 3.0 are caught. Walking moves too
     * little to prove it: the skipped ticks stay optional, each branch only as many as the time between its packets
     * allows ({@code SkippedTicks}). Measured (2026-12-21, 4 networks up to 300 ms and 120 ms of jitter, 3 seeds):
     * sprinting 66/57/40 % at 3.3 and 82/74/55 % at 3.6, walking 66/43/20 % and 82/66/42 % (no gap / every 20 / every
     * 5 ticks); before 2026-12-21 every hit after such a gap was dropped (0 %). Grim's 1.9+ rules on the same streams:
     * 30/29/22, 51/49/40, 34/28/17 and 53/48/40 % ({@code GrimViaComparisonTest}).
     */
    @Test
    void reachCheatLeavingOutTicksIsStillCaught() {
        double[][] nets = {{20, 5}, {60, 20}, {150, 40}, {300, 120}};
        double[] accels = {0.13, 0.098};
        double[] reaches = {3.3, 3.6};
        int[] gaps = {0, 20, 5};
        // Lowest share caught, by movement (sprint, walk), reach and gap.
        double[][][] floors = {{{0.63, 0.54, 0.37}, {0.79, 0.71, 0.52}}, {{0.63, 0.40, 0.17}, {0.79, 0.63, 0.39}}};
        for (int m = 0; m < accels.length; m++) {
            for (int r = 0; r < reaches.length; r++) {
                for (int g = 0; g < gaps.length; g++) {
                    int judged = 0;
                    int caught = 0;
                    int attacks = 0;
                    for (double[] net : nets) {
                        for (long seed = 1; seed <= 3; seed++) {
                            VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                            cfg.protocol = 340;
                            cfg.seed = 31 * seed + (long) net[0];
                            cfg.baseLatencyMs = net[0];
                            cfg.jitterMs = net[1];
                            cfg.ticks = 1500;
                            cfg.reach = reaches[r];
                            cfg.minHitDistance = 3.0;
                            cfg.skipEvery = gaps[g];
                            cfg.moveAccel = accels[m];
                            Collected c = runSim(new VanillaCombatSimulation(cfg), false);
                            for (AttackResult result : c.results) {
                                if (result.status == AttackResult.Status.OK) {
                                    judged++;
                                    if (result.minRayDistance > 3.0) {
                                        caught++;
                                    }
                                }
                            }
                            attacks += c.results.size();
                        }
                    }
                    double share = (double) caught / Math.max(1, judged);
                    System.out.printf("1.12.2 %s, reach %.1f, a flying packet left out every %d ticks: %d of %d hits"
                                    + " judged, %d beyond 3.0 (%.0f %%)%n", m == 0 ? "sprinting" : "walking", reaches[r],
                            gaps[g], judged, attacks, caught, 100.0 * share);
                    assertTrue(judged > 0.95 * attacks, "judged " + judged + " of " + attacks);
                    assertTrue(share >= floors[m][r][g], (m == 0 ? "sprint " : "walk ") + reaches[r] + "/" + gaps[g]
                            + ": caught " + caught + " of " + judged);
                }
            }
        }
    }

    /**
     * As above with ViaVersion on the proxy filling the idle ticks ({@code simulate-pt}): its packets come on its own
     * clock, also while the client hangs and catches those ticks up later, so they are no ticks of the client's own.
     */
    @Test
    void translatorsIdlePacketsFailNothing() {
        for (int protocol : new int[]{107, 340, 404, 498, 754, 756, 763}) {
            int judged = 0;
            int attacks = 0;
            int[] fillers = new int[1];
            for (double[] net : NETWORK_PROFILES) {
                for (long seed = 1; seed <= 4; seed++) {
                    VanillaCombatSimulation.Config cfg = new VanillaCombatSimulation.Config();
                    cfg.protocol = protocol;
                    cfg.seed = 13 * protocol + (long) net[0] + 1000 * seed;
                    cfg.baseLatencyMs = net[0];
                    cfg.jitterMs = net[1];
                    cfg.ticks = 1500;
                    cfg.idleChance = 0.05;
                    cfg.idleTicksMax = 12;
                    cfg.stallChance = 0.01;
                    cfg.stallMs = 300;
                    VanillaCombatSimulation sim = new VanillaCombatSimulation(cfg);
                    long phase = 7_000_000L * seed;
                    Collected c = runSim(sim, false, ctx -> idleFiller(ctx, phase, fillers));
                    for (AttackResult r : c.results) {
                        if (r.status != AttackResult.Status.OK) {
                            continue;
                        }
                        assertTrue(r.minRayDistance <= 3.0, protocol + " legit ray " + r.minRayDistance);
                        assertTrue(r.minPointDistance <= 3.0, protocol + " legit point " + r.minPointDistance);
                        assertEquals(0.0, r.requiredExpansion, protocol + " legit expansion");
                    }
                    judged += c.ok;
                    attacks += c.results.size();
                }
            }
            System.out.printf("protocol %d: %d of %d attacks judged, %d idle packets of the translator%n", protocol,
                    judged, attacks, fillers[0]);
            assertTrue(fillers[0] > 1000, protocol + ": idle packets " + fillers[0]);
            assertTrue(judged > 0.9 * attacks, protocol + ": judged " + judged + " of " + attacks);
        }
    }

    /**
     * ViaVersion's idle task in front of {@code sink}: every 50 ms, a status-only packet with the client's last ground
     * unless the connection's flying packets, each worth 50 ms and at most 20 behind, are ahead of the time.
     */
    private static ConnectionEvents idleFiller(ConnectionEvents sink, long phaseNanos, int[] written) {
        long tick = 50_000_000L;
        long[] next = {Long.MAX_VALUE};
        long[] poll = new long[1];
        boolean[] ground = new boolean[1];
        return (ConnectionEvents) java.lang.reflect.Proxy.newProxyInstance(ConnectionEvents.class.getClassLoader(),
                new Class<?>[]{ConnectionEvents.class}, (proxy, method, args) -> {
                    if (args != null && args.length > 0 && args[0] instanceof Long && next[0] != Long.MAX_VALUE) {
                        for (; poll[0] <= (Long) args[0]; poll[0] += tick) {
                            if (next[0] <= poll[0]) {
                                sink.clientFlying(poll[0], false, 0, 0, 0, false, 0F, 0F, ground[0]);
                                written[0]++;
                                next[0] = Math.max(next[0] + tick, poll[0] - 20L * tick);
                            }
                        }
                    }
                    if (method.getName().equals("clientFlying")) {
                        long now = (Long) args[0];
                        if (next[0] == Long.MAX_VALUE) {
                            next[0] = now;
                            poll[0] = now + phaseNanos;
                        }
                        next[0] = Math.max(next[0] + tick, now - 20L * tick);
                        ground[0] = (Boolean) args[args.length - 1];
                    }
                    return method.invoke(sink, args);
                });
    }
}
