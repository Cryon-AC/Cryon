package com.rajozost.anticheat.live.helper;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.Arrays;
import java.util.Locale;

/**
 * How long the 1.8.8 server's ticks take, whole ticks with every plugin in them: {@code MinecraftServer.h} (the last 100
 * tick times in ns, as {@code /tps} and the server's own graph read them), taken once per tick. {@code liveticks reset}
 * starts a window, {@code liveticks} prints it.
 */
final class LiveTicks {

    private final int[] micros = new int[72_000];
    private int count;
    private long windowStart = System.nanoTime();
    private int worst;
    private long worstAt;

    LiveTicks(Plugin plugin) throws ReflectiveOperationException {
        Object server = Bukkit.getServer().getClass().getMethod("getServer").invoke(Bukkit.getServer());
        Class<?> type = server.getClass();
        while (!type.getSimpleName().equals("MinecraftServer")) {
            type = type.getSuperclass();
        }
        long[] times = (long[]) type.getField("h").get(server);
        java.lang.reflect.Field ticks = type.getDeclaredField("ticks");
        ticks.setAccessible(true);
        Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            try {
                // The tick that runs now is not in the array yet: the one before it.
                int last = Math.floorMod(ticks.getInt(server) - 1, times.length);
                int took = (int) (times[last] / 1000L);
                if (count < micros.length) {
                    micros[count++] = took;
                }
                if (took > worst) {
                    worst = took;
                    worstAt = System.currentTimeMillis();
                }
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }, 1L, 1L);
    }

    void reset() {
        count = 0;
        worst = 0;
        windowStart = System.nanoTime();
    }

    /** {@code LIVETICKS <ticks> <ticks per second> <mean> <p50> <p99> <max> <over 50 ms> <time of the longest>}, times in ms. */
    String line() {
        int[] sorted = Arrays.copyOf(micros, count);
        Arrays.sort(sorted);
        long sum = 0L;
        int late = 0;
        for (int t : sorted) {
            sum += t;
            late += t > 50_000 ? 1 : 0;
        }
        double seconds = (System.nanoTime() - windowStart) / 1e9D;
        return String.format(Locale.ROOT, "LIVETICKS %d %.2f %.2f %.2f %.2f %.2f %d %tT.%<tL", count, count / seconds,
                count == 0 ? 0.0D : sum / 1000.0D / count, at(sorted, 0.5D), at(sorted, 0.99D), at(sorted, 1.0D), late, worstAt);
    }

    private static double at(int[] sorted, double share) {
        return sorted.length == 0 ? 0.0D : sorted[(int) Math.round((sorted.length - 1) * share)] / 1000.0D;
    }
}
