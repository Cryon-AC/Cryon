package com.rajozost.anticheat.replay;

import com.rajozost.anticheat.core.PlayerContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.util.Locale;

/** Research: bit-exact returns of the look after an excursion, as if every tick had a block click. */
class ExactReturnStatsTest {

    static final float[][] LIMITS = {{2, 2}, {10, 5}, {20, 10}, {45, 15}, {30, 0}, {45, 0}, {90, 0}, {30, 5}, {45, 5}, {0, 20}, {0, 30}};
    static final int[] WINDOWS = {10, 20, 30, 40};

    @Test
    @EnabledIfSystemProperty(named = "exactreturn", matches = ".+")
    void scan() throws Exception {
        long[][] total = new long[LIMITS.length][WINDOWS.length];
        long[] ticks = {0};
        for (String d : System.getProperty("exactreturn").split(",")) {
            scanDir(new File(d), total, ticks);
        }
        System.out.println("ticks " + ticks[0]);
        for (int a = 0; a < LIMITS.length; a++) {
            for (int b = 0; b < WINDOWS.length; b++) {
                System.out.printf(Locale.ROOT, "TOTAL yaw>=%.0f pitch>=%.0f window %d: %d%n", LIMITS[a][0], LIMITS[a][1],
                        WINDOWS[b], total[a][b]);
            }
        }
    }

    private static void scanDir(File dir, long[][] total, long[] ticks) throws Exception {
        File[] list = dir.listFiles();
        if (list == null) {
            return;
        }
        java.util.Arrays.sort(list);
        for (File f : list) {
            if (f.isDirectory()) {
                scanDir(f, total, ticks);
            } else if (f.getName().endsWith(".actrace")) {
                scan(f, total, ticks);
            }
        }
    }

    private static void scan(File file, long[][] total, long[] ticks) throws Exception {
        final int ring = 64;
        float[] ys = new float[ring];
        float[] ps = new float[ring];
        boolean[] blind = new boolean[ring];
        long[] n = {0};
        long[][] hits = new long[LIMITS.length][WINDOWS.length];
        try (InputStream in = new BufferedInputStream(new FileInputStream(file))) {
            TraceReader reader = new TraceReader(in);
            PlayerContext ctx = new PlayerContext(reader.uuid(), reader.playerName());
            ctx.addTickListener((p, nanos) -> {
                long t = n[0]++;
                int i = (int) (t % ring);
                ys[i] = p.self().yaw();
                ps[i] = p.self().pitch();
                blind[i] = !p.self().hasLook() || p.rotationForcedThisTick() || p.cameraAwayThisTick();
                if (blind[i]) {
                    return;
                }
                for (int a = 0; a < LIMITS.length; a++) {
                    for (int b = 0; b < WINDOWS.length; b++) {
                        int k = WINDOWS[b];
                        boolean found = false;
                        float maxY = 0;
                        float maxP = 0;
                        boolean moved = false;
                        for (int j = 1; j <= k + 1 && t - j >= 0 && !found; j++) {
                            int q = (int) ((t - j) % ring);
                            if (blind[q]) {
                                break;
                            }
                            if (ys[q] == ys[i] && ps[q] == ps[i]) {
                                if (moved && maxY >= LIMITS[a][0] && maxP >= LIMITS[a][1]) {
                                    found = true;
                                } else {
                                    break; // the same look again: the nearest home
                                }
                            } else {
                                moved = true;
                                maxY = Math.max(maxY, Math.abs(ys[q] - ys[i]));
                                maxP = Math.max(maxP, Math.abs(ps[q] - ps[i]));
                            }
                        }
                        if (found) {
                            hits[a][b]++;
                            if (a == Integer.getInteger("exactreturn.event", 0) && b == WINDOWS.length - 1) {
                                StringBuilder seq = new StringBuilder();
                                for (int j = k + 1; j >= 0; j--) {
                                    if (t - j < 0) continue;
                                    int q = (int) ((t - j) % ring);
                                    seq.append(String.format(Locale.ROOT, " %.4f/%.4f", ys[q], ps[q]));
                                }
                                System.out.println("EVENT " + file.getName() + " tick " + t + ":" + seq);
                            }
                        }
                    }
                }
            });
            try {
                reader.replay(ctx);
            } catch (java.io.EOFException e) {
                // cut off
            }
        }
        ticks[0] += n[0];
        StringBuilder b = new StringBuilder();
        for (int a = 0; a < LIMITS.length; a++) {
            for (int c = 0; c < WINDOWS.length; c++) {
                total[a][c] += hits[a][c];
                b.append(' ').append(hits[a][c]);
            }
        }
        if (hits[0][WINDOWS.length - 1] > 0) {
            System.out.println("TRACE " + file.getName() + " ticks " + n[0] + ":" + b);
        }
    }
}
