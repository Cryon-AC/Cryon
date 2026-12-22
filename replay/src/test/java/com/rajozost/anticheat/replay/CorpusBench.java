package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.velocity.MotionView;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Opt-in performance and flag fingerprint over the whole corpus, every check wired as the plugin wires them (with the
 * open-air views of {@link CorpusTest}). Writes {@code build/corpus-fingerprint.txt} (every violation of every trace,
 * in order: two runs of the same code must match byte for byte, so a pure performance change must too) and
 * {@code build/corpus-bench.txt} (CPU time and heap allocation per client tick).
 *
 * <p>Run: {@code CORPUS_BENCH=1 ./gradlew :replay:test --tests '*CorpusBench*'} (optional {@code CORPUS_BENCH_ROUNDS}).
 */
@EnabledIfEnvironmentVariable(named = "CORPUS_BENCH", matches = "1")
class CorpusBench {

    private static final MotionView OPEN_AIR = (a, b, c, d, e, f, acked) -> true;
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
    private static final MotionView CALM_NO_BLOCKS = new MotionView() {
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
    };

    /** One config for all, as the plugin holds it (CheckConfig::defaults would build a new one per lookup). */
    private static final CheckConfig CONFIG = CheckConfig.defaults();

    @Test
    void bench() throws IOException {
        List<String> names = new ArrayList<>();
        List<byte[]> traces = new ArrayList<>();
        List<Boolean> legit = new ArrayList<>();
        try (InputStream manifest = CorpusBench.class.getResourceAsStream("/corpus/corpus.tsv")) {
            for (String line : new String(readAll(manifest), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] cols = line.split("\t");
                String name = cols[0];
                try (InputStream in = CorpusBench.class.getResourceAsStream("/corpus/" + name)) {
                    names.add(name);
                    traces.add(readAll(in));
                    legit.add(cols.length > 1 && cols[1].equals("legit"));
                }
            }
        }

        // Fingerprint: every violation in order, plus the tick count of each trace.
        StringBuilder print = new StringBuilder();
        for (int i = 0; i < traces.size(); i++) {
            StringBuilder out = new StringBuilder();
            long ticks = replay(traces.get(i), v -> out.append(v.check.id()).append(' ').append(v).append('\n'), true);
            print.append("== ").append(names.get(i)).append(" ticks=").append(ticks).append('\n').append(out);
        }
        Path dir = Paths.get("build");
        Files.createDirectories(dir);
        Files.write(dir.resolve("corpus-fingerprint.txt"), print.toString().getBytes(StandardCharsets.UTF_8));

        int rounds = Integer.parseInt(System.getenv().getOrDefault("CORPUS_BENCH_ROUNDS", "5"));
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        ViolationSink ignore = v -> { };
        // Warm-up round, then measured rounds: reader only, bare context, all checks.
        for (byte[] t : traces) {
            replay(t, ignore, true);
            replay(t, ignore, false);
        }
        // [mode][0]: every trace, [mode][1]: the legit ones only (what a server of honest players costs).
        long[][] cpu = new long[3][2];
        long[][] alloc = new long[3][2];
        long ticks = 0;
        long legitTicks = 0;
        for (int r = 0; r < rounds; r++) {
            for (int ti = 0; ti < traces.size(); ti++) {
                byte[] t = traces.get(ti);
                boolean isLegit = legit.get(ti);
                for (int mode = 0; mode < 3; mode++) {
                    long c0 = mx.getCurrentThreadCpuTime();
                    long a0 = mx.getThreadAllocatedBytes(tid);
                    long n;
                    if (mode == 0) {
                        new TraceReader(new ByteArrayInputStream(t)).replay(new NoOpConnectionEvents());
                        n = 0;
                    } else {
                        n = replay(t, ignore, mode == 2);
                    }
                    long c = mx.getCurrentThreadCpuTime() - c0;
                    long a = mx.getThreadAllocatedBytes(tid) - a0;
                    cpu[mode][0] += c;
                    alloc[mode][0] += a;
                    if (isLegit) {
                        cpu[mode][1] += c;
                        alloc[mode][1] += a;
                    }
                    if (mode == 2) {
                        ticks += n;
                        if (isLegit) {
                            legitTicks += n;
                        }
                    }
                }
            }
        }
        ByteArrayOutputStream report = new ByteArrayOutputStream();
        PrintStream p = new PrintStream(report, true, "UTF-8");
        p.printf("%d traces, %d rounds, %d client ticks per round%n", traces.size(), rounds, ticks / rounds);
        String[] label = {"reader only", "context, no checks", "all checks"};
        for (int mode = 0; mode < 3; mode++) {
            p.printf("%-20s %8.0f ns/tick %8.0f B/tick%n", label[mode], (double) cpu[mode][0] / ticks,
                    (double) alloc[mode][0] / ticks);
        }
        p.printf("%-20s %8.0f ns/tick %8.0f B/tick%n", "checks alone", (double) (cpu[2][0] - cpu[1][0]) / ticks,
                (double) (alloc[2][0] - alloc[1][0]) / ticks);
        p.printf("%-20s %8.0f ns/tick %8.0f B/tick%n", "context alone", (double) (cpu[1][0] - cpu[0][0]) / ticks,
                (double) (alloc[1][0] - alloc[0][0]) / ticks);
        if (legitTicks > 0) {
            p.printf("%-20s %8.0f ns/tick %8.0f B/tick (%d legit ticks per round)%n", "checks alone, legit",
                    (double) (cpu[2][1] - cpu[1][1]) / legitTicks, (double) (alloc[2][1] - alloc[1][1]) / legitTicks,
                    legitTicks / rounds);
        }
        Files.write(dir.resolve("corpus-bench.txt"), report.toByteArray());
        System.out.print(report.toString("UTF-8"));
    }

