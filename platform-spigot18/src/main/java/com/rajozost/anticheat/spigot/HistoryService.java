package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Persistent violation history ({@code plugins/AntiCheat189/history}) for {@code /ac lookup} and the menu. The
 * {@link HistoryStore} lives on one daemon thread: violations are queued to it from network threads, files are
 * written every {@link #FLUSH_SECONDS} s and on shutdown, and answers come back on the main thread. The main thread
 * never touches a file.
 */
public final class HistoryService {

    static final long FLUSH_SECONDS = 30L;
    private static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis(5);
    private static final long PURGE_HOURS = 6L;

    private final Plugin plugin;
    private final HistoryStore store;
    private final ScheduledExecutorService io = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "AntiCheat189-history");
        t.setDaemon(true);
        return t;
    });
    /** Violations waiting for the history thread; beyond this a flood is dropped instead of queued without bound. */
    static final int PENDING_MAX = 4096;
    private final AtomicInteger pending = new AtomicInteger();
    private volatile boolean enabled = true;
    private volatile long retentionMillis = TimeUnit.DAYS.toMillis(30);
    private volatile List<String> names = Collections.emptyList();

    HistoryService(Plugin plugin) {
        this.plugin = plugin;
        this.store = new HistoryStore(new File(plugin.getDataFolder(), "history"));
    }

    void start() {
        run(() -> {
            List<String> problems = new ArrayList<>();
            int players = store.load(problems);
            for (String p : problems) {
                plugin.getLogger().warning("History: " + p);
            }
            int purged = store.purge(System.currentTimeMillis() - retentionMillis);
            plugin.getLogger().info("History: " + Math.max(0, players - purged) + " players"
                    + (purged > 0 ? ", " + purged + " older than the retention deleted" : ""));
            names = store.names("", Integer.MAX_VALUE);
        });
        io.scheduleWithFixedDelay(this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        io.scheduleWithFixedDelay(() -> {
            int purged = store.purge(System.currentTimeMillis() - retentionMillis);
            if (purged > 0) {
                plugin.getLogger().info("History: " + purged + " players older than the retention deleted");
            }
        }, PURGE_HOURS, PURGE_HOURS, TimeUnit.HOURS);
    }

    /** Main thread, from {@link CheckService#load()}. */
    void configure(boolean enabled, int retentionDays) {
        this.enabled = enabled;
        this.retentionMillis = TimeUnit.DAYS.toMillis(Math.max(1, retentionDays));
    }

    public boolean enabled() {
        return enabled;
    }

    public long retentionDays() {
        return TimeUnit.MILLISECONDS.toDays(retentionMillis);
    }

    /** Any thread. {@code note} (severity, connection, rating) goes before the evidence; {@code rating} in percent. */
    void record(Violation v, String note, int rating) {
        if (enabled && pending.incrementAndGet() <= PENDING_MAX) {
            long now = System.currentTimeMillis();
            run(() -> {
                pending.decrementAndGet();
                store.record(v, now, note, rating);
            });
        } else if (enabled) {
            pending.decrementAndGet();
        }
    }

    /** Any thread: a ban issued for {@code reason} (e.g. the check IDs). */
    public void recordBan(UUID player, String name, String reason) {
        if (enabled) {
            long now = System.currentTimeMillis();
            run(() -> store.recordBan(player, name, reason, now));
        }
    }

    /**
     * Looks up a player by name or UUID off the main thread; {@code done} runs on the main thread with a copy, or
     * null if the player was never flagged (or the file is unreadable, which is logged).
     */
    public void find(String nameOrUuid, Consumer<PlayerHistory> done) {
        run(() -> {
            PlayerHistory h;
            try {
                h = store.find(nameOrUuid);
            } catch (IOException e) {
                plugin.getLogger().warning("History: cannot read " + nameOrUuid + ": " + e);
                h = null;
            }
            PlayerHistory result = h;
            main(() -> done.accept(result));
        });
    }

    public void find(UUID player, Consumer<PlayerHistory> done) {
        find(player.toString(), done);
    }

    /** Most recently flagged players; {@code done} runs on the main thread. */
    public void recent(int limit, Consumer<List<HistoryStore.Summary>> done) {
        run(() -> {
            List<HistoryStore.Summary> list = store.recent(limit);
            main(() -> done.accept(list));
        });
    }

    /** Known names for tab completion; a snapshot refreshed by the history thread, never waits. */
    List<String> names() {
        return names;
    }

    private void flush() {
        for (String p : store.flush(System.currentTimeMillis(), IDLE_MILLIS)) {
            plugin.getLogger().warning("History: cannot write " + p);
        }
        names = store.names("", Integer.MAX_VALUE);
    }

    void close() {
        run(this::flush);
        io.shutdown();
        try {
            io.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void run(Runnable task) {
        try {
            io.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("History: " + e);
                }
            });
        } catch (RejectedExecutionException ignored) {
            // Shutting down.
        }
    }

    private void main(Runnable task) {
        if (plugin.isEnabled()) {
            Bukkit.getScheduler().runTask(plugin, task);
        }
    }
}
