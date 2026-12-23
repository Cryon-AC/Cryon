package com.rajozost.anticheat.replay;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;

import org.junit.jupiter.api.Test;

/**
 * CI guard against performance regressions: replays the whole corpus with the checks (as {@link CorpusBench} wires
 * them) and with PredictionA's physics engine, and fails the build if a cost rose more than its tolerance above
 * {@code perf-baseline.properties}. Measured per client tick:
 * <ul>
 *   <li>{@code alloc.checks}: heap bytes the checks allocate (deterministic enough to hold to 25 %);</li>
 *   <li>{@code alloc.prediction}: heap bytes PredictionA allocates;</li>
 *   <li>{@code sims.prediction}: one-tick physics simulations PredictionA runs (exact count, 15 %);</li>
 *   <li>{@code cpu.ratio}: CPU of checks + prediction over CPU of reading the trace alone. Reported only: on shared
 *       CI runners it swung from 15 to 40 between two runs of the same code, so it cannot gate a build. The
 *       allocation and simulation counts above are exact to the byte between runs and carry the guard.</li>
 * </ul>
 * Baselines are kept per Java version ({@code 17.alloc.checks}: the CI's JDK 17, {@code 21.*}: a local JDK 21), since
 * the JIT allocates differently and the CPU ratio depends on the machine; a version without one is only reported.
 * A cost that fell is fine. After an intended change: {@code PERF_GUARD_UPDATE=1 ./gradlew :replay:test --tests
 * '*PerfGuardTest*'} writes the new baseline into {@code src/test/resources}. See {@code docs/PERFORMANCE.md}.
 */
class PerfGuardTest {

    private static final String BASELINE = "/perf-baseline.properties";
    private static final Map<String, Double> TOLERANCE = new LinkedHashMap<>();

    static {
        TOLERANCE.put("alloc.checks", 0.25D);
        TOLERANCE.put("alloc.prediction", 0.25D);
        TOLERANCE.put("sims.prediction", 0.15D);
    }

    /** Bytes of slack on top of the share, so a tiny baseline (near 0 B/tick) does not fail on noise. */
    private static final double ALLOC_FLOOR = 16.0D;
    private static final int ROUNDS = 2;

