package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.wall.BlockSync;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Deterministic packet fuzzing (docs/FUZZ.md): {@link PacketFuzzer} streams through every replayable check, wired as
 * {@link CorpusTest#run} wires them (the trace writer and reader included).
 * <ul>
 *   <li>{@link #vanilla}: what an unmodified 1.8.9 client sends may raise no violation in the checks the model covers.</li>
 *   <li>{@link #chaos}: protocol-valid noise may raise anything, but nothing may throw.</li>
 *   <li>{@link #memory}: under chaos, what the context and its checks hold stops growing.</li>
 * </ul>
 * {@code -Dfuzz.seeds=N} sets the number of seeds (default 24), {@code -Dfuzz.seed=S} runs one seed, {@code
 * -Dfuzz.ticks=T} the ticks per seed. A failing seed writes its trace to {@code build/fuzz/} for {@code
 * :replay:traceSummary}; {@code build/fuzz-report.md} lists every run.
 */
class PacketFuzzTest {

    static final File OUT = new File("build/fuzz");
    static final File REPORT = new File("build/fuzz-report.md");

    /**
     * Checks whose verdicts are statistics of a person, not facts about what the client can send: the aim checks, the
     * combat score built on them, KillAuraF/G's snap onto the target (and back) and ScaffoldG's repeated build turn judge how a hand moves a
     * mouse, and the fuzzer's mouse is
     * a controller with tremor (vanilla-valid steps, M5, but no human). A flag there says nothing about the client model
     * and is not counted. Every other check must stay at 0 (or at its {@link #KNOWN} false positive).
     */
    static boolean notModelled(CheckType t) {
        return t.family().equals("Aim") || t.family().equals("CombatScore") || t == CheckType.KILLAURA_F
                || t == CheckType.KILLAURA_G || t == CheckType.SCAFFOLD_G;
    }

    /** Open false positives the fuzzer found, by check id: reported, not failed, until the owner's fix lands. */
    static final Map<String, String> KNOWN = new TreeMap<>();

    static {
        // Owned by other threads (Backtrack, Velocity) or a margin that moves only with real legit traces (CriticalsC).
        KNOWN.put("BacktrackE", "TCP loss (uplink or downlink stall of 200-800 ms) in a fight: a held view and a late "
                + "answer look the same; ~3 % of vanilla seeds, some confirmed (docs/FUZZ.md)");
        KNOWN.put("CriticalsC", "low frame rates (~30 fps): flying packets on the frame grid stretch the median fall "
                + "by 4-5 %; ~0.3 % of vanilla seeds (docs/FUZZ.md)");
        KNOWN.put("VelocityB", "knockback into a block the player placed a few ticks before, during a downlink stall; "
                + "1 unconfirmed flag in 600 seeds, cause not yet pinned down (docs/FUZZ.md)");
    }

    static final class Run {
        final long seed;
        final PacketFuzzer.Mode mode;
        final TreeMap<String, Integer> flags = new TreeMap<>();
        final TreeMap<String, Integer> confirmed = new TreeMap<>();
        final TreeMap<String, Long> firstAt = new TreeMap<>();
        final TreeMap<String, String> firstDetail = new TreeMap<>();
        final List<long[]> memory = new ArrayList<>();
        final List<String> memoryTop = new ArrayList<>();
        int[] counts;
        byte[] trace;
        Throwable failure;
        boolean hung;
        double seconds;

        Run(long seed, PacketFuzzer.Mode mode) {
            this.seed = seed;
            this.mode = mode;
        }

        String id() {
            return mode.name().toLowerCase(Locale.ROOT) + "-" + seed;
        }
    }

    /**
     * The trace's blocks as the plugin's prediction world answers them for a judged tick: a cell written within
     * {@link BlockSync#WINDOW_NANOS} of that tick (before or after it) is unknown, as a block the client may not have
     * the server's state of. A plain {@link TraceWorld} answers with the newest state, so a block placed a few ticks
     * after a move would stop that move when PredictionA judges it later.
     */
    static final class HistoryWorld implements com.rajozost.anticheat.core.movement.PredictionWorld {
        private final TraceWorld blocks;
        private final TraceWorld.LongIntMap written = new TraceWorld.LongIntMap();
        private long origin = Long.MIN_VALUE;
        private long tick;

        HistoryWorld(TraceWorld blocks) {
            this.blocks = blocks;
        }

        void written(long nanos, int x, int y, int z) {
            if (origin == Long.MIN_VALUE) {
                origin = nanos;
            }
            written.put(key(x, y, z), (int) ((nanos - origin) / 1_000_000L));
        }

        @Override
        public void at(long ackedSequence) {
        }

        @Override
        public void at(long ackedSequence, long tickNanos) {
            tick = tickNanos;
        }

        @Override
        public int state(int x, int y, int z) {
            int ms = written.get(key(x, y, z), Integer.MIN_VALUE);
            if (ms != Integer.MIN_VALUE && origin != Long.MIN_VALUE) {
                long sinceMs = (tick - origin) / 1_000_000L - ms;
                if (sinceMs < BlockSync.WINDOW_NANOS / 1_000_000L) {
                    return UNKNOWN;
                }
            }
            return blocks.state(x, y, z);
        }

        @Override
        public int depthStrider() {
            return blocks.depthStrider();
        }

        @Override
        public boolean alone(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
            return true;
        }

        private static long key(int x, int y, int z) {
            return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
        }
    }

    static byte[] trace(long seed, PacketFuzzer.Mode mode, int ticks, int[] counts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        String name = "fuzz-" + mode.name().toLowerCase(Locale.ROOT) + "-" + seed;
        try (TraceWriter w = new TraceWriter(out, "fuzz", UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)),
                name)) {
            PacketFuzzer f = new PacketFuzzer(seed, mode, ticks);
            f.run(w);
            if (counts != null) {
                System.arraycopy(f.counts, 0, counts, 0, counts.length);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    /** Seconds one seed may take before it counts as a hang (a check looping on what the stream sent). */
    static final int BUDGET_SECONDS = Integer.getInteger("fuzz.budget", 60);

    /**
     * {@link #runInline} on its own thread within {@link #BUDGET_SECONDS}: a seed that takes longer fails with the
     * stack it was in (the thread is left behind, so the caller stops after the first hang).
     */
    static Run run(long seed, PacketFuzzer.Mode mode, int ticks, int[] samples) {
        Run[] out = new Run[1];
        Thread worker = new Thread(() -> out[0] = runInline(seed, mode, ticks, samples), "fuzz-" + seed);
        worker.setDaemon(true);
        worker.start();
        try {
            worker.join(BUDGET_SECONDS * 1000L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        if (out[0] != null) {
            return out[0];
        }
        Run hung = new Run(seed, mode);
        hung.counts = new int[PacketFuzzer.KINDS.length];
        Throwable where = new IllegalStateException("still running after " + BUDGET_SECONDS + " s (hang)");
        where.setStackTrace(worker.getStackTrace());
        hung.failure = where;
        hung.hung = true;
        hung.trace = trace(seed, mode, ticks, null);
        hung.seconds = BUDGET_SECONDS;
        return hung;
    }

    /** One seed through every check; {@code samples}: client ticks at which the reachable state is measured. */
    static Run runInline(long seed, PacketFuzzer.Mode mode, int ticks, int[] samples) {
        Run run = new Run(seed, mode);
        long start = System.nanoTime();
        run.counts = new int[PacketFuzzer.KINDS.length];
        try {
            run.trace = trace(seed, mode, ticks, run.counts);
            CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
            byte[] bytes = run.trace;
            long[] clock = new long[1];
            com.rajozost.anticheat.core.check.ViolationSink record = v -> {
                String id = v.check.id();
                run.flags.merge(id, 1, Integer::sum);
                if (v.confirmed) {
                    run.confirmed.merge(id, 1, Integer::sum);
                }
                if (!run.firstAt.containsKey(id)) {
                    run.firstAt.put(id, clock[0]);
                    run.firstDetail.put(id, String.valueOf(v.detail));
                }
            };
            // The checks CorpusTest does not wire, wired as the plugin runs them: PredictionA's family and Phase drain
            // against the trace's blocks every tick (as TraceSummaryTest), InventoryChecks on the context.
            TraceWorld world = new TraceWorld();
            TraceBlockView view = new TraceBlockView(world);
            HistoryWorld history = new HistoryWorld(world);
            PredictionChecks prediction = new PredictionChecks(() -> cfg, record);
            PhaseChecks phase = new PhaseChecks(() -> cfg, record);
            InventoryChecks inventory = new InventoryChecks(() -> cfg, record);
            ConnectionEvents tap = new NoOpConnectionEvents() {
                @Override
                public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                         float yaw, float pitch, boolean onGround) {
                    clock[0] = nanos;
                }

                @Override
                public void traceBlock(long nanos, int x, int y, int z, int state) {
                    world.block(x, y, z, state);
                    view.written(nanos, x, y, z);
                    history.written(nanos, x, y, z);
                }
            };
            CorpusTest.run("", run.id(), () -> new ByteArrayInputStream(bytes), "legit", "-", () -> cfg,
                    new CorpusTest.Probe() {
                        @Override
                        public void onViolation(Violation v) {
                            record.onViolation(v);
                        }

                        @Override
                        public ConnectionEvents tap() {
                            return tap;
                        }

                        @Override
                        public void attach(PlayerContext ctx) {
                            ctx.addTickListener((p, nanos) -> {
                                if (p.self().hasPosition() && p.self().positionExact()) {
                                    world.position(p.self().x(), p.self().y(), p.self().z(), p.self().onGround());
                                }
                            });
                            ctx.addListeners(prediction);
                            ctx.addTickListener((p, nanos) -> prediction.drain(history));
                            ctx.addListeners(phase);
                            ctx.addTickListener((p, nanos) -> {
                                view.at(nanos);
                                phase.drain(view, false);
                            });
                            ctx.addListeners(inventory);
                            if (samples == null) {
                                return;
                            }
                            int[] tick = new int[1];
                            ctx.addTickListener((p, nanos) -> {
                                tick[0]++;
                                for (int s : samples) {
                                    if (tick[0] == s) {
                                        ReachableState st = ReachableState.measure(p);
                                        run.memory.add(new long[]{s, st.total});
                                        run.memoryTop.add(st.top(6));
                                    }
                                }
                            });
                        }

                        @Override
                        public void summary(String line) {
                        }
                    });
        } catch (Throwable t) {
            run.failure = t;
        }
        run.seconds = (System.nanoTime() - start) / 1e9;
        return run;
    }

    static long[] seeds(long base) {
        String one = System.getProperty("fuzz.seed");
        if (one != null) {
            return new long[]{Long.parseLong(one)};
        }
        int n = Integer.getInteger("fuzz.seeds", 24);
        long[] s = new long[n];
        for (int i = 0; i < n; i++) {
            s[i] = base + i;
        }
        return s;
    }

    static int ticks(int def) {
        return Integer.getInteger("fuzz.ticks", def);
    }

    @Test
    void vanilla() {
        List<String> problems = new ArrayList<>();
        List<String> known = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        for (long seed : seeds(1)) {
            Run r = run(seed, PacketFuzzer.Mode.VANILLA, ticks(2400), null);
            progress(r);
            runs.add(r);
            for (int i = 0; i < total.length; i++) {
                total[i] += r.counts[i];
            }
            if (r.failure != null) {
                problems.add(r.id() + ": " + (r.hung ? "hung" : "threw") + " " + stack(r.failure));
                dump(r);
                if (r.hung) {
                    break;
                }
                continue;
            }
            boolean bad = false;
            for (Map.Entry<String, Integer> e : r.flags.entrySet()) {
                CheckType t = CheckType.byId(e.getKey());
                if (t != null && notModelled(t)) {
                    continue;
                }
                if (KNOWN.containsKey(e.getKey())) {
                    known.add(String.format(Locale.ROOT, "%s: %s %d (%d confirmed): known, %s", r.id(), e.getKey(),
                            e.getValue(), r.confirmed.getOrDefault(e.getKey(), 0), KNOWN.get(e.getKey())));
                    continue;
                }
                bad = true;
                problems.add(String.format(Locale.ROOT, "%s: %s %d (%d confirmed; first at %.2f s: %s)", r.id(),
                        e.getKey(), e.getValue(), r.confirmed.getOrDefault(e.getKey(), 0), r.firstAt.get(e.getKey()) / 1e9, r.firstDetail.get(e.getKey())));
            }
            if (bad) {
                dump(r);
            }
            r.trace = null; // the report keeps every run, the heap only failing traces (on disk)
        }
        report("Vanilla", runs, total, problems);
        note(known);
        if (System.getProperty("fuzz.seed") == null) {
            // Every requested packet type is in the streams.
            for (int k : new int[]{PacketFuzzer.K_FLYING, PacketFuzzer.K_POS, PacketFuzzer.K_LOOK,
                    PacketFuzzer.K_POS_LOOK, PacketFuzzer.K_TX, PacketFuzzer.K_KEEPALIVE, PacketFuzzer.K_ATTACK,
                    PacketFuzzer.K_INTERACT, PacketFuzzer.K_PLACE, PacketFuzzer.K_USE, PacketFuzzer.K_DIG,
                    PacketFuzzer.K_HELD, PacketFuzzer.K_ABILITIES}) {
                assertTrue(total[k] > 0, "vanilla fuzz never sent " + PacketFuzzer.KINDS[k]);
            }
        }
        if (!problems.isEmpty()) {
            fail("vanilla fuzz (seed-reproducible: -Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
        }
    }

    @Test
    void chaos() {
        List<String> problems = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        for (long seed : seeds(1_000_001)) {
            Run r = run(seed, PacketFuzzer.Mode.CHAOS, ticks(2400), null);
            progress(r);
            runs.add(r);
            for (int i = 0; i < total.length; i++) {
                total[i] += r.counts[i];
            }
            if (r.failure != null) {
                problems.add(r.id() + ": " + (r.hung ? "hung" : "threw") + " " + stack(r.failure));
                dump(r);
                if (r.hung) {
                    break;
                }
            }
            r.trace = null;
        }
        report("Chaos", runs, total, problems);
        if (!problems.isEmpty()) {
            fail("chaos fuzz (seed-reproducible: -Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
        }
    }

    /**
     * Long chaos runs: the reachable state at 1/4 of the run is the warm-up (every bounded buffer full), from there to
     * the end it may grow by at most 10 % (plus 2,000 units for the entities and windows the run happens to hold).
     */
    @Test
    void memory() {
        int ticks = Integer.getInteger("fuzz.memory.ticks", 24_000);
        List<String> problems = new ArrayList<>();
        List<Run> runs = new ArrayList<>();
        int[] total = new int[PacketFuzzer.KINDS.length];
        String one = System.getProperty("fuzz.seed");
        long[] seeds = one != null ? new long[]{Long.parseLong(one)} : new long[]{2_000_001, 2_000_002};
        for (long seed : seeds) {
            Run r = run(seed, PacketFuzzer.Mode.CHAOS, ticks, new int[]{ticks / 4, ticks / 2, ticks * 3 / 4, ticks});
            runs.add(r);
            if (r.failure != null) {
                problems.add(r.id() + ": threw " + stack(r.failure));
                continue;
            }
            if (r.memory.size() < 2) {
                problems.add(r.id() + ": only " + r.memory.size() + " samples");
                continue;
            }
            long warm = r.memory.get(0)[1];
            long end = r.memory.get(r.memory.size() - 1)[1];
            if (end > warm * 1.10D + 2_000) {
                problems.add(String.format(Locale.ROOT, "%s: reachable state grew %d -> %d units (%s -> %s)", r.id(),
                        warm, end, r.memoryTop.get(0), r.memoryTop.get(r.memoryTop.size() - 1)));
            }
        }
        report("Memory", runs, total, problems);
        if (!problems.isEmpty()) {
            fail("memory fuzz:\n  " + String.join("\n  ", problems));
        }
    }

    /** The same seed writes the same bytes: every failure reproduces from its seed alone. */
    @Test
    void deterministic() {
        for (PacketFuzzer.Mode m : PacketFuzzer.Mode.values()) {
            byte[] a = trace(42, m, 600, null);
            byte[] b = trace(42, m, 600, null);
            assertArrayEquals(sha(a), sha(b), m + ": seed 42 wrote two different streams");
        }
    }

    private static byte[] sha(byte[] b) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(b);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** One line per finished seed in {@code build/fuzz-progress.txt}, so a long run can be followed. */
    private static void progress(Run r) {
        try {
            Files.write(new File("build/fuzz-progress.txt").toPath(), String.format(Locale.ROOT, "%s %.1fs %s%n",
                    r.id(), r.seconds, r.failure != null ? (r.hung ? "HUNG" : "THREW") : r.flags.size() + " checks flagged")
                    .getBytes(StandardCharsets.UTF_8), java.nio.file.StandardOpenOption.CREATE,
                    java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String stack(Throwable t) {
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        String[] lines = w.toString().split("\n");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(14, lines.length); i++) {
            b.append(i == 0 ? "" : "\n      ").append(lines[i].trim());
        }
        return b.toString();
    }

    private static void dump(Run r) {
        if (r.trace == null) {
            return;
        }
        try {
            Files.createDirectories(OUT.toPath());
            Files.write(new File(OUT, "fuzz-" + r.id() + ".actrace").toPath(), r.trace);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Known false positives (not failed), listed under the vanilla report. */
    private static synchronized void note(List<String> known) {
        if (known.isEmpty()) {
            return;
        }
        StringBuilder b = new StringBuilder("Known false positives (not failed):\n");
        for (String k : known) {
            b.append("\n- ").append(k);
        }
        b.append("\n\n");
        System.out.print(b);
        try {
            Files.write(REPORT.toPath(), b.toString().getBytes(StandardCharsets.UTF_8),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static synchronized void report(String title, List<Run> runs, int[] total, List<String> problems) {
        StringBuilder b = new StringBuilder();
        b.append("### Packet fuzz: ").append(title).append("\n\n");
        b.append(problems.isEmpty() ? "OK" : problems.size() + " problems").append(", ").append(runs.size())
                .append(" seeds\n\n");
        if (total != null && Arrays.stream(total).sum() > 0) {
            b.append("Packets:");
            for (int i = 0; i < total.length; i++) {
                if (total[i] > 0) {
                    b.append(' ').append(PacketFuzzer.KINDS[i]).append(' ').append(total[i]);
                }
            }
            b.append("\n\n");
        }
        // Every check's flags over all seeds; rows only for seeds that threw, were sampled, or (vanilla) flagged.
        TreeMap<String, Integer> all = new TreeMap<>();
        double seconds = 0;
        for (Run r : runs) {
            r.flags.forEach((k, v) -> all.merge(k, v, Integer::sum));
            seconds += r.seconds;
        }
        b.append(String.format(Locale.ROOT, "%.1f s in all. Flags over all seeds: %s\n\n", seconds,
                all.isEmpty() ? "-" : all.toString()));
        b.append("| seed | s | flags | memory |\n|---|---|---|---|\n");
        boolean vanilla = title.equals("Vanilla");
        for (Run r : runs) {
            if (r.failure == null && r.memory.isEmpty() && !(vanilla && !r.flags.isEmpty())) {
                continue;
            }
            StringBuilder mem = new StringBuilder();
            for (long[] m : r.memory) {
                mem.append(mem.length() == 0 ? "" : " ").append(m[0]).append(':').append(m[1]);
            }
            b.append("| ").append(r.id()).append(" | ").append(String.format(Locale.ROOT, "%.1f", r.seconds))
                    .append(" | ").append(r.failure != null ? "THREW " + r.failure : r.flags.isEmpty() ? "-"
                            : r.flags.toString()).append(" | ").append(mem).append(" |\n");
        }
        for (String p : problems) {
            b.append("\n- ").append(p.replace("\n", " "));
        }
        b.append("\n\n");
        System.out.print(b);
        try {
            Files.createDirectories(REPORT.getAbsoluteFile().getParentFile().toPath());
            Files.write(REPORT.toPath(), b.toString().getBytes(StandardCharsets.UTF_8),
                    REPORT.exists() ? new java.nio.file.OpenOption[]{java.nio.file.StandardOpenOption.APPEND}
                            : new java.nio.file.OpenOption[0]);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
