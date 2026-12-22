package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.tracking.TrackedPlayer;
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
 *   <li>{@link #trackedViewHoldsWhatTheClientShows}: the entity tracker never loses where the client shows a player.</li>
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

    /**
     * An open false positive the fuzzer found: reported, not failed, until its fix lands, but capped. On CI's run
     * (the default seeds, {@link #CI_SEEDS} of them) more than {@code maxSeeds} flagged seeds fail the test, so a known
     * false positive cannot quietly grow.
     */
    static final class Known {
        final int maxSeeds;
        final String why;

        Known(int maxSeeds, String why) {
            this.maxSeeds = maxSeeds;
            this.why = why;
        }

        @Override
        public String toString() {
            return why;
        }
    }

    /** The number of vanilla and chaos seeds CI runs ({@code :replay:fuzz}); the {@link Known} caps are for it. */
    static final int CI_SEEDS = 300;

    /** Open false positives the fuzzer found, by check id (see {@link Known}). */
    static final Map<String, Known> KNOWN = new TreeMap<>();

    static {
        KNOWN.put("BacktrackA", new Known(2, "#131: a steady 10-20 fps in a fight with jitter; answers wait up to a "
                + "frame while the ticks still look smooth"));
        KNOWN.put("BacktrackE", new Known(7, "#132: a TCP stall in a fight: a downlink stall is a held view (counted "
                + "once), an uplink stall longer than two retransmission timeouts is judged by arrival"));
        KNOWN.put("BlinkA", new Known(0, "an uplink TCP stall of about a second; log only by design: cannot be told "
                + "from TCP retransmission (STATUS.md)"));
        KNOWN.put("CriticalsC", new Known(3, "#82: low frame rates; flying packets on the frame grid stretch the "
                + "median fall"));
        KNOWN.put("VelocityB", new Known(0, "#124: knockback into a block placed a few ticks before, during a "
                + "downlink stall"));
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
        java.util.List<long[]> conditions = new ArrayList<>();
        int frameRateChanges;
        int serverLagSpikes;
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

    static byte[] trace(long seed, PacketFuzzer.Mode mode, int ticks, Run into) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 20);
        String name = "fuzz-" + mode.name().toLowerCase(Locale.ROOT) + "-" + seed;
        try (TraceWriter w = new TraceWriter(out, "fuzz", UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)),
                name)) {
            PacketFuzzer f = new PacketFuzzer(seed, mode, ticks);
            f.run(w);
            if (into != null) {
                System.arraycopy(f.counts, 0, into.counts, 0, into.counts.length);
                into.frameRateChanges = f.frameRateChanges;
                into.serverLagSpikes = f.serverLagSpikes;
                into.conditions = f.conditions;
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
            run.trace = trace(seed, mode, ticks, run);
            CheckConfig cfg = CorpusTest.withDisplace(CheckConfig.defaults());
            byte[] bytes = run.trace;
            long[] clock = new long[1];
            ConnectionEvents tap = new NoOpConnectionEvents() {
                @Override
                public void clientFlying(long nanos, boolean hasPos, double x, double y, double z, boolean hasLook,
                                         float yaw, float pitch, boolean onGround) {
                    clock[0] = nanos;
                }
            };
            CorpusTest.run("", run.id(), () -> new ByteArrayInputStream(bytes), "legit", "-", () -> cfg,
                    new CorpusTest.Probe() {
                        @Override
                        public void onViolation(Violation v) {
                            String id = v.check.id();
                            run.flags.merge(id, 1, Integer::sum);
                            if (v.confirmed) {
                                run.confirmed.merge(id, 1, Integer::sum);
                            }
                            if (!run.firstAt.containsKey(id)) {
                                run.firstAt.put(id, clock[0]);
                                run.firstDetail.put(id, String.valueOf(v.detail));
                            }
                        }

                        @Override
                        public ConnectionEvents tap() {
                            return tap;
                        }

                        @Override
                        public void attach(PlayerContext ctx) {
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
        // -Dfuzz.offset=N explores seeds beyond the ones CI runs (base + N, base + N + 1, ...).
        long first = base + Long.getLong("fuzz.offset", 0L);
        long[] s = new long[n];
        for (int i = 0; i < n; i++) {
            s[i] = first + i;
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
        Map<String, Integer> knownSeeds = new TreeMap<>();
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
                long at = r.firstAt.get(e.getKey());
                String line = String.format(Locale.ROOT, "%s: %s %d (%d confirmed; first at %.2f s during %s: %s)",
                        r.id(), e.getKey(), e.getValue(), r.confirmed.getOrDefault(e.getKey(), 0), at / 1e9,
                        during(r, at), r.firstDetail.get(e.getKey()));
                if (KNOWN.containsKey(e.getKey())) {
                    dump(r);
                    known.add(line);
                    knownSeeds.merge(e.getKey(), 1, Integer::sum);
                    continue;
                }
                bad = true;
                problems.add(line);
            }
            if (bad) {
                dump(r);
            }
            r.trace = null; // the report keeps every run, the heap only failing traces (on disk)
        }
        if (ciRun()) {
            for (Map.Entry<String, Integer> e : knownSeeds.entrySet()) {
                Known k = KNOWN.get(e.getKey());
                if (e.getValue() > k.maxSeeds) {
                    problems.add(String.format(Locale.ROOT, "%s: known false positive grew: %d of %d seeds flagged, "
                            + "at most %d allowed (%s)", e.getKey(), e.getValue(), CI_SEEDS, k.maxSeeds, k.why));
                }
            }
        }
        report("Vanilla", runs, total, problems);
        note(known, knownSeeds);
        if (System.getProperty("fuzz.seed") == null) {
            // Every requested packet type is in the streams.
            // C03-C06, C0F, C00, C02 (attack and interact), C08 (block and use), C07, C09, C13, C0B, C0E, and the
            // packets around them (C0A, C0D, C16) and from the server (S08, S12).
            for (int k : new int[]{PacketFuzzer.K_FLYING, PacketFuzzer.K_POS, PacketFuzzer.K_LOOK,
                    PacketFuzzer.K_POS_LOOK, PacketFuzzer.K_TX, PacketFuzzer.K_KEEPALIVE, PacketFuzzer.K_ATTACK,
                    PacketFuzzer.K_INTERACT, PacketFuzzer.K_PLACE, PacketFuzzer.K_USE, PacketFuzzer.K_DIG,
                    PacketFuzzer.K_HELD, PacketFuzzer.K_ABILITIES, PacketFuzzer.K_ACTION, PacketFuzzer.K_CLICK,
                    PacketFuzzer.K_SWING, PacketFuzzer.K_CLOSE, PacketFuzzer.K_STATUS, PacketFuzzer.K_TELEPORT,
                    PacketFuzzer.K_VELOCITY}) {
                assertTrue(total[k] > 0, "vanilla fuzz never sent " + PacketFuzzer.KINDS[k]);
            }
        }
        if (!problems.isEmpty()) {
            fail("vanilla fuzz (reproduce one: ./gradlew :replay:fuzz --tests '*PacketFuzzTest.vanilla' "
                    + "-Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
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
            fail("chaos fuzz (reproduce one: ./gradlew :replay:fuzz --tests '*PacketFuzzTest.chaos' "
                    + "-Dfuzz.seed=<n>):\n  " + String.join("\n  ", problems));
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

    /**
     * The tracked view holds the truth: at the end of every tick, whatever the ping, jitter, stalls and lag spikes, the
     * position the client shows the other player at lies in one of {@link TrackedPlayer}'s branches. Reach, Hitbox,
     * Misplace and Backtrack are exact only while it does. A clean model misses by 0; 1e-9 is rounding.
     */
    @Test
    void trackedViewHoldsWhatTheClientShows() {
        List<String> problems = new ArrayList<>();
        long[] judged = new long[1];
        for (long seed : seeds(1)) {
            PacketFuzzer f = new PacketFuzzer(seed, PacketFuzzer.Mode.VANILLA, ticks(2400));
            f.shown = new ArrayList<>();
            PlayerContext ctx = new PlayerContext(new UUID(0L, seed), "fuzz");
            List<double[]> views = new ArrayList<>();
            ctx.addTickListener((p, nanos) -> {
                TrackedPlayer t = p.entities().get(PacketFuzzer.TARGET);
                boolean known = t != null && t.spawnedOnClient(p.latency().ackedSequence()) && !t.degraded();
                double[] view = known ? new double[4 * t.branchCount()] : null;
                for (int b = 0; known && b < t.branchCount(); b++) {
                    view[4 * b] = t.branchX(b);
                    view[4 * b + 1] = t.branchY(b);
                    view[4 * b + 2] = t.branchZ(b);
                    view[4 * b + 3] = t.branchRadius(b);
                }
                views.add(view);
            });
            f.run(ctx);
            for (int i = 0; i < Math.min(views.size(), f.shown.size()); i++) {
                double[] view = views.get(i);
                double[] at = f.shown.get(i);
                if (view == null || at == null) {
                    continue;
                }
                judged[0]++;
                double off = Double.POSITIVE_INFINITY;
                for (int b = 0; b < view.length; b += 4) {
                    double dx = view[b] - at[0];
                    double dy = view[b + 1] - at[1];
                    double dz = view[b + 2] - at[2];
                    off = Math.min(off, Math.sqrt(dx * dx + dy * dy + dz * dz) - view[b + 3]);
                }
                if (off > 1.0E-9D) {
                    problems.add(String.format(Locale.ROOT, "vanilla-%d tick %d: shown at %.5f %.5f %.5f, %.6f outside"
                            + " every branch (%d)", seed, i, at[0], at[1], at[2], off, view.length / 4));
                    break;
                }
            }
        }
        assertTrue(judged[0] > 0, "no tick had a tracked player");
        if (!problems.isEmpty()) {
            fail("tracked view:\n  " + String.join("\n  ", problems));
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

    /** True for CI's run: the default seeds and ticks, where the {@link Known} caps hold. */
    static boolean ciRun() {
        return System.getProperty("fuzz.seed") == null && Integer.getInteger("fuzz.seeds", 24) == CI_SEEDS
                && Long.getLong("fuzz.offset", 0L) == 0L && System.getProperty("fuzz.ticks") == null;
    }

    /** The conditions of the run in the 3 s up to {@code at} (stream nanos): the frame rate, stalls, lag spikes. */
    static String during(Run r, long at) {
        StringBuilder b = new StringBuilder();
        for (long[] c : r.conditions) {
            if (c[0] <= at && c[1] >= at - 3_000_000_000L) {
                b.append(b.length() == 0 ? "" : ", ");
                if (c[2] == PacketFuzzer.C_FPS) {
                    b.append(c[3]).append(" fps");
                } else {
                    b.append(PacketFuzzer.CONDITIONS[(int) c[2]]).append(' ').append(c[3]).append(" ms ")
                            .append(String.format(Locale.ROOT, "%.1f s before", (at - c[0]) / 1e9));
                }
            }
        }
        return b.length() == 0 ? "-" : b.toString();
    }

    /** Known false positives (not failed), listed under the vanilla report. */
    private static synchronized void note(List<String> known, Map<String, Integer> seeds) {
        if (known.isEmpty()) {
            return;
        }
        StringBuilder b = new StringBuilder("Known false positives (not failed; seeds flagged / allowed on CI's run): ");
        seeds.forEach((k, v) -> b.append(k).append(' ').append(v).append('/').append(KNOWN.get(k).maxSeeds)
                .append("  "));
        b.append('\n');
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
        long rateChanges = 0;
        long lagSpikes = 0;
        for (Run r : runs) {
            r.flags.forEach((k, v) -> all.merge(k, v, Integer::sum));
            seconds += r.seconds;
            rateChanges += r.frameRateChanges;
            lagSpikes += r.serverLagSpikes;
        }
        long packets = total == null ? 0 : Arrays.stream(total).asLongStream().sum();
        if (rateChanges + lagSpikes > 0) {
            b.append(String.format(Locale.ROOT, "Conditions: %d frame-rate changes, %d server lag spikes.\n\n",
                    rateChanges, lagSpikes));
        }
        b.append(String.format(Locale.ROOT, "%.1f s in all (generate, write, read and replay through every check%s). "
                        + "Flags over all seeds: %s\n\n", seconds,
                packets > 0 && seconds > 0 ? String.format(Locale.ROOT, ": %.1f us per packet", seconds * 1e6 / packets)
                        : "", all.isEmpty() ? "-" : all.toString()));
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
