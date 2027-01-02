package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.profile.OutcomeScore;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.history.HistoryStore;
import com.rajozost.anticheat.core.history.PlayerHistory;
import com.rajozost.anticheat.core.profile.ProfileStore;
import com.rajozost.anticheat.core.profile.ProfileTotals;
import com.rajozost.anticheat.core.util.BrokenFile;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Persistent violation history ({@code plugins/Cryon/history}) for {@code /ac lookup}. The
 * {@link HistoryStore} lives on one daemon thread: violations are queued to it from network threads, files are
 * written every {@link #FLUSH_SECONDS} s and on shutdown, and answers come back on the main thread. The main thread
 * never touches a file.
 */
public final class HistoryService {

    static final long FLUSH_SECONDS = 30L;
    /** How often profiles.dat is written. Less often than the history flush: the whole file is rewritten each time. */
    static final long PROFILE_SAVE_SECONDS = 300L;
    private static final long IDLE_MILLIS = TimeUnit.MINUTES.toMillis(5);
    private static final long PURGE_HOURS = 6L;

    private final Plugin plugin;
    private final FlagTexts texts;
    private final HistoryStore store;
    /** Long-term combat profiles of every player ({@code profiles.dat}), owned by the history thread. */
    private final ProfileStore profiles;
    private final File profileFile;
    /** Recreated by {@link #start()} after a {@link #close()}, so the plugin survives a disable + re-enable. */
    private volatile Background io;
    /** Violations waiting for the history thread; beyond this a flood is dropped instead of queued without bound. */
    static final int PENDING_MAX = 4096;
    private final AtomicInteger pending = new AtomicInteger();
    private volatile boolean enabled = true;
    private volatile long retentionMillis = TimeUnit.DAYS.toMillis(30);
    private volatile List<String> names = Collections.emptyList();

    HistoryService(Plugin plugin, FlagTexts texts) {
        this.plugin = plugin;
        this.texts = texts;
        this.io = new Background(plugin, "Cryon-history", "History");
        this.store = new HistoryStore(new File(plugin.getDataFolder(), "history"));
        this.profileFile = new File(plugin.getDataFolder(), "profiles.dat");
        this.profiles = new ProfileStore(profileFile);
    }

    void start() {
        // A re-enable of the same plugin instance reuses a shut-down executor: give it a fresh one first.
        if (io.isShutdown()) {
            io = new Background(plugin, "Cryon-history", "History");
        }
        io.run(() -> {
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
                plugin.getLogger().warning("Profiles: cannot read profiles.dat (" + e.getMessage() + "), starting empty; the file is "
                        + BrokenFile.kept(profileFile));
            }
        });
        io.scheduleWithFixedDelay(this::flush, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS);
        io.scheduleWithFixedDelay(this::saveProfiles, PROFILE_SAVE_SECONDS, PROFILE_SAVE_SECONDS, TimeUnit.SECONDS);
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

    FlagTexts texts() {
        return texts;
    }

    public boolean enabled() {
        return enabled;
    }

    /** Any thread. {@code note} (severity, connection, rating) goes before the evidence; {@code rating} in percent. */
    void record(Violation v, String note, int rating) {
        if (enabled && pending.incrementAndGet() <= PENDING_MAX) {
            long now = System.currentTimeMillis();
            io.run(() -> {
                pending.decrementAndGet();
                store.record(v, now, note, rating, texts.of(v).title);
            });
        } else if (enabled) {
            pending.decrementAndGet();
        }
    }

    /** Any thread: a ban issued for {@code reason} (e.g. the check IDs). */
    public void recordBan(UUID player, String name, String reason) {
        if (enabled) {
            long now = System.currentTimeMillis();
            io.run(() -> store.recordBan(player, name, reason, now));
        }
    }

    /** Any thread: {@code name} was pardoned; the escalation starts again. */
    void forgiveBans(String name) {
        io.run(() -> {
            if (store.forgiveBans(name, System.currentTimeMillis())) {
                plugin.getLogger().info("History: " + name + " was pardoned, earlier auto-bans no longer make the next"
                        + " one longer");
            }
        });
    }

    /**
     * Looks up a player by name or UUID off the main thread; {@code done} runs on the main thread with a copy, or
     * null if the player was never flagged (or the file is unreadable, which is logged).
     */
    public void find(String nameOrUuid, Consumer<PlayerHistory> done) {
        io.run(() -> {
            PlayerHistory h;
            try {
                h = store.find(nameOrUuid);
            } catch (IOException e) {
                plugin.getLogger().warning("History: cannot read " + nameOrUuid + ": " + e);
                h = null;
            }
            PlayerHistory result = h;
            io.main(() -> done.accept(result));
        });
    }

    public void find(UUID player, Consumer<PlayerHistory> done) {
        find(player.toString(), done);
    }

    /** Any thread: one session's combat counters, added to the player's long-term profile (kept even if disabled). */
    void recordProfile(UUID player, String name, ProfileTotals session) {
        if (session.hits == 0 && session.combatClicks == 0 && session.pingSessions == 0
                && session.fastClickWindows == 0 && session.heals == 0) {
            return;
        }
        long now = System.currentTimeMillis();
        io.run(() -> profiles.add(player, name, now, session));
    }

    /** Any thread: a copy of the player's stored profile, or null; {@code done} runs on the history thread. */
    void profile(UUID player, java.util.function.Consumer<ProfileTotals> done) {
        io.run(() -> {
            ProfileTotals t = profiles.find(player.toString());
            done.accept(t == null ? null : t.copy());
        });
    }

    /** A stored profile with how it compares with the server's other players. */
    public static final class ProfileView {
        public final ProfileTotals totals;
        /** Rank of the share of hits at 2.8 blocks or more. */
        public final ProfileStore.Rank far;
        public final ProfileStore.Rank accuracy;
        public final ProfileStore.Rank centre;
        public final ProfileStore.Rank cps;
        public final ProfileStore.Rank knockback;
        public final ProfileStore.Rank reflexes;
        /** F7: the outcome score against players of a similar ping. */
        public final OutcomeScore outcome;

        ProfileView(UUID player, ProfileTotals totals, ProfileStore store) {
            this.totals = totals;
            this.far = store.rankFarShare(player, totals.farShare());
            this.accuracy = store.rankAccuracy(player, totals.accuracy());
            this.centre = store.rankCentre(player, totals.centreShare());
            this.cps = store.rankCps(player, totals.combatCps());
            this.knockback = store.rankKnockback(player, totals.knockbackShare());
            this.reflexes = store.rankReflexes(player, totals.reflexMean());
            this.outcome = store.outcome(player, totals);
        }
    }

    /**
     * Looks up a stored profile by name or UUID, adds {@code live} (the current session, may be null) and ranks it
     * against every other stored player off the main thread; {@code done} runs on the main thread (null if unknown).
     */
    public void profile(String nameOrUuid, UUID onlineId, ProfileTotals live, Consumer<ProfileView> done) {
        io.run(() -> {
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
            io.main(() -> done.accept(view));
        });
    }

    /** Known names for tab completion; a snapshot refreshed by the history thread, never waits. */
    List<String> names() {
        return names;
    }

    private void flush() {
        for (String p : store.flush(System.currentTimeMillis(), IDLE_MILLIS)) {
            plugin.getLogger().warning("History: " + p);
        }
        names = store.names("", Integer.MAX_VALUE);
    }

    /** Writes the whole profiles.dat (only if it changed). On its own slower schedule: the file is rewritten in full. */
    private void saveProfiles() {
        try {
            profiles.save();
        } catch (IOException e) {
            plugin.getLogger().warning("Profiles: cannot write profiles.dat: " + e);
        }
    }

    void close() {
        io.close(() -> {
            flush();
            saveProfiles();
        }, 5);
    }
}
