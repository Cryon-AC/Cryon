package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertTrue;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CameraWatch;
import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.wall.BlockView;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.function.Supplier;

/**
 * Load test: a full server of simulated players, every one a corpus trace replayed side by side one server tick (50 ms)
 * at a time, through every check {@code CheckService.attach} registers for a 1.8 client, plus the main-thread drains
 * {@code WallService} runs once per server tick (motion checks, PhaseA, PredictionA, WallA, InteractA). On top of its
 * own trace, every player sees {@code visible} other simulated players walking around it (spawn, then a relative move
 * per server tick each), so the per-entity tracking costs what it costs on a crowded server.
 *
 * <p>Measured per server tick: CPU of the packet side (the network threads in the plugin) with the trace decoding
 * subtracted (same run with a no-op sink), CPU of the main-thread drains, heap allocated, and at the end the heap the
 * players' contexts and checks retain. Writes {@code build/server-load.txt} (also in the CI log and step summary) and
 * fails only far above what the code costs (a regression of several times, not noise). See
 * {@code docs/PERFORMANCE.md}.
 *
 * <p>Opt-in (CI runs it as its own step): {@code SERVER_LOAD=1 ./gradlew :replay:test --tests '*ServerLoadTest*'}.
 * Size: {@code -Dload.players=200 -Dload.visible=20,199 -Dload.ticks=1200 -Dload.warmup=200 -Dload.spread=16} (defaults).
 * The first load also runs with 30 % 1.9-1.21 clients (the packet fuzzer's vanilla clients through the checks
 * {@code attach} gives a ViaVersion client), split per client group; {@code -Dload.modern=30} runs only that share.
 */
@EnabledIfEnvironmentVariable(named = "SERVER_LOAD", matches = "1")
class ServerLoadTest {

    /** A server tick, in trace time. */
    private static final long TICK = 50_000_000L;
    private static final int WARMUP_TICKS = Integer.getInteger("load.warmup", 200);
    /** Synthetic players' entity ids start here, above anything a trace holds. */
    private static final int FAKE_ID = 2_000_000;

    /**
     * Hard ceilings, about twice what the code costs on a CI runner (docs/PERFORMANCE.md), so only a real blow-up
     * fails and not a slow runner. Packets and heap scale with the players each one sees, so their ceilings do too.
     */
    private static final double MAX_MAIN_MS_PER_TICK = 30.0D;
    /** µs of packet CPU per player per server tick, per player it tracks (itself and each visible one). */
    private static final double MAX_NETWORK_US_PER_TRACKED = 15.0D;
    private static final double MAX_RETAINED_KB_BASE = 400.0D;
    private static final double MAX_RETAINED_KB_PER_VISIBLE = 16.0D;

    /** The plugin's drain pool ({@code drain-threads}): {@code -Dload.drainThreads}, default auto for the machine. */
    private static final int DRAIN_THREADS = Integer.getInteger("load.drainThreads",
            ParallelDrain.autoThreads(Runtime.getRuntime().availableProcessors()));
    private static final ParallelDrain POOL = new ParallelDrain(DRAIN_THREADS, "load-drain", t -> {
        throw new AssertionError(t);
    });

    private static final CheckConfig CONFIG = CheckConfig.defaults();
    private static final Supplier<CheckConfig> CFG = () -> CONFIG;

    private static final MotionView PLAIN_OPEN_AIR = new MotionView() {
        @Override
        public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
            return true;
        }