    @Test
    void costsStayWithinBaseline() throws IOException {
        List<byte[]> traces = new ArrayList<>();
        try (InputStream manifest = PerfGuardTest.class.getResourceAsStream("/corpus/corpus.tsv")) {
            for (String line : new String(CorpusBench.readAll(manifest), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                try (InputStream in = PerfGuardTest.class.getResourceAsStream("/corpus/" + line.split("\t")[0])) {
                    traces.add(CorpusBench.readAll(in));
                }
            }
        }
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        long tid = Thread.currentThread().getId();
        ViolationSink ignore = v -> { };
        // Warm-up (JIT), then measured rounds.
        for (byte[] t : traces) {
            CorpusBench.replay(t, ignore, true);
            prediction(t, true);
            prediction(t, false);
        }
        long readerCpu = 0;
        long contextAlloc = 0;
        long checksCpu = 0;
        long checksAlloc = 0;
        long predictionCpu = 0;
        long predictionAlloc = 0;
        long worldAlloc = 0;
        long ticks = 0;
        long predictionTicks = 0;
        long sims = 0;
        for (int r = 0; r < ROUNDS; r++) {
            for (byte[] t : traces) {
                long c0 = mx.getCurrentThreadCpuTime();
                new TraceReader(new ByteArrayInputStream(t)).replay(new NoOpConnectionEvents());
                readerCpu += mx.getCurrentThreadCpuTime() - c0;

                long a0 = mx.getThreadAllocatedBytes(tid);
                CorpusBench.replay(t, ignore, false);
                contextAlloc += mx.getThreadAllocatedBytes(tid) - a0;

                c0 = mx.getCurrentThreadCpuTime();
                a0 = mx.getThreadAllocatedBytes(tid);
                ticks += CorpusBench.replay(t, ignore, true);
                checksCpu += mx.getCurrentThreadCpuTime() - c0;
                checksAlloc += mx.getThreadAllocatedBytes(tid) - a0;

                a0 = mx.getThreadAllocatedBytes(tid);
                prediction(t, false);
                worldAlloc += mx.getThreadAllocatedBytes(tid) - a0;

                c0 = mx.getCurrentThreadCpuTime();
                a0 = mx.getThreadAllocatedBytes(tid);
                long[] p = prediction(t, true);
                predictionCpu += mx.getCurrentThreadCpuTime() - c0;
                predictionAlloc += mx.getThreadAllocatedBytes(tid) - a0;
                predictionTicks += p[0];
                sims += p[1];
            }
        }
        Map<String, Double> now = new LinkedHashMap<>();
        // The context alone (no checks), and the test's block world, are the replay's, not the checks'.
        now.put("alloc.checks", Math.max(0.0D, (double) (checksAlloc - contextAlloc) / ticks));
        now.put("alloc.prediction", Math.max(0.0D, (double) (predictionAlloc - worldAlloc) / predictionTicks));
        now.put("sims.prediction", (double) sims / predictionTicks);
        now.put("cpu.ratio", (double) (checksCpu + predictionCpu) / Math.max(1L, readerCpu));

        Properties base = new Properties();
        try (InputStream in = PerfGuardTest.class.getResourceAsStream(BASELINE)) {
            if (in != null) {
                base.load(in);
            }
        }
        // Per Java version: the JIT's escape analysis (allocation) and the machine (CPU ratio) differ between the CI's
        // JDK 17 and a local JDK 21. A version without a baseline is only reported.
        String jdk = javaMajor();
        StringBuilder report = new StringBuilder();
        report.append("JDK ").append(jdk).append('\n');
        List<String> over = new ArrayList<>();
        for (Map.Entry<String, Double> e : now.entrySet()) {
            String key = e.getKey();
            double value = e.getValue();
            String b = base.getProperty(jdk + "." + key);
            if (b == null || !TOLERANCE.containsKey(key)) {
                report.append(String.format(Locale.ROOT, "%-18s %10.2f (%s)%n", key, value,
                        b == null ? "no baseline" : "reported only, baseline " + b));
                continue;
            }
            double baseline = Double.parseDouble(b);
            double limit = baseline * (1.0D + TOLERANCE.get(key)) + (key.startsWith("alloc") ? ALLOC_FLOOR : 0.0D);
            report.append(String.format(Locale.ROOT, "%-18s %10.2f baseline %10.2f limit %10.2f%n", key, value,
                    baseline, limit));
            if (value > limit) {
                over.add(String.format(Locale.ROOT, "%s %.2f > %.2f (baseline %.2f +%.0f %%)", key, value, limit,
                        baseline, TOLERANCE.get(key) * 100.0D));
            }
        }
        System.out.print(report);
        Path dir = Paths.get("build");
        Files.createDirectories(dir);
        Files.write(dir.resolve("perf-guard.txt"), report.toString().getBytes(StandardCharsets.UTF_8));
        if ("1".equals(System.getenv("PERF_GUARD_UPDATE"))) {
            Properties out = new Properties();
            out.putAll(base);
            for (Map.Entry<String, Double> e : now.entrySet()) {
                out.setProperty(jdk + "." + e.getKey(), String.format(Locale.ROOT, "%.2f", e.getValue()));
            }
            try (OutputStream o = Files.newOutputStream(Paths.get("src/test/resources/perf-baseline.properties"))) {
                out.store(o, "PerfGuardTest baseline (per client tick); regenerate with PERF_GUARD_UPDATE=1");
            }
            return;
        }
        assertTrue(over.isEmpty(), "Performance regression (see docs/PERFORMANCE.md): " + over + "\n" + report);
    }

    /** "17", "21", ... ("1.8" style versions give "8"). */
    static String javaMajor() {
        String v = System.getProperty("java.specification.version", "?");
        return v.startsWith("1.") ? v.substring(2) : v;
    }

    /**
     * Replays one trace through PredictionA (with the trace's blocks), or only the block world without it; returns
     * {ticks, simulations}.
     */
    private static long[] prediction(byte[] trace, boolean withPrediction) throws IOException {
        CheckConfig cfg = CheckConfig.defaults();
        PredictionChecks prediction = new PredictionChecks(() -> cfg, v -> { });
        TraceWorld world = new TraceWorld();
        TraceReader reader = new TraceReader(new ByteArrayInputStream(trace));
        PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
        long[] ticks = new long[1];
        ctx.addTickListener((p, nanos) -> {
            ticks[0]++;
            if (p.self().hasPosition() && p.self().positionExact()) {
                world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
            }
        });
        if (withPrediction) {
            ctx.addTickListener(prediction);
            ctx.addMotionListener(prediction);
            ctx.addItemUseListener(prediction);
            ctx.addAttackListener(prediction);
            ctx.addFlagListener(prediction);
            ctx.addHealthListener(prediction);
            ctx.addTickListener((p, nanos) -> prediction.drain(world));
        }
        reader.replay(new ConnectionEventsTee(ctx, new NoOpConnectionEvents() {
            @Override
            public void traceBlock(long nanos, int x, int y, int z, int state) {
                world.block(x, y, z, state);
            }

            @Override
            public void traceChunk(long nanos, int kind, int chunkX, int chunkZ) {
                world.chunk(kind, chunkX, chunkZ, ctx.latency().sentSequence());
            }
        }));
        return new long[] {ticks[0], prediction.simulations()};
    }
}
