package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.RuleGroups;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.CheckProfile;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * What a check's violation leads to: the rating, {@code violations.log}, history, replays, alerts ({@link Alerts}) and
 * what it costs the player ({@link Punisher}). Holds the services around the checks: their settings
 * ({@link RuleSettings}, {@link ServerSettings}), which checks a client gets ({@link CheckRegistry}) and which hits are
 * dropped ({@link HitMitigation}). Violations arrive on network threads; everything Bukkit runs on the main thread,
 * file writes on a thread of their own ({@link ViolationLog}).
 */
public final class CheckService implements ViolationSink {

    /** Players with this permission are never auto-banned or set back (their hits are still cancelled). */
    static final String BYPASS_PERMISSION = Permissions.BYPASS;

    private final JavaPlugin plugin;
    private final ConfigFile file;
    private final RuleSettings rules;
    private final ServerSettings settings;
    private final CheckRegistry registry;
    private final HitMitigation hits;
    private final WatchOnly watch;
    private final WatchFile watchFile;
    private final Punisher punisher;
    private final Alerts alerts;
    /** Flags to the owner's Discord webhook. */
    private final DiscordFlags discord;
    private final ViolationLog log;
    private final BanService bans;
    /** Tells other plugins of every flag. */
    private final ApiEvents apiEvents = new ApiEvents();
    private final HistoryService history;
    /** Alt linking (fingerprints of every account, compared with the banned ones). */
    private final AltService alts;
    private final byte[] pseudonymKey;
    /** Auto-replay, set by the plugin; null until then (and in tests). */
    private volatile ReplayService replays;
    private volatile RecordingService recordings;
    private volatile ReportService reports;
    private volatile TelemetryService telemetry;
    // Since server start, per CheckType ordinal; read by the menu.
    private final AtomicLongArray failedCount = new AtomicLongArray(CheckType.values().length);
    private final AtomicLongArray confirmedCount = new AtomicLongArray(CheckType.values().length);
    /** Cheat rating per player (for adaptive strictness and auto-replay), kept across rejoins until it has decayed below 1 %. */
    private final ConcurrentHashMap<UUID, CheatRating> ratings = new ConcurrentHashMap<>();
    /** A flag trusted less than this says little alone, and the alert says so. */
    private static final int UNSURE_PERCENT = 30;
    /** Whether a violation without a player UUID was reported in the log (once per start). */
    private volatile boolean warnedNoPlayer;