    /**
     * Retained heap of one connection's context with every check, after a busy trace (the heaviest corpus trace
     * by size): built {@value #SESSIONS} times and kept alive, measured after full GCs.
     */
    @Test
    void memory() throws Exception {
        byte[] heaviest = null;
        try (InputStream manifest = CorpusBench.class.getResourceAsStream("/corpus/corpus.tsv")) {
            for (String line : new String(readAll(manifest), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                try (InputStream in = CorpusBench.class.getResourceAsStream("/corpus/" + line.split("\t")[0])) {
                    byte[] t = readAll(in);
                    if (heaviest == null || t.length > heaviest.length) {
                        heaviest = t;
                    }
                }
            }
        }
        Object[] keep = new Object[SESSIONS];
        long before = usedAfterGc();
        for (int i = 0; i < SESSIONS; i++) {
            TraceReader reader = new TraceReader(new ByteArrayInputStream(heaviest));
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            wire(ctx, v -> { });
            reader.replay(ctx);
            keep[i] = ctx;
        }
        long after = usedAfterGc();
        if (System.getenv("CORPUS_BENCH_HISTO") != null) {
            new ProcessBuilder("jcmd", ManagementFactory.getRuntimeMXBean().getName().split("@")[0], "GC.class_histogram")
                    .redirectOutput(new java.io.File(System.getenv("CORPUS_BENCH_HISTO"))).start().waitFor();
        }
        String line = String.format("retained per connection (context + all checks, after the heaviest trace): %.1f KB%n",
                (after - before) / 1024.0D / SESSIONS);
        Path dir = Paths.get("build");
        Files.createDirectories(dir);
        Files.write(dir.resolve("corpus-memory.txt"), line.getBytes(StandardCharsets.UTF_8));
        System.out.print(line);
        if (keep[SESSIONS - 1] == null) {
            throw new AssertionError();
        }
    }

    private static final int SESSIONS = 40;

    static long usedAfterGc() {
        for (int i = 0; i < 4; i++) {
            System.gc();
        }
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    /** Replays one trace; returns its client ticks. */
    static long replay(byte[] trace, ViolationSink sink, boolean withChecks) throws IOException {
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        long[] ticks = new long[1];
        ctx.addTickListener((pl, nanos) -> ticks[0]++);
        if (withChecks) {
            wire(ctx, sink);
        }
        reader.replay(ctx);
        return ticks[0];
    }

    static void wire(PlayerContext ctx, ViolationSink sink) {
        java.util.function.Supplier<CheckConfig> cfg = () -> CONFIG;
        CombatChecks checks = new CombatChecks(cfg, sink);
        TimerChecks timer = new TimerChecks(cfg, sink);
        KillAuraChecks killAura = new KillAuraChecks(cfg, sink);
        LagChecks lag = new LagChecks(cfg, sink);
        VelocityChecks velocity = new VelocityChecks(cfg, sink);
        AutoClickerChecks clicker = new AutoClickerChecks(cfg, sink);
        CriticalsChecks criticals = new CriticalsChecks(cfg, sink);
        KeepSprintChecks keepSprint = new KeepSprintChecks(cfg, sink);
        NoSlowChecks noSlow = new NoSlowChecks(cfg, sink);
        SpeedChecks speed = new SpeedChecks(cfg, sink);
        KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(cfg, sink);
        KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(cfg, sink);
        FastBreakChecks fastBreak = new FastBreakChecks(cfg, sink);
        FastPlaceChecks fastPlace = new FastPlaceChecks(cfg, sink);
        ScaffoldChecks scaffold = new ScaffoldChecks(cfg, sink);
        FlyChecks fly = new FlyChecks(cfg, sink);
        PingSpoofChecks pingSpoof = new PingSpoofChecks(cfg, sink);
        BadPacketsChecks badPackets = new BadPacketsChecks(cfg, sink);
        AutoFishChecks autoFish = new AutoFishChecks(cfg, sink);
        WTapChecks wtap = new WTapChecks(cfg, sink);
        HitSelectChecks hitSelect = new HitSelectChecks(cfg, sink);
        VelocityHitChecks velocityHit = new VelocityHitChecks(cfg, sink);
        BlockHitChecks blockHit = new BlockHitChecks(cfg, sink);
        EntityWallChecks entityWalls = new EntityWallChecks(cfg, sink);
        InventoryChecks inventory = new InventoryChecks(cfg, sink);
        ctx.addAttackListener(checks);
        ctx.addInteractListener(checks);
        ctx.addTickListener(timer);
        ctx.addAttackListener(killAura);
        ctx.addTickListener(killAura);
        ctx.addFlagListener(killAura);
        ctx.addItemUseListener(killAura);
        ctx.addPlaceListener(killAura);
        ctx.addDigListener(killAura);
        ctx.addTickListener(inventory);
        ctx.addWindowListener(inventory);
        ctx.addTickListener(criticals);
        ctx.addAttackListener(criticals);
        ctx.addTransactionListener(criticals);
        ctx.addAttackListener(lag);
        ctx.addTickListener(lag);
        ctx.addTransactionListener(lag);
        ctx.addKeepAliveListener(lag);
        ctx.addMotionListener(lag);
        ctx.addAttackListener(entityWalls);
        ctx.addTickListener(entityWalls);
        ctx.addAttackListener(velocity);
        ctx.addTickListener(velocity);
        ctx.addMotionListener(velocity);
        ctx.addItemUseListener(velocity);
        ctx.addTickListener((p, nanos) -> velocity.drain(OPEN_AIR));
        ctx.addAttackListener(keepSprint);
        ctx.addTickListener(keepSprint);
        ctx.addMotionListener(keepSprint);
        ctx.addFlagListener(keepSprint);
        ctx.addTickListener((p, nanos) -> keepSprint.drain(PLAIN_OPEN_AIR));
        ctx.addTickListener(noSlow);
        ctx.addMotionListener(noSlow);
        ctx.addItemUseListener(noSlow);
        ctx.addFlagListener(noSlow);
        ctx.addTickListener((p, nanos) -> noSlow.drain(PLAIN_OPEN_AIR));
        ctx.addTickListener(speed);
        ctx.addMotionListener(speed);
        ctx.addTickListener((p, nanos) -> speed.drain(CALM_NO_BLOCKS));
        ctx.addMotionListener(knockbackDelay);
        ctx.addTransactionListener(knockbackDelay);
        ctx.addTickListener(knockbackDelay);
        ctx.addAttackListener(knockbackDisplace);
        ctx.addTickListener(knockbackDisplace);
        ctx.addTickListener(clicker);
        ctx.addDigListener(fastBreak);
        ctx.addTickListener(fastBreak);
        ctx.addMotionListener(fastBreak);
        ctx.addPlaceListener(fastPlace);
        ctx.addTickListener(fastPlace);
        ctx.addItemUseListener(fastPlace);
        ctx.addPlaceListener(scaffold);
        ctx.addTickListener(scaffold);
        ctx.addTickListener(fly);
        ctx.addMotionListener(fly);
        ctx.addTickListener((p, nanos) -> fly.drain(PLAIN_OPEN_AIR));
        ctx.addKeepAliveListener(pingSpoof);
        ctx.addTransactionListener(badPackets);
        ctx.addTickListener(badPackets);
        ctx.addFlagListener(badPackets);
        ctx.addItemUseListener(badPackets);
        ctx.addFishListener(autoFish);
        ctx.addTransactionListener(autoFish);
        ctx.addTickListener(autoFish);
        ctx.addItemUseListener(autoFish);
        ctx.addFlagListener(autoFish);
        ctx.addFlagListener(wtap);
        ctx.addTickListener(wtap);
        ctx.addMotionListener(wtap);
        ctx.addFlagListener(hitSelect);
        ctx.addTickListener(hitSelect);
        ctx.addMotionListener(hitSelect);
        ctx.addItemUseListener(hitSelect);
        ctx.addAttackListener(velocityHit);
        ctx.addTickListener(velocityHit);
        ctx.addMotionListener(velocityHit);
        ctx.addItemUseListener(blockHit);
        ctx.addFlagListener(blockHit);
        ctx.addMotionListener(blockHit);
        ctx.addTransactionListener(blockHit);
        ctx.addTickListener(blockHit);
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }
}
