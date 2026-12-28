package com.rajozost.anticheat.live;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;

/** The test server's CPU per thread group and its memory, from {@code /proc} (Linux; empty elsewhere). */
final class ServerCpu {

    static final long CLOCK_TICKS = 100L; // USER_HZ on Linux

    private ServerCpu() {
    }

    /** CPU clock ticks (user + system) per thread group: main, Netty, the plugin's own threads, GC, the rest. */
    static Map<String, Long> threads(long pid) throws IOException {
        Map<String, Long> m = new LinkedHashMap<>();
        for (String g : new String[] {"Server thread", "Netty (netværk)", "Cryon-tråde", "GC", "JIT", "Andre"}) {
            m.put(g, 0L);
        }
        Path tasks = Paths.get("/proc/" + pid + "/task");
        if (pid < 0 || !Files.isDirectory(tasks)) {
            return new LinkedHashMap<>();
        }
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(tasks)) {
            for (Path t : ds) {
                String stat;
                try {
                    stat = new String(Files.readAllBytes(t.resolve("stat")), StandardCharsets.UTF_8);
                } catch (IOException gone) {
                    continue; // the thread ended
                }
                int open = stat.indexOf('(');
                int close = stat.lastIndexOf(')');
                String name = stat.substring(open + 1, close);
                String[] f = stat.substring(close + 2).split(" ");
                long ticks = Long.parseLong(f[11]) + Long.parseLong(f[12]); // utime, stime (fields 14, 15)
                m.merge(group(name), ticks, Long::sum);
            }
        }
        return m;
    }

    /** Linux keeps 15 characters of a thread name. */
    private static String group(String name) {
        if (name.equals("Server thread")) {
            return "Server thread";
        }
        if (name.startsWith("Netty")) {
            return "Netty (netværk)";
        }
        if (name.startsWith("Cryon")) {
            return "Cryon-tråde";
        }
        if (name.startsWith("GC") || name.startsWith("G1") || name.startsWith("Gang worker")
                || name.startsWith("Concurrent") || name.startsWith("VM Thread")) {
            return "GC";
        }
        if (name.startsWith("C1 ") || name.startsWith("C2 ")) {
            return "JIT";
        }
        return "Andre";
    }

    static long rssMb(long pid) {
        try {
            for (String line : Files.readAllLines(Paths.get("/proc/" + pid + "/status"))) {
                if (line.startsWith("VmRSS:")) {
                    return Long.parseLong(line.replaceAll("\\D", "")) / 1024L;
                }
            }
        } catch (IOException | RuntimeException e) {
            return -1L;
        }
        return -1L;
    }

    /** The whole machine's clock ticks since it started: {all, idle}. With little idle the bots are what is measured. */
    static long[] machine() {
        try {
            String[] f = Files.readAllLines(Paths.get("/proc/stat")).get(0).trim().split("\\s+");
            long all = 0L;
            for (int i = 1; i < Math.min(f.length, 9); i++) {
                all += Long.parseLong(f[i]);
            }
            return new long[] {all, Long.parseLong(f[4]) + Long.parseLong(f[5])};
        } catch (IOException | RuntimeException e) {
            return new long[2];
        }
    }
}
