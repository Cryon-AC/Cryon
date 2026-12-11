package com.rajozost.anticheat.replay;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Opt-in research tool for ScaffoldF: for every trace under -Dairstats=<dir1>:<dir2>..., the block clicks whose block
 * the trace knew and that nothing (a change, a click, a dig) touched in the 3 s before, and how many of them were on
 * air or a liquid. Run: ./gradlew :replay:test --tests '*ClickedAirStatsTest*' -Dairstats=<dirs> -i.
 */
class ClickedAirStatsTest {

    @Test
    @EnabledIfSystemProperty(named = "airstats", matches = ".+")
    void stats() throws Exception {
        List<File> files = new ArrayList<>();
        for (String dir : System.getProperty("airstats").split(":")) {
            collect(new File(dir), files);
        }
        Collections.sort(files);
        long[] tot = new long[4];
        for (File f : files) {
            long[] r;
            try {
                r = run(f);
            } catch (java.io.IOException e) {
                continue; // empty or cut trace
            }
            for (int i = 0; i < 4; i++) {
                tot[i] += r[i];
            }
            if (r[0] > 0) {
                System.out.println("AIRSTAT " + f.getName() + " clicks " + r[0] + " known " + r[1] + " air " + r[2] + " liquid " + r[3]);
            }
        }
        System.out.println("AIRSTAT TOTAL clicks " + tot[0] + " known " + tot[1] + " air " + tot[2] + " liquid " + tot[3]);
    }

    private static void collect(File f, List<File> files) {
        if (f.isDirectory()) {
            File[] c = f.listFiles();
            if (c != null) {
                for (File x : c) {
                    collect(x, files);
                }
            }
        } else if (f.getName().endsWith(".actrace")) {
            files.add(f);
        }
    }

    static long key(int x, int y, int z) {
        return ((long) x & 0x3FFFFFFL) << 38 | ((long) y & 0xFFFL) << 26 | ((long) z & 0x3FFFFFFL);
    }

    private static long[] run(File f) throws Exception {
        long[] r = new long[4];
        Map<Long, Integer> state = new HashMap<>();
        Map<Long, Long> changed = new HashMap<>();
        Map<Long, Long> touched = new HashMap<>();
        final int[] lastFace = {-1};
        try (BufferedInputStream in = new BufferedInputStream(new FileInputStream(f))) {
            new TraceReader(in).replay(new NoOpConnectionEvents() {
                @Override
                public void traceBlock(long nanos, int x, int y, int z, int s) {
                    Long k = key(x, y, z);
                    Integer old = state.put(k, s);
                    if (old != null && old != s) {
                        changed.put(k, nanos);
                    }
                }

                @Override
                public void clientBlockPlace(long nanos, int face) {
                    lastFace[0] = face;
                }

                @Override
                public void placeTarget(long nanos, int x, int y, int z, int cx, int cy, int cz) {
                    int face = lastFace[0];
                    r[0]++;
                    long k = key(x, y, z);
                    Integer s = state.get(k);
                    Long ch = changed.get(k);
                    Long t = touched.get(k);
                    boolean recent = ch != null && nanos - ch < 3_000_000_000L || t != null && nanos - t < 3_000_000_000L;
                    if (s != null && !recent) {
                        r[1]++;
                        int id = s >>> 4;
                        if (id == 0) {
                            r[2]++;
                            System.out.println("AIRCLICK " + f.getName() + " at " + x + "," + y + "," + z + " t " + nanos / 1_000_000);
                        } else if (id >= 8 && id <= 11 || id == 51) {
                            r[3]++;
                            System.out.println("LIQCLICK " + f.getName() + " id " + id + " at " + x + "," + y + "," + z);
                        }
                    }
                    int ex = x + (face == 4 ? -1 : face == 5 ? 1 : 0);
                    int ey = y + (face == 0 ? -1 : face == 1 ? 1 : 0);
                    int ez = z + (face == 2 ? -1 : face == 3 ? 1 : 0);
                    touched.put(key(ex, ey, ez), nanos);
                    touched.put(key(x, y + 1, z), nanos);
                    touched.put(k, nanos);
                }

                @Override
                public void digTarget(long nanos, int x, int y, int z, int blockId, int itemId, int eff) {
                    touched.put(key(x, y, z), nanos);
                }
            });
        }
        return r;
    }
}
