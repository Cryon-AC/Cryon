package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.profile.OutcomeScore;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.core.profile.ProfileStore;
import com.rajozost.anticheat.core.profile.ProfileTotals;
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
    /** Long-term combat profiles of every player ({@code profiles.dat}), owned by the history thread. */
    private final ProfileStore profiles;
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
        this.profiles = new ProfileStore(new File(plugin.getDataFolder(), "profiles.dat"));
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
            try {
                int n = profiles.load();
                n -= profiles.purge(System.currentTimeMillis() - retentionMillis);
                plugin.getLogger().info("Profiles: " + n + " players");
            } catch (IOException e) {
                plugin.getLogger().warning("Profiles: cannot read profiles.dat (" + e.getMessage() + "), starting empty");
            }
        });
        io.scheduleWithFixedDelay(this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        io.scheduleWithFixedDelay(() -> {
            int purged = store.purge(System.currentTimeMillis() - retentionMillis);
            if (purged > 0) {
                plugin.getLogger().info("History: " + purged + " players older than the retention deleted");
            }
            profiles.purge(System.currentTimeMillis() - retentionMillis);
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

    /** Any thread: one session's combat counters, added to the player's long-term profile (kept even if disabled). */
    void recordProfile(UUID player, String name, ProfileTotals session) {
        if (session.hits == 0 && session.combatClicks == 0 && session.pingSessions == 0
                && session.fastClickWindows == 0 && session.heals == 0) {
            return;
        }
        long now = System.currentTimeMillis();
        run(() -> profiles.add(player, name, now, session));
    }

    /** Any thread: the player's usual ping in ms from its stored profile, -1 if unknown; {@code done} runs on the history thread. */
    void normalPing(UUID player, java.util.function.LongConsumer done) {
        run(() -> {
            ProfileTotals t = profiles.find(player.toString());
            done.accept(t == null ? -1L : t.normalPingMillis());
        });
    }

    /** Any thread: a copy of the player's stored profile, or null; {@code done} runs on the history thread. */
    void profile(UUID player, java.util.function.Consumer<ProfileTotals> done) {
        run(() -> {
            ProfileTotals t = profiles.find(player.toString());
            done.accept(t == null ? null : t.copy());
        });
    }

    /** A stored profile with how it compares with the server's other players. */
    public static final class ProfileView {
        public final UUID player;
        public final ProfileTotals totals;
        /** Rank of the share of hits at 2.8 blocks or more. */
        public final ProfileStore.Rank far;
        public final ProfileStore.Rank accuracy;
        public final ProfileStore.Rank centre;
        public final ProfileStore.Rank cps;
        public final ProfileStore.Rank knockback;
        /** F7: the outcome score against players of a similar ping. */
        public final OutcomeScore outcome;

        ProfileView(UUID player, ProfileTotals totals, ProfileStore store) {
            this.player = player;
            this.totals = totals;
            this.far = store.rankFarShare(player, totals.farShare());
            this.accuracy = store.rankAccuracy(player, totals.accuracy());
            this.centre = store.rankCentre(player, totals.centreShare());
            this.cps = store.rankCps(player, totals.combatCps());
            this.knockback = store.rankKnockback(player, totals.knockbackShare());
            this.outcome = store.outcome(player, totals);
        }
    }

    /**
     * Looks up a stored profile by name or UUID, adds {@code live} (the current session, may be null) and ranks it
     * against every other stored player off the main thread; {@code done} runs on the main thread (null if unknown).
     */
    public void profile(String nameOrUuid, UUID onlineId, ProfileTotals live, Consumer<ProfileView> done) {
        run(() -> {
            UUID id = onlineId != null ? onlineId : profiles.id(nameOrUuid);
            ProfileTotals t = id == null ? null : profiles.find(id.toString());
            if (live != null) {
                if (t == null) {
                    t = new ProfileTotals();
                    t.name = nameOrUuid;
                    t.sessions = 0;
                }
                t.add(live);
            }
            ProfileView view = id == null || t == null ? null : new ProfileView(id, t, profiles);
            main(() -> done.accept(view));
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
        try {
            profiles.save();
        } catch (IOException e) {
            plugin.getLogger().warning("Profiles: cannot write profiles.dat: " + e);
        }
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
