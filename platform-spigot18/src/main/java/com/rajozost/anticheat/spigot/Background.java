package com.rajozost.anticheat.spigot;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One daemon thread for a service's files; a task that throws is logged and does not stop the next. */
final class Background extends ScheduledThreadPoolExecutor {

    private final Plugin plugin;
    private final String service;

    Background(Plugin plugin, String thread, String service) {
        super(1, daemon(thread));
        this.plugin = plugin;
        this.service = service;
    }

    static ThreadFactory daemon(String name) {
        return r -> {
            Thread t = new Thread(r, name);
            t.setDaemon(true);
            return t;
        };
    }

    /** {@code task}, whose exception would end a schedule for good, with it told to {@code warn} instead. */
    static Runnable guarded(Runnable task, Consumer<String> warn) {
        return () -> {
            try {
                task.run();
            } catch (RuntimeException e) {
                warn.accept(e.toString());
            }
        };
    }

    private void warn(String failure) {
        plugin.getLogger().warning(service + ": " + failure);
    }

    @Override
    public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long first, long delay, TimeUnit unit) {
        return super.scheduleWithFixedDelay(guarded(task, this::warn), first, delay, unit);
    }

    void run(Runnable task) {
        try {
            execute(guarded(task, this::warn));
        } catch (RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    /** {@code task} on the main thread. */
    void main(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }

    /** On disable: runs {@code last} after what is queued and waits up to {@code seconds} for it. */
    void close(Runnable last, int seconds) {
        run(last);
        shutdown();
        try {
            awaitTermination(seconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