        @Override
        public boolean plainFloor(double x, double y, double z, long acked) {
            return true;
        }
    };

    @Test
    void fullServer() throws IOException {
        List<byte[]> traces = corpus();
        int players = Integer.getInteger("load.players", 200);
        int ticks = Integer.getInteger("load.ticks", 1200);
        String visibleList = System.getProperty("load.visible", "20,199");
        StringBuilder report = new StringBuilder();
        report.append(String.format(Locale.ROOT, "ServerLoadTest: %d spillere, %d server-ticks (%.0f s) målt efter %d "
                        + "ticks opvarmning, %d corpus-traces, JDK %s, %d kerner%n", players, ticks, ticks / 20.0D,
                WARMUP_TICKS, traces.size(), PerfGuardTest.javaMajor(), Runtime.getRuntime().availableProcessors()));
        // Every load with 1.8.9 players only, then the first one with 30 % 1.9+ clients (-Dload.modern: that share only).
        Integer share = Integer.getInteger("load.modern");
        List<int[]> loads = new ArrayList<>();
        for (String v : visibleList.split(",")) {
            loads.add(new int[] {Math.min(players - 1, Integer.parseInt(v.trim())), share == null ? 0 : share / 10});
        }
        if (share == null) {
            loads.add(new int[] {loads.get(0)[0], 3});
        }
        List<byte[]> modernTraces = share != null && share < 10 ? new ArrayList<>() : modernTraces();
        List<String> over = new ArrayList<>();
        for (int[] load : loads) {
            Result base = run(traces, modernTraces, load[1], players, load[0], ticks, false);
            Result full = run(traces, modernTraces, load[1], players, load[0], ticks, true);
            full.write(report, base, players, load[0], ticks, over);
        }
        System.out.print(report);
        Path dir = Paths.get("build");
        Files.createDirectories(dir);
        Files.write(dir.resolve("server-load.txt"), report.toString().getBytes(StandardCharsets.UTF_8));
        assertTrue(over.isEmpty(), "Load test over its ceiling (docs/PERFORMANCE.md): " + over + "\n" + report);
    }

    /** Measurements of one run. */
    private static final class Result {
        final long[] networkNanos;
        final long[] mainNanos;
        /** Wall time of the drains with {@link #POOL}: what the main thread waits per server tick. */
        final long[] wallNanos;
        long networkAlloc;
        long mainAlloc;
        long clientTicks;
        long violations;
        long fingerprint;
        long joins;
        long gcCount;
        long gcMillis;
        double retainedKbPerPlayer;
        /** The same split by client: 1.8.9 players, 1.9+ players. */
        final int[] groupPlayers = new int[2];
        final long[] groupPacketNanos = new long[2];
        final long[] groupPacketAlloc = new long[2];
        final long[] groupMainNanos = new long[2];

        Result(int ticks) {
            networkNanos = new long[ticks];
            mainNanos = new long[ticks];
            wallNanos = new long[ticks];
        }

        void write(StringBuilder out, Result base, int players, int visible, int ticks, List<String> over) {
            double netMs = (sum(networkNanos) - sum(base.networkNanos)) / 1e6D / ticks;
            double mainMs = sum(mainNanos) / 1e6D / ticks;
            double wallMs = sum(wallNanos) / 1e6D / ticks;
            double perPlayerUs = (netMs + mainMs) * 1000.0D / players;
            double allocKb = (networkAlloc - base.networkAlloc + mainAlloc) / 1024.0D / ticks;
            out.append(String.format(Locale.ROOT, "%n== %d spillere, %d synlige andre spillere hver%s ==%n", players,
                    visible, groupPlayers[1] == 0 ? "" : ", " + groupPlayers[1] + " med 1.9-1.21"));
            out.append(String.format(Locale.ROOT, "client-ticks %d, violations %d (fingeraftryk %016x), nye joins "
                    + "(trace slut -> næste) %d%n", clientTicks, violations, fingerprint, joins));
            out.append(String.format(Locale.ROOT,
                    "pakker (netværkstråde): %7.3f ms CPU pr. server-tick = %5.2f %% af én kerne"
                            + " (rå inkl. trace-læsning: p50 %.3f, p99 %.3f, max %.3f ms)%n", netMs, netMs / 50.0D * 100.0D,
                    pct(networkNanos, 0.50D), pct(networkNanos, 0.99D), pct(networkNanos, 1.0D)));
            out.append(String.format(Locale.ROOT,
                    "main thread (drains):   %7.3f ms pr. server-tick = %5.2f %% af 50 ms-ticket"
                            + " (p50 %.3f, p99 %.3f, max %.3f ms)%n", mainMs, mainMs / 50.0D * 100.0D,
                    pct(mainNanos, 0.50D), pct(mainNanos, 0.99D), pct(mainNanos, 1.0D)));
            out.append(String.format(Locale.ROOT,
                    "main thread venter:     %7.3f ms pr. server-tick = %5.2f %% af 50 ms-ticket med %d drain-tråde"
                            + " (p50 %.3f, p99 %.3f, max %.3f ms)%n", wallMs, wallMs / 50.0D * 100.0D, DRAIN_THREADS,
                    pct(wallNanos, 0.50D), pct(wallNanos, 0.99D), pct(wallNanos, 1.0D)));
            out.append(String.format(Locale.ROOT, "pr. spiller: %.2f µs CPU pr. server-tick i alt; pakker %.2f µs pr. "
                    + "spiller pr. fulgt spiller (sig selv + synlige)%n", perPlayerUs,
                    netMs * 1000.0D / players / (visible + 1)));
            out.append(String.format(Locale.ROOT, "allokering: %.1f KB pr. server-tick = %.2f MB/s (%.0f B pr. "
                            + "client-tick); GC i målingen: %d gange, %d ms%n", allocKb, allocKb * 20.0D / 1024.0D,
                    allocKb * 1024.0D * ticks / Math.max(1L, clientTicks), gcCount, gcMillis));
            out.append(String.format(Locale.ROOT, "heap pr. spiller (kontekst + alle checks): %.1f KB = %.1f MB for %d "
                    + "spillere%n", retainedKbPerPlayer, retainedKbPerPlayer * players / 1024.0D, players));
            for (int g = 0; g < 2 && groupPlayers[1] > 0; g++) {
                if (groupPlayers[g] == 0) {
                    continue;
                }
                double n = (double) groupPlayers[g] * ticks;
                out.append(String.format(Locale.ROOT, "%s (%d spillere): pakker %.1f µs, drains %.1f µs, "
                                + "pakke-allokering %.0f B pr. spiller pr. server-tick%n", g == 0 ? "1.8.9" : "1.9-1.21",
                        groupPlayers[g], (groupPacketNanos[g] - base.groupPacketNanos[g]) / 1e3D / n,
                        groupMainNanos[g] / 1e3D / n, (groupPacketAlloc[g] - base.groupPacketAlloc[g]) / n));
            }
            String tag = players + "/" + visible + ": ";
            if (mainMs > MAX_MAIN_MS_PER_TICK) {
                over.add(tag + String.format(Locale.ROOT, "main %.2f ms > %.1f", mainMs, MAX_MAIN_MS_PER_TICK));
            }
            if (wallMs > MAX_MAIN_MS_PER_TICK) {
                over.add(tag + String.format(Locale.ROOT, "main wait %.2f ms > %.1f", wallMs, MAX_MAIN_MS_PER_TICK));
            }
            double netUs = netMs * 1000.0D / players / (visible + 1);
            if (netUs > MAX_NETWORK_US_PER_TRACKED) {
                over.add(tag + String.format(Locale.ROOT, "network %.2f µs per tracked player > %.1f", netUs,
                        MAX_NETWORK_US_PER_TRACKED));
            }
            double heapLimit = MAX_RETAINED_KB_BASE + MAX_RETAINED_KB_PER_VISIBLE * visible;
            if (retainedKbPerPlayer > heapLimit) {
                over.add(tag + String.format(Locale.ROOT, "heap %.0f KB/player > %.0f", retainedKbPerPlayer,
                        heapLimit));
            }
        }
    }

    /** One simulated connection: its trace, its context and checks, and the blocks its trace carries. */
    private static final class Player {
        final int index;
        final Random random;
        final int[] order;
        int next;
        /** A 1.9+ client (ViaVersion): its own traces and the checks {@code CheckService.attach} gives it. */
        final boolean modern;
        /** CPU and heap of its packets in the measured ticks, and of its drains. */
        long packetNanos;
        long packetAlloc;
        long mainNanos;
        TraceReader reader;
        long origin;
        long deadline;
        ConnectionEvents feed;
        PlayerContext ctx;
        TraceWorld world;
        TraceBlockView wallView;
        MotionView view;
        MotionView calm;
        VelocityChecks velocity;
        KeepSprintChecks keepSprint;
        NoSlowChecks noSlow;
        SpeedChecks speed;
        FlyChecks fly;
        PhaseChecks phase;
        SprintChecks sprint;
        PredictionChecks prediction;
        WallChecks walls;
        InteractChecks interact;
        long mark;
        boolean spawned;
        long flags;
        long fingerprint;
        long clientTicks;
        /** CPU (wall clock on its thread) of this player's last drain. */
        long drainNanos;
        int[] fakeX;
        int[] fakeY;
        int[] fakeZ;

        Player(int index, boolean modern, int traces, int visible) {
            this.index = index;
            this.modern = modern;
            this.random = new Random(index * 7919L + 17L);
            this.order = new int[traces];
            for (int i = 0; i < traces; i++) {
                order[i] = i;
            }
            for (int i = traces - 1; i > 0; i--) {
                int j = random.nextInt(i + 1);
                int t = order[i];
                order[i] = order[j];
                order[j] = t;
            }
            fakeX = new int[visible];
            fakeY = new int[visible];
            fakeZ = new int[visible];
        }
    }

    private static Result run(List<byte[]> traces, List<byte[]> modernTraces, int modernTenths, int count, int visible, int ticks, boolean withChecks)
            throws IOException {
        Player[] players = new Player[count];
        long[] violations = new long[2];
        long[] joins = new long[1];
        long[] clientTicks = new long[1];
        for (int i = 0; i < count; i++) {
            boolean m = i % 10 < modernTenths;
            List<byte[]> own = m ? modernTraces : traces;
            players[i] = new Player(i, m, own.size(), visible);
            join(players[i], own, withChecks, violations, clientTicks, 0L);
        }
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        Result r = new Result(ticks);
        ParallelDrain.Job drainJob = (lane, i) -> players[i].drainNanos = drain(players[i]);
        long gcCount0 = 0;
        long gcMillis0 = 0;
        long clientTicks0 = 0;
        long violations0 = 0;
        long joins0 = 0;
        for (int tick = -WARMUP_TICKS; tick < ticks; tick++) {
            if (tick == 0) {
                gcCount0 = gcCount();
                gcMillis0 = gcMillis();
                clientTicks0 = clientTicks(players);
                violations0 = flags(players);
                joins0 = joins[0];
            }
            long c0 = mx.getCurrentThreadCpuTime();
            long a0 = mx.getThreadAllocatedBytes(tid);
            for (Player p : players) {
                long t0 = System.nanoTime();
                long b0 = modernTenths > 0 ? mx.getThreadAllocatedBytes(tid) : 0L;
                packets(p, p.modern ? modernTraces : traces, visible, withChecks, violations, clientTicks, joins);
                if (tick >= 0) {
                    p.packetNanos += System.nanoTime() - t0;
                    p.packetAlloc += modernTenths > 0 ? mx.getThreadAllocatedBytes(tid) - b0 : 0L;
                }
            }
            long c1 = mx.getCurrentThreadCpuTime();
            long a1 = mx.getThreadAllocatedBytes(tid);
            long mainNanos = 0;
            long wall = 0;
            if (withChecks) {
                long w0 = System.nanoTime();
                POOL.run(drainJob, count);
                wall = System.nanoTime() - w0;
                for (Player p : players) {
                    mainNanos += p.drainNanos;
                    if (tick >= 0) {
                        p.mainNanos += p.drainNanos;
                    }
                }
            }
            long a2 = mx.getThreadAllocatedBytes(tid) + POOL.takeWorkerAlloc();
            if (tick >= 0) {
                r.networkNanos[tick] = c1 - c0;
                r.mainNanos[tick] = mainNanos;
                r.wallNanos[tick] = wall;
                r.networkAlloc += a1 - a0;
                r.mainAlloc += a2 - a1;
            }
        }
        r.gcCount = gcCount() - gcCount0;
        r.gcMillis = gcMillis() - gcMillis0;
        r.clientTicks = clientTicks(players) - clientTicks0;
        r.violations = flags(players) - violations0;
        r.fingerprint = fingerprint(players);
        r.joins = joins[0] - joins0;
        for (Player p : players) {
            int g = p.modern ? 1 : 0;
            r.groupPlayers[g]++;
            r.groupPacketNanos[g] += p.packetNanos;
            r.groupPacketAlloc[g] += p.packetAlloc;
            r.groupMainNanos[g] += p.mainNanos;
        }
        if (withChecks) {
            // Retained: the contexts and checks alone (the trace readers and test worlds are dropped first).
            // A check may keep the last view it read (one per drain lane in the plugin): its blocks go too.
            for (Player p : players) {
                p.wallView.release();
                p.reader = null;
                p.world = null;
                p.wallView = null;
                p.view = null;
                p.calm = null;
                p.feed = null;
            }
            long with = CorpusBench.usedAfterGc();
            PlayerContext[] keep = new PlayerContext[count];
            for (int i = 0; i < count; i++) {
                keep[i] = players[i].ctx;
                players[i] = null;
            }
            long withContextsOnly = CorpusBench.usedAfterGc();
            Arrays.fill(keep, null);
            long without = CorpusBench.usedAfterGc();
            // The context holds every check through its listener lists; the Player holders add nothing that matters.
            r.retainedKbPerPlayer = Math.max(with, withContextsOnly) - without;
            r.retainedKbPerPlayer = r.retainedKbPerPlayer / 1024.0D / count;
        }
        return r;
    }

    /** One server tick of packets for {@code p}: the visible players' moves, then its trace up to the tick's end. */
    private static void packets(Player p, List<byte[]> traces, int visible, boolean withChecks, long[] violations,
                                long[] clientTicks, long[] joins) throws IOException {
        long tickStart = p.deadline;
        p.deadline += TICK;
        if (visible > 0) {
            fakePlayers(p, visible, tickStart);
        }
        while (true) {
            long at = p.reader.peekNanos();
            if (at == Long.MAX_VALUE) {
                // Trace over: the player leaves and the next one joins on this slot.
                joins[0]++;
                join(p, traces, withChecks, violations, clientTicks, p.deadline);
                return;
            }
            if (at - p.origin >= p.deadline) {
                return;
            }
            p.reader.step(p.feed);
        }
    }

    /** Blocks on each axis the visible players spawn from the viewer ({@code -Dload.spread}, default 16). */
    private static final int SPREAD = Integer.getInteger("load.spread", 16);

    /** Spawns the visible players around {@code p} once its position is known, then moves each a little per tick. */
    private static void fakePlayers(Player p, int visible, long tickStart) {
        long nanos = p.origin + tickStart;
        if (!p.spawned) {
            // The baseline run (no context) spawns at once, so it pays the same loop below.
            if (p.ctx != null && !p.ctx.self().hasPosition()) {
                return;
            }
            p.spawned = true;
            int bx = p.ctx == null ? 0 : (int) Math.floor(p.ctx.self().x() * 32.0D);
            int by = p.ctx == null ? 0 : (int) Math.floor(p.ctx.self().y() * 32.0D);
            int bz = p.ctx == null ? 0 : (int) Math.floor(p.ctx.self().z() * 32.0D);
            for (int i = 0; i < visible; i++) {
                p.fakeX[i] = bx + (p.random.nextInt(2 * SPREAD + 1) - SPREAD) * 32;
                p.fakeY[i] = by;
                p.fakeZ[i] = bz + (p.random.nextInt(2 * SPREAD + 1) - SPREAD) * 32;
                p.feed.serverSpawnPlayer(nanos, FAKE_ID + i, p.fakeX[i], p.fakeY[i], p.fakeZ[i]);
            }
            return;
        }
        int t = (int) (tickStart / TICK);
        for (int i = 0; i < visible; i++) {
            // Walking: up to 0.28 blocks a tick on each axis, in 1/32 block steps (cheap and the same in both runs).
            int h = (t * 31 + i * 17 + p.index * 13) & 0x7FFFFFFF;
            int dx = h % 19 - 9;
            int dz = (h / 19) % 19 - 9;
            p.fakeX[i] += dx;
            p.fakeZ[i] += dz;
            p.feed.serverEntityRelativeMove(nanos, FAKE_ID + i, dx, 0, dz, true);
        }
    }

    private static long clientTicks(Player[] players) {
        long n = 0;
        for (Player p : players) {
            n += p.clientTicks;
        }
        return n;
    }

    private static long flags(Player[] players) {
        long n = 0;
        for (Player p : players) {
            n += p.flags;
        }
        return n;
    }

    private static long fingerprint(Player[] players) {
        long f = 0;
        for (Player p : players) {
            f = f * 1_000_000_007L + p.fingerprint;
        }
        return f;
    }

    /** The main-thread half, as WallService runs it once per server tick; returns its CPU (wall clock) nanos. */
    private static long drain(Player p) {
        if (p.ctx == null) {
            return 0L;
        }
        long now = p.origin + p.deadline;
        // The test's block world (the plugin reads the server's chunks instead) is kept out of the measurement.
        if (p.ctx.self().hasPosition() && p.ctx.self().positionExact()) {
            p.world.position(p.ctx.self().x(), p.ctx.self().y(), p.ctx.self().z(), p.ctx.self().onGround());
        }
        p.wallView.at(now);
        long t0 = System.nanoTime();
        if (p.velocity != null) {
            p.velocity.drain(p.view);
        }
        if (p.keepSprint != null) {
            p.keepSprint.drain(p.view);
        }
        if (p.noSlow != null) {
            p.noSlow.drain(p.view);
        }
        if (p.speed != null) {
            p.speed.drain(p.calm);
        }
        if (p.fly != null) {
            p.fly.drain(p.view);
        }
        if (p.sprint != null) {
            p.sprint.drain(p.view);
        }
        if (p.phase != null) {
            p.phase.drain(p.wallView, false);
        }
        p.prediction.drain(p.world);
        p.mark++;
        if (p.walls != null) {
            p.walls.drain(p.wallView, now, WallChecks.NEVER, p.mark, p.mark);
        }
        if (p.interact != null) {
            p.interact.drain(p.wallView, now, WallChecks.NEVER, p.mark, p.mark);
        }
        return System.nanoTime() - t0;
    }

    /** Starts the player's next trace on its slot: a new connection with a new context and new checks. */
    private static void join(Player p, List<byte[]> traces, boolean withChecks, long[] violations, long[] clientTicks,
                             long serverNanos) throws IOException {
        byte[] trace = traces.get(p.order[p.next++ % p.order.length]);
        p.reader = new TraceReader(new ByteArrayInputStream(trace));
        long first = p.reader.peekNanos();
        // Trace time = origin + server time, so the trace starts now.
        p.origin = first - serverNanos;
        p.spawned = false;
        if (!withChecks) {
            p.ctx = null;
            p.feed = new NoOpConnectionEvents();
            return;
        }
        PlayerContext ctx = new PlayerContext(p.reader.uuid(), p.reader.playerName());
        p.ctx = ctx;
        ctx.addTickListener((pl, nanos) -> p.clientTicks++);
        LagScoreChecks[] lagScore = new LagScoreChecks[1];
        ViolationSink sink = v -> {
            // Per player (its drains may run on any thread): order-sensitive fingerprint of every flag of this
            // player, folded over the players in order by fingerprint(); a pure performance change must keep it.
            p.flags++;
            p.fingerprint = p.fingerprint * 31L + v.check.ordinal() * 1_000_003L
                    + Double.doubleToLongBits(v.magnitude) + (v.confirmed ? 7L : 0L);
            if (lagScore[0] != null && LagScoreChecks.counts(v.check)) {
                lagScore[0].onViolation(v);
            }
        };
        CameraWatch camera = new CameraWatch();
        CrasherChecks crasher = new CrasherChecks(CFG, sink);
        if (p.modern) {
            modernChecks(p, ctx, sink, camera, crasher);
        } else {
            nativeChecks(p, ctx, sink, camera, crasher, lagScore);
        }
        blocks(p, ctx, crasher);
    }

    /** CheckService.attach for a native 1.8 client, in its order. */
    private static void nativeChecks(Player p, PlayerContext ctx, ViolationSink sink, CameraWatch camera,
                                     CrasherChecks crasher, LagScoreChecks[] lagScore) {
        ctx.addListeners(new ClientChecks(CFG, () -> ClientRules.DEFAULTS, sink, ClientChecks.PROTOCOL_1_8, "1.8.9"));
        lagScore[0] = new LagScoreChecks(CFG, sink, ctx);
        ctx.addListeners(lagScore[0]);
        ctx.addListeners(new CombatChecks(CFG, sink));
        ctx.addListeners(new HitValidator(CFG));
        ctx.addListeners(new CombatProfile());
        TimerChecks timer = new TimerChecks(CFG, sink);
        ctx.addListeners(timer);
        ctx.addListeners(new TickBaseChecks(CFG, sink));
        ctx.addListeners(new com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks(CFG, sink));
        ctx.addListeners(new com.rajozost.anticheat.core.check.lag.BacktrackStepChecks(CFG, sink));
        ctx.addListeners(new com.rajozost.anticheat.core.check.lag.BacktrackSplitChecks(CFG, sink));
        ctx.addListeners(new com.rajozost.anticheat.core.check.lag.FlushChecks(CFG, sink));
        ctx.addListeners(new KillAuraChecks(CFG, sink, camera));
        ctx.addListeners(new AuraBaitChecks(CFG, sink));
        ctx.addListeners(new InventoryChecks(CFG, sink));
        ctx.addListeners(new CriticalsChecks(CFG, sink));
        ctx.addListeners(new LagChecks(CFG, sink));
        p.walls = new WallChecks(CFG, sink, camera);
        ctx.addListeners(p.walls);
        EntityWallChecks entityWalls = new EntityWallChecks(CFG, sink, camera, EntityWallChecks.Occluders.PACKETS_ONLY);
        ctx.addListeners(entityWalls);
        ctx.addListeners(new GuardCloneChecks(CFG, sink, entityWalls, EntityWallChecks.Occluders.PACKETS_ONLY));
        p.velocity = new VelocityChecks(CFG, sink);
        ctx.addListeners(p.velocity);
        p.keepSprint = new KeepSprintChecks(CFG, sink);
        ctx.addListeners(p.keepSprint);
        p.noSlow = new NoSlowChecks(CFG, sink);
        ctx.addListeners(p.noSlow);
        p.speed = new SpeedChecks(CFG, sink);
        ctx.addListeners(p.speed);
        ctx.addListeners(new KnockbackDelayChecks(CFG, sink));
        ctx.addListeners(new KnockbackDisplaceChecks(CFG, sink));
        ctx.addListeners(new AutoClickerChecks(CFG, sink));
        ctx.addListeners(new FastBreakChecks(CFG, sink));
        ctx.addListeners(new FastPlaceChecks(CFG, sink));
        ctx.addListeners(new ScaffoldChecks(CFG, sink));
        p.interact = new InteractChecks(CFG, sink, EntityWallChecks.Occluders.PACKETS_ONLY);
        ctx.addListeners(p.interact);
        p.fly = new FlyChecks(CFG, sink);
        ctx.addListeners(p.fly);
        p.phase = new PhaseChecks(CFG, sink);
        ctx.addListeners(p.phase);
        p.prediction = new PredictionChecks(CFG, sink);
        ctx.addListeners(p.prediction);
        ctx.addListeners(new PingSpoofChecks(CFG, sink));
        ctx.addListeners(new KnockbackOrderChecks(CFG, sink));
        ctx.addListeners(new BadPacketsChecks(CFG, sink));
        ctx.addListeners(new AutoFishChecks(CFG, sink));
        ctx.addListeners(new NukerChecks(CFG, sink));
        ctx.addListeners(new PacketOrderChecks(CFG, sink));
        ctx.addListeners(new AutoBlockChecks(CFG, sink));
        ctx.addListeners(new ChestStealerChecks(CFG, sink));
        ctx.addListeners(crasher);
        ctx.addListeners(new AutoPotChecks(CFG, sink));
        ctx.addListeners(new RefillChecks(CFG, sink));
        ctx.addListeners(new FastEatChecks(CFG, sink, timer));
        ctx.addListeners(new FastBowChecks(CFG, sink, timer));
        ctx.addListeners(new RegenChecks(CFG, sink, timer));
        ctx.addListeners(new TowerChecks(CFG, sink));
        ctx.addListeners(new HorseJumpChecks(CFG, sink));
        ctx.addListeners(new AntiFireballChecks(CFG, sink));
        ctx.addListeners(new AutoRespawnChecks(CFG, sink));
        ctx.addListeners(new WTapChecks(CFG, sink));
        ctx.addListeners(new BlockHitChecks(CFG, sink));
        ctx.addListeners(new HitSelectChecks(CFG, sink));
        ctx.addListeners(new VelocityHitChecks(CFG, sink));
        ctx.addListeners(new AutoToolChecks(CFG, sink));
        ctx.addListeners(new ShiftChecks(CFG, sink));
    }

    /** CheckService.attach for a 1.9+ client (ViaVersion), in its order. */
    private static void modernChecks(Player p, PlayerContext ctx, ViolationSink sink, CameraWatch camera,
                                     CrasherChecks crasher) {
        ctx.addListeners(new ClientChecks(CFG, () -> ClientRules.DEFAULTS, sink, 767, null));
        ctx.addListeners(crasher);
        ctx.setTrackMobs(false);
        CombatChecks combat = new CombatChecks(CFG, sink, false);
        ctx.addTickListener(combat);
        TimerChecks timer = new TimerChecks(CFG, sink);
        ctx.addListeners(timer);
        p.velocity = new VelocityChecks(CFG, sink);
        ctx.addListeners(p.velocity);
        ctx.addListeners(new VelocityHitChecks(CFG, sink));
        p.phase = new PhaseChecks(CFG, sink);
        ctx.addListeners(p.phase);
        p.prediction = new PredictionChecks(CFG, sink);
        p.prediction.setMoveOwner(p.phase);
        ctx.addListeners(p.prediction);
        p.speed = new SpeedChecks(CFG, sink);
        ctx.addListeners(p.speed);
        p.fly = new FlyChecks(CFG, sink);
        ctx.addListeners(p.fly);
        p.keepSprint = new KeepSprintChecks(CFG, sink);
        ctx.addListeners(p.keepSprint);
        ctx.addListeners(new CriticalsChecks(CFG, sink));
        ctx.addAttackListener(combat);
        ctx.addListeners(new KillAuraChecks(CFG, sink, camera));
        ctx.addListeners(new AutoClickerChecks(CFG, sink));
        ctx.addListeners(new AutoBlockChecks(CFG, sink));
        ctx.addListeners(new FastBreakChecks(CFG, sink));
        ctx.addListeners(new AutoToolChecks(CFG, sink));
        ctx.addListeners(new FastPlaceChecks(CFG, sink));
        ctx.addListeners(new ScaffoldChecks(CFG, sink));
        p.interact = new InteractChecks(CFG, sink, EntityWallChecks.Occluders.PACKETS_ONLY);
        ctx.addListeners(p.interact);
        ctx.addListeners(new TowerChecks(CFG, sink));
        ctx.addListeners(new NukerChecks(CFG, sink));
        ctx.addListeners(new BadPacketsChecks(CFG, sink));
        ctx.addListeners(new PacketOrderChecks(CFG, sink));
        ctx.addListeners(new InventoryChecks(CFG, sink));
        ctx.addListeners(new ChestStealerChecks(CFG, sink));
        ctx.addListeners(new AutoPotChecks(CFG, sink));
        ctx.addListeners(new RefillChecks(CFG, sink));
        ctx.addListeners(new FastEatChecks(CFG, sink, timer));
        ctx.addListeners(new FastBowChecks(CFG, sink, timer));
        ctx.addListeners(new RegenChecks(CFG, sink, timer));
        // 1.21.2+ keys; the older releases' traces carry none, so these only cost their listener calls there.
        ctx.addListeners(new JumpChecks(CFG, sink));
        ctx.addListeners(new InventoryWalkChecks(CFG, sink));
        p.sprint = new SprintChecks(CFG, sink);
        ctx.addListeners(p.sprint);
    }

    /** The platform's half: the world the drains read, and the packets' way in. */
    private static void blocks(Player p, PlayerContext ctx, CrasherChecks crasher) {
        // The trace's blocks: PredictionA's world, WallA/PhaseA/InteractA's view and the motion checks' boxes.
        TraceWorld world = new TraceWorld();
        TraceBlockView wallView = new TraceBlockView(world);
        p.world = world;
        p.wallView = wallView;
        TraceHints hints = new TraceHints();
        p.view = CorpusTest.recorded(PLAIN_OPEN_AIR, world);
        p.calm = CorpusTest.recorded(new MotionView() {
            @Override
            public boolean clear(double a, double b, double c, double d, double e, double f, long acked) {
                return false;
            }

            @Override
            public boolean calm(double a, double b, double c, double d, double e, double f, long acked) {
                return true;
            }

            @Override
            public boolean plainFloor(double x, double y, double z, long acked) {
                return true;
            }
        }, world);
        if (p.modern) {
            // As the plugin's BukkitMotionView, which knows when a player may fly: the fuzzer's clients do.
            p.view = hints.view(p.view, ctx, true);
            p.calm = hints.view(p.calm, ctx, false);
        }
        p.mark = 0;
        // Packets: the context first, then CrasherChecks as InboundBridge feeds it, then the test's block world.
        p.feed = new ConnectionEventsTee(ctx, new CrasherFeed(ctx, crasher) {
            @Override
            public void serverAbilities(long nanos, int flags, float flySpeed, float walkSpeed) {
                super.serverAbilities(nanos, flags, flySpeed, walkSpeed);
                hints.serverAbilities();
            }

            @Override
            public void clientAbilities(long nanos, int flags) {
                super.clientAbilities(nanos, flags);
                hints.clientAbilities(flags);
            }

            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                super.traceBlock(nanos, x, y, z, state);
                world.block(x, y, z, state);
                wallView.written(nanos, x, y, z);
            }

            @Override
            public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                super.traceChunk(nanos, kind, chunkX, chunkZ);
                world.chunk(kind, chunkX, chunkZ, ctx.latency().sentSequence());
            }
        });
    }

    /**
     * Two minutes of the packet fuzzer's vanilla client ({@code docs/FUZZ.md}) for each 1.9+ release it plays. Played
     * by a class loader of its own: the fuzzer moves its client with {@code PlayerPhysics} on its own world class, and
     * a third world type there would make the measured checks' block reads megamorphic, which no server has.
     */
    private static List<byte[]> modernTraces() throws IOException {
        List<URL> path = new ArrayList<>();
        for (String entry : System.getProperty("java.class.path").split(File.pathSeparator)) {
            path.add(new File(entry).toURI().toURL());
        }
        try (URLClassLoader own = new URLClassLoader(path.toArray(new URL[0]),
                ClassLoader.getSystemClassLoader().getParent())) {
            Method play = Class.forName(ServerLoadTest.class.getName() + "$ModernPlay", true, own)
                    .getDeclaredMethod("traces");
            play.setAccessible(true);
            return new ArrayList<>(Arrays.asList((byte[][]) play.invoke(null)));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** {@link #modernTraces} inside its own class loader; only byte arrays leave it. */
    private static final class ModernPlay {
        static byte[][] traces() {
            List<byte[]> traces = new ArrayList<>();
            for (PacketFuzzTest.Client c : PacketFuzzTest.VERSIONS) {
                if (c.via()) {
                    traces.add(PacketFuzzTest.trace(traces.size() + 1L, PacketFuzzer.Mode.VANILLA, c, 2400, null));
                }
            }
            return traces.toArray(new byte[0][]);
        }
    }

    private static List<byte[]> corpus() throws IOException {
        List<byte[]> traces = new ArrayList<>();
        try (InputStream manifest = ServerLoadTest.class.getResourceAsStream("/corpus/corpus.tsv")) {
            for (String line : new String(CorpusBench.readAll(manifest), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                try (InputStream in = ServerLoadTest.class.getResourceAsStream("/corpus/" + line.split("\t")[0])) {
                    traces.add(CorpusBench.readAll(in));
                }
            }
        }
        return traces;
    }

    private static long sum(long[] a) {
        long s = 0;
        for (long v : a) {
            s += v;
        }
        return s;
    }

    /** The {@code q} quantile in ms. */
    private static double pct(long[] a, double q) {
        long[] s = a.clone();
        Arrays.sort(s);
        int i = (int) Math.min(s.length - 1, Math.max(0, Math.ceil(q * s.length) - 1));
        return s[i] / 1e6D;
    }

    private static long gcCount() {
        long n = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, b.getCollectionCount());
        }
        return n;
    }

    private static long gcMillis() {
        long n = 0;
        for (GarbageCollectorMXBean b : ManagementFactory.getGarbageCollectorMXBeans()) {
            n += Math.max(0L, b.getCollectionTime());
        }
        return n;
    }
}
