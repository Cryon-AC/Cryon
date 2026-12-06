package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Opt-in research tool for PingSpoofG: per trace under -Danswergap=<dir>, every 5 s the fastest transaction answer of
 * the last 30 s minus the fastest keep-alive answer of the same 30 s (ms), with the sample counts. Output in
 * -Danswergap.out=<file>.
 */
class AnswerGapStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "answergap", matches = ".+")
    void stats() throws Exception {
        try (PrintWriter out = new PrintWriter(System.getProperty("answergap.out", "answergap.tsv"), "UTF-8")) {
            out.println("file\tjudgements\tkeepalives\tmaxGapMs\tp99GapMs\tmedianGapMs\tminTxMs\tminKaMs");
            walk(new File(System.getProperty("answergap")), out);
        }
    }

    private static void walk(File dir, PrintWriter out) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                walk(f, out);
            } else if (f.getName().endsWith(".actrace")) {
                PlayerContext ctx = new PlayerContext(UUID.randomUUID(), "p");
                List<long[]> tx = new ArrayList<>();
                List<long[]> ka = new ArrayList<>();
                ctx.addTransactionListener((p, seq, rtt, nanos) -> tx.add(new long[]{nanos, rtt}));
                ctx.addKeepAliveListener((p, rtt, nanos) -> ka.add(new long[]{nanos, rtt}));
                try (InputStream in = new BufferedInputStream(new FileInputStream(f))) {
                    new TraceReader(in).replay(ctx);
                } catch (java.io.EOFException e) {
                    // cut off
                }
                List<Double> gaps = new ArrayList<>();
                long minTx = Long.MAX_VALUE;
                long minKa = Long.MAX_VALUE;
                if (!tx.isEmpty()) {
                    long start = tx.get(0)[0];
                    long end = tx.get(tx.size() - 1)[0];
                    for (long t = start + 30_000_000_000L; t <= end; t += 5_000_000_000L) {
                        long mt = Long.MAX_VALUE;
                        long mk = Long.MAX_VALUE;
                        int nt = 0;
                        int nk = 0;
                        for (long[] s : tx) {
                            if (s[0] <= t && t - s[0] < 30_000_000_000L) {
                                mt = Math.min(mt, s[1]);
                                nt++;
                            }
                        }
                        for (long[] s : ka) {
                            if (s[0] <= t && t - s[0] < 30_000_000_000L) {
                                mk = Math.min(mk, s[1]);
                                nk++;
                            }
                        }
                        if (nt >= 200 && nk >= 5) {
                            gaps.add((mt - mk) / 1e6);
                            minTx = Math.min(minTx, mt);
                            minKa = Math.min(minKa, mk);
                        }
                    }
                }
                Collections.sort(gaps);
                int n = gaps.size();
                out.printf("%s\t%d\t%d\t%.1f\t%.1f\t%.1f\t%.1f\t%.1f%n", f.getPath(), n, ka.size(),
                        n == 0 ? Double.NaN : gaps.get(n - 1), n == 0 ? Double.NaN : gaps.get((int) (n * 0.99)),
                        n == 0 ? Double.NaN : gaps.get(n / 2), minTx / 1e6, minKa / 1e6);
            }
        }
    }
}
