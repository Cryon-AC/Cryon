package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.check.ViolationSink;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Cost of one check family per client tick on the network thread plus its drains: the corpus's legit traces (what a
 * server with honest players pays; {@code set=all} adds the cheat traces) replayed through {@link BenchSession} with
 * only {@code family} registered. One op is the whole set; {@link BenchMain} divides by its client ticks, so the
 * report is ns and bytes ({@code -prof gc}, {@code gc.alloc.rate.norm}) per client tick. {@code family=none} is the
 * context alone (trace decoding, PlayerContext, entity tracking), {@code all} is everything as the plugin wires it.
 * A family is a check class's simple name without {@code Checks} ({@code Wall}, {@code Prediction}, {@code KillAura}).
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MILLISECONDS)
@Warmup(iterations = 3, time = 3)
@Measurement(iterations = 5, time = 3)
@Fork(value = 1, jvmArgsAppend = {"-Xms1g", "-Xmx1g"})
public class ReplayBench {

    @Param({"none", "all"})
    public String family;

    @Param({"legit"})
    public String set;

    private final List<byte[]> traces = new ArrayList<>();
    private Predicate<Object> keep;

    @Setup(Level.Trial)
    public void setUp() throws IOException {
        traces.clear();
        traces.addAll(corpus(set.equals("legit")));
        keep = filter(family);
    }

    @Benchmark
    public long replay(Blackhole bh) throws IOException {
        ViolationSink sink = bh::consume;
        long n = 0;
        for (byte[] t : traces) {
            n += BenchSession.replay(t, keep, sink);
        }
        return n;
    }

    static Predicate<Object> filter(String family) {
        switch (family) {
            case "all":
                return c -> true;
            case "none":
                return c -> false;
            default:
                return c -> familyOf(c).equals(family);
        }
    }

    static String familyOf(Object check) {
        String name = check.getClass().getSimpleName();
        return name.endsWith("Checks") ? name.substring(0, name.length() - "Checks".length()) : name;
    }

    /** Client ticks in one op of {@code set} (the same for every family: the context counts them). */
    static long ticks(String set) throws IOException {
        long n = 0;
        for (byte[] t : corpus(set.equals("legit"))) {
            n += BenchSession.replay(t, c -> false, v -> { });
        }
        return n;
    }

    static List<byte[]> corpus(boolean legitOnly) throws IOException {
        List<byte[]> traces = new ArrayList<>();
        try (InputStream manifest = ReplayBench.class.getResourceAsStream("/corpus/corpus.tsv")) {
            for (String line : new String(CorpusBench.readAll(manifest), StandardCharsets.UTF_8).split("\n")) {
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                String[] cols = line.split("\t");
                if (legitOnly && !(cols.length > 1 && cols[1].equals("legit"))) {
                    continue;
                }
                try (InputStream in = ReplayBench.class.getResourceAsStream("/corpus/" + cols[0])) {
                    traces.add(CorpusBench.readAll(in));
                }
            }
        }
        return traces;
    }
}
