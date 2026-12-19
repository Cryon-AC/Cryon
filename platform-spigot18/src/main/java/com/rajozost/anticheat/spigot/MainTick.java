package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.ParallelDrain;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;

import java.util.logging.Level;

/**
 * The plugin's work on the main thread every server tick, in one scheduler task and a fixed order ({@link Perf.Part}:
 * transactions first, then the drains, then the blocks for replays and traces), and the worker threads that share it
 * ({@link #pool}). Every part is timed for {@code /ac perf}; the plugin's other main-thread work is timed through
 * {@link #timed}, so the reported cost per tick is all of it.
 */
public final class MainTick {

    private final Plugin plugin;
    private final ParallelDrain pool;
    private Runnable[] tasks = new Runnable[0];
    private Perf.Part[] parts = new Perf.Part[0];
    private BukkitTask task;

    MainTick(Plugin plugin, int drainThreads) {
        this.plugin = plugin;
        this.pool = new ParallelDrain(drainThreads, "AntiCheat189-drain",
                t -> plugin.getLogger().log(Level.SEVERE, "Drain failed", t));
    }

    /** The worker threads (and the main thread as lane 0) for work that reads the world while the main thread waits. */
    ParallelDrain pool() {
        return pool;
    }

    /** Main thread, before {@link #start}: {@code work} runs every tick, in the order of {@link Perf.Part}. */
    void add(Perf.Part part, Runnable work) {
        int n = tasks.length;
        Runnable[] t = java.util.Arrays.copyOf(tasks, n + 1);
        Perf.Part[] p = java.util.Arrays.copyOf(parts, n + 1);
        int i = n;
        while (i > 0 && p[i - 1].ordinal() > part.ordinal()) {
            t[i] = t[i - 1];
            p[i] = p[i - 1];
            i--;
        }
        t[i] = work;
        p[i] = part;
        tasks = t;
        parts = p;
    }

    void start() {
        // Every tick from the next one: the scheduler runs before the world and the entity tracker.
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::run, 1L, 1L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        pool.stop();
    }

    private void run() {
        long a0 = Perf.threadAllocatedBytes();
        Runnable[] t = tasks;
        Perf.Part[] p = parts;
        for (int i = 0; i < t.length; i++) {
            long t0 = System.nanoTime();
            try {
                t[i].run();
            } catch (Throwable e) {
                plugin.getLogger().log(Level.SEVERE, "Main-thread work (" + p[i].label + ") failed", e);
            } finally {
                Perf.recordMain(p[i], System.nanoTime() - t0);
            }
        }
        if (a0 >= 0L) {
            Perf.recordAlloc(Perf.Section.MAIN, Perf.threadAllocatedBytes() - a0 + pool.takeWorkerAlloc());
        }
        Perf.endMainTick();
    }

    /** {@code work}, timed as {@code part} of the main thread's cost: for the plugin's other main-thread tasks. */
    public static Runnable timed(Perf.Part part, Runnable work) {
        return () -> {
            long t0 = System.nanoTime();
            try {
                work.run();
            } finally {
                Perf.recordMain(part, System.nanoTime() - t0);
            }
        };
    }
}