    CheckService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.file = new ConfigFile(plugin);
        this.rules = new RuleSettings(plugin, file, this::clearBanCounts);
        this.settings = new ServerSettings(plugin, file, this::replaySettingsChanged);
        this.watch = new WatchOnly(settings::watchOnly);
        this.log = new ViolationLog(new File(plugin.getDataFolder(), "violations.log"), plugin.getLogger());
        this.watchFile = new WatchFile(plugin, log, watch.report());
        FlagTexts texts = FlagTexts.load();
        this.discord = new DiscordFlags(plugin, texts, plugin.getLogger()::warning);
        this.alerts = new Alerts(plugin, rules, settings, texts, discord);
        this.history = new HistoryService(plugin, texts);
        this.alts = new AltService(plugin, this);
        this.bans = new BanService(plugin, this);
        this.punisher = new Punisher(rules, settings, bans);
        this.hits = new HitMitigation(plugin, rules, settings, punisher, watch);
        this.registry = new CheckRegistry(plugin, this);
        this.pseudonymKey = PseudonymKey.load(plugin);
    }

    /** {@code checks:} and the auto-ban rules. */
    public RuleSettings rules() {
        return rules;
    }

    /** Every other setting. */
    public ServerSettings settings() {
        return settings;
    }

    CheckRegistry registry() {
        return registry;
    }

    HitMitigation hits() {
        return hits;
    }

    /** Whether Cryon only watches, and what it would have done; everything that acts on a player asks it first. */
    public WatchOnly watch() {
        return watch;
    }

    Punisher punisher() {
        return punisher;
    }

    Alerts alerts() {
        return alerts;
    }

    ApiEvents apiEvents() {
        return apiEvents;
    }

    ViolationLog log() {
        return log;
    }

    // ---- configuration (main thread) ------------------------------------------------------------------------------

    /**
     * Reads config.yml and applies it; false if the file does not parse ({@link ConfigFile#open}): after a good load the
     * last good settings stay in use, on the first load the built-in defaults run until the file is fixed.
     */
    boolean load() {
        if (!file.open()) {
            return false;
        }
        FileConfiguration values = file.values();
        boolean watched = watch.on();
        rules.read(values);
        settings.read(values);
        watchChanged(watched);
        replaySettingsChanged();
        setReports(reports);
        discord.configure(values.getString("alerts.discord-webhook", ""),
                values.getInt("alerts.discord-group-seconds", DiscordFlags.DEFAULT_GROUP_SECONDS));
        bans.setEnabled(values.getBoolean("punishment.ban-wave.enabled", false));
        bans.configure(values);
        history.configure(values.getBoolean("history.enabled", true), values.getInt("history.retention-days", 30));
        alts.configure(values.getBoolean("alts.enabled", true),
                values.getInt("alts.alert-score", AltService.DEFAULT_ALERT_SCORE),
                values.getInt("alts.strong-score", AltService.DEFAULT_STRONG_SCORE),
                values.getInt("alts.retention-days", AltService.DEFAULT_RETENTION_DAYS),
                values.getInt("alts.banned-retention-days", AltService.DEFAULT_BANNED_RETENTION_DAYS));
        warnUnknownChecks(values);
        return file.applied();
    }

    /** {@code menu.hide-unused}: the menu leaves out what nobody who can join this server can fail. */
    public boolean hidesUnused() {
        return file.values().getBoolean("menu.hide-unused", true);
    }

    public void setHideUnused(boolean value, String actor) {
        file.change("menu.hide-unused", value, actor, "set menu hide-unused " + (value ? "on" : "off"));
    }

    /** Turns {@code watch-only} on or off, saves it and tells staff. */
    public void setWatchOnly(boolean value, String actor) {
        boolean watched = watch.on();
        settings.setWatchOnly(value, actor);
        watchChanged(watched);
        WatchCommand.announce(this, actor);
    }

    /**
     * After the settings were read or changed. Turned on on a running server a new trial begins; one that was on when
     * the server stopped goes on. Turned off, no count from the trial leads to a ban.
     */
    private void watchChanged(boolean before) {
        watchFile.changed(watch.on());
        if (before != watch.on()) {
            clearBanCounts();
        }
    }

    /** Warns about check IDs and per-check keys under {@code checks:} that do nothing (a typo such as reacha:). */
    private void warnUnknownChecks(FileConfiguration file) {
        ConfigurationSection checks = file.getConfigurationSection("checks");
        if (checks == null) {
            return;
        }
        for (String problem : CheckFileValues.unknown(checks)) {
            plugin.getLogger().warning("config.yml: " + problem + "; ignored.");
        }
    }

    /**
     * Writes the {@link ClaudeConfig} preset into config.yml (one save) and applies it: every check's settings, ban-vl
     * and ban-weight, advanced auto-ban with escalation, and cancelling of impossible and lagged hits. Whether
     * auto-ban is on is left as it is.
     */
    public void applyClaudeConfig(String actor) {
        FileConfiguration values = file.values();
        RuleSettings.writeClaudeConfig(values);
        values.set("mitigation.cancel-impossible-hits", true);
        values.set("mitigation.cancel-lagged-hits", true);
        values.set("preset", ClaudeConfig.NAME);
        file.save();
        load();
        clearBanCounts();
        plugin.getLogger().info(actor + " applied " + ClaudeConfig.NAME);
    }

    private void clearBanCounts() {
        punisher.clear();
    }

    private void replaySettingsChanged() {
        ReplayService r = replays;
        if (r != null) {
            r.settingsChanged();
        }
        RecordingService all = recordings;
        if (all != null) {
            all.settingsChanged();
        }
    }

    // ---- services ----------------------------------------------------------------------------------------------------

    /** Alt linking ({@code /ac alts}). */
    public AltService alts() {
        return alts;
    }

    /** Main thread: an alt match for staff (chat with alert permission, console) and violations.log. */
    void altAlert(String chat, String line) {
        log.writeLine(System.currentTimeMillis(), null, line);
        alerts.staff(chat);
    }

    /** Persistent per-player violation history ({@code /ac lookup}). */
    public HistoryService history() {
        return history;
    }

    /** Console line with a player's client (brand, Forge mods, channels) when it becomes known. Any thread. */
    void logClient(String name, String summary) {
        plugin.getLogger().info(name + " client: " + summary);
    }

    /** {@code /cryon report}: gets {@code report.*} now and on every reload. */
    void setReports(ReportService reports) {
        this.reports = reports;
        if (reports != null) {
            reports.configure(ReportSettings.read(plugin.getConfig()));
        }
    }

    /** The server's pseudonym secret (report pseudonyms). */
    byte[] pseudonymKey() {
        return pseudonymKey;
    }

    void setReplays(ReplayService replays) {
        this.replays = replays;
    }

    void setRecordings(RecordingService recordings) {
        this.recordings = recordings;
    }

    /** Live telemetry ({@code telemetry.*}); every failure is counted there. */
    void setTelemetry(TelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    /** Flags of a rule, all its signs together, since the server started (confirmed or not). */
    public long failedCount(CheckType type) {
        return failedCount.get(RuleGroups.lead(type).ordinal());
    }

    /** Confirmed violations (buffer at or above threshold) of a rule, all its signs together, since the server started. */
    public long confirmedCount(CheckType type) {
        return confirmedCount.get(RuleGroups.lead(type).ordinal());
    }

    // ---- violations (network threads) ------------------------------------------------------------------------------

    @Override
    public void onViolation(Violation v) {
        onViolation(null, v);
    }

    void onViolation(Session session, Violation v) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (v.player == null) {
            // A session that never learned its player (#206): nothing below can attribute it. Reported once.
            if (!warnedNoPlayer) {
                warnedNoPlayer = true;
                plugin.getLogger().warning("Dropped a " + Check.label(v.check) + " violation without a player UUID");
            }
            return;
        }
        // Behind a proxy the client's real version may still be on its way (ClientVersions): held until then.
        if (session != null && !session.admit(v)) {
            return;
        }
        judge(session, v);
    }

    /** A violation held while the version was unknown, now judged (network thread). */
    void judgeHeld(Session session, Violation v) {
        if (plugin.isEnabled()) {
            judge(session, v);
        }
    }

    private void judge(Session session, Violation v) {
        if (session != null && session.exemptions.covers(v.check)) {
            return; // failed just before the exemption, or held back until now
        }
        // Rating first: adaptive strictness and the replays below use it. O(families), no blocking.
        long now = System.nanoTime();
        CheatRating rating = rating(v.player);
        LatencyTracker lat = session == null ? null : session.context().latency();
        boolean timer = v.check == CheckType.TIMER_A || v.check == CheckType.TIMER_B;
        double speed = timer ? rating.timerSpeed(v.check, now) : 1.0D;
        Severity severity = Severity.of(v.check, v.magnitude, v.confirmed, speed);
        LinkQuality.State link = lat == null ? null : LinkQuality.state(lat, now);
        double linkFactor = lat == null ? 1.0D : LinkQuality.factor(v.check, lat, now);
        boolean test = CheckProfile.tier(v.check) == CheckProfile.Tier.TEST;
        int trust = (int) Math.round(CheckProfile.flagTrust(v.check, severity, v.confirmed, linkFactor) * 100.0D);
        int percent = rating.record(v.check, v.confirmed, trust / 100.0D, now, settings.ratingHalfLifeNanos());
        AdaptiveStrictness adaptive = session == null ? null : session.strictness();
        if (adaptive != null) {
            adaptive.update(rating, now, settings.ratingHalfLifeNanos());
        }
        String note = severity.label + (timer ? String.format(Locale.ROOT, " %.2fx", speed) : "")
                + (link == null ? "" : ", net " + link.label) + (test ? ", test check" : "")
                + (session != null && session.missed.holdsBans(now) ? ", after a packet Cryon failed to read" : "");
        log.write(v, note, now);
        history.record(v, note, percent);
        ReplayService r = replays;
        if (session != null) {
            session.recorders.markFlag(now);
            session.recorders.recordFlag(v, now);
            if (r != null) {
                r.onViolation(session, v, percent, now);
            }
        }
        if (session != null) {
            punisher.punish(session, v);
        }
        failedCount.incrementAndGet(RuleGroups.lead(v.check).ordinal());
        if (v.confirmed) {
            confirmedCount.incrementAndGet(RuleGroups.lead(v.check).ordinal());
            if (session != null) {
                session.penalties.countFlag(v.check);
            }
        }
        apiEvents.flagged(v);
        TelemetryService t = telemetry;
        if (t != null) {
            t.onViolation(session, v);
        }
        Alerts.Flag flag = new Alerts.Flag();
        flag.severity = severity;
        flag.timer = timer;
        flag.speed = speed;
        flag.latency = lat;
        flag.link = link;
        flag.test = test;
        flag.count = session == null ? v.count : session.penalties.addFailed(v.check);
        flag.unsure = trust < UNSURE_PERCENT;
        alerts.violation(session, v, flag, now);
    }

    private CheatRating rating(UUID player) {
        CheatRating r = ratings.get(player);
        return r != null ? r : ratings.computeIfAbsent(player, k -> new CheatRating());
    }

    /** The player's cheat rating, or null if they have not flagged lately. */
    public CheatRating cheatRating(UUID player) {
        return ratings.get(player);
    }

    // ---- ban waves (main thread) -------------------------------------------------------------------------------------

    /** Loads the saved ban-wave queue and starts the wave clock. */
    void startServices() {
        log.start();
        bans.start();
        watchFile.start();
    }

    /** See {@link BanService#queueBan}. */
    boolean queueBan(BanWave.Entry entry) {
        return bans.queueBan(entry);
    }

    /** See {@link BanService#runBanWave}. */
    public void runBanWave(List<BanWave.Entry> due, String actor) {
        bans.runBanWave(due, actor);
    }

    public BanWave banWave() {
        return bans.banWave();
    }

    public boolean banWaveEnabled() {
        return bans.enabled();
    }

    public void setBanWaveEnabled(boolean value, String actor) {
        file.change("punishment.ban-wave.enabled", value, actor, "set ban-wave " + (value ? "on" : "off"));
        bans.setEnabled(value);
    }

    /** See {@link BanService#save}. */
    void saveBanWave() {
        bans.save();
    }

    /** Network thread: the player left; drops what is kept per player and no longer needed. */
    void forget(UUID player) {
        if (player != null) {
            alerts.forget(player);
            log.forget(player);
        }
        // Bounded: the states of players who stopped flagging are dropped as anyone leaves (O(recently flagged)).
        long now = System.nanoTime();
        punisher.dropIdle(now);
        long halfLife = settings.ratingHalfLifeNanos();
        ratings.entrySet().removeIf(e -> e.getValue().negligible(now, halfLife));
    }

    void close() {
        alts.close();
        discord.close();
        bans.stopClock();
        watchFile.stop();
        boolean stopped = log.stop();
        // The ban queue is written once more here (also when a save was pending or not queued).
        bans.write();
        watchFile.write();
        if (stopped) {
            log.close();
        } else {
            plugin.getLogger().warning("violations.log writer still busy at shutdown; the file is left to it");
        }
    }
}
