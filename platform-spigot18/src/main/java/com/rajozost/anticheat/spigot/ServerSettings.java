package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.shield.BehindWalls;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.strictness.StrictnessPolicy;
import com.rajozost.anticheat.core.strictness.StrictnessSettings;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Every setting of config.yml that is not about one rule ({@link RuleSettings}): mitigation, alerts, bans, probes, the
 * shield. Read on any thread; changed on the main thread by commands, the menu and a reload.
 */
public final class ServerSettings {

    /**
     * Default for {@code punishment.ban-command}; {@code {player}}, {@code {check}}, {@code {vl}} and
     * {@code {detail}} (the evidence of the violation that reached the VL, e.g. the reach distance) are replaced.
     */
    public static final String DEFAULT_BAN_COMMAND = "ban {player} [Cryon] Unfair advantage ({check})";
    /** Default for {@code punishment.ban-minutes}: an auto-ban lasts this long; 0 = the ban command (permanent). */
    public static final long DEFAULT_BAN_MINUTES = 15L;
    /** Default for {@code mitigation.cancel-hits-ms}. */
    public static final long DEFAULT_CANCEL_HITS_MS = 2000L;
    /** Default for {@code mitigation.cps-cap-limit}: clicks per second above which hits are dropped. */
    public static final int DEFAULT_CPS_CAP = 17;
    /** Range of {@code mitigation.cps-cap-limit}. */
    public static final int MIN_CPS_CAP = 5;
    public static final int MAX_CPS_CAP = 40;
    /** Default for {@code rating.half-life-minutes}. */
    static final double DEFAULT_RATING_HALF_LIFE_MINUTES = 5.0D;

    private final JavaPlugin plugin;
    private final ConfigFile file;
    private final Runnable replayChanged;
    /** {@code watch-only} ({@link WatchOnly}): the getters of what acts on players by itself answer off. */
    private volatile boolean watchOnly;
    private volatile long alertCooldownNanos;
    private volatile boolean technicalAlerts;
    private volatile boolean autoBan;
    private volatile boolean cancelImpossibleHits;
    /** Hold each attack until its tick's flying packet and let only hits that connect through ({@link HitHold}). */
    private volatile boolean validateHits = true;
    private volatile boolean cancelLaggedHits;
    private volatile boolean cancelHits = true;
    private volatile boolean cpsCap;
    private volatile int cpsCapLimit = DEFAULT_CPS_CAP;
    private volatile long cancelHitsNanos = TimeUnit.MILLISECONDS.toNanos(DEFAULT_CANCEL_HITS_MS);
    private volatile boolean setback = true;
    private volatile boolean setbackFirstFail = true;
    private volatile SetbackRules setbackRules = SetbackRules.DEFAULT;
    private volatile boolean timerDrop = true;
    private volatile boolean stopNewer = true;
    private volatile boolean arrowPathBlocker;
    private volatile boolean velocityProbe;
    private volatile long velocityProbeIntervalSeconds = 60L;
    private volatile double velocityProbeVertical = 0.15D;
    private volatile ClientRules clientRules = ClientRules.DEFAULTS;
    private volatile ClientRules silentClientRules = ClientRules.DEFAULTS.withoutQuestions();
    private volatile ReplaySettings replaySettings = ReplaySettings.DEFAULTS;
    private volatile RecordingSettings recordingSettings = RecordingSettings.DEFAULTS;
    private volatile boolean blinkSetback = true;
    private volatile boolean swordBlockFix = true;
    private volatile boolean itemUseFix = true;
    private volatile boolean chestStealerInMenus;
    private volatile boolean swordWearWaits = true;
    private volatile String banCommand = DEFAULT_BAN_COMMAND;
    private volatile long banMinutes = DEFAULT_BAN_MINUTES;
    /** {@code punishment.escalation}: minutes of the 1st, 2nd, ... auto-ban; empty = always {@link #banMinutes}. */
    private volatile long[] escalation = new long[0];
    private volatile ShieldSettings shield = ShieldSettings.defaults();
    /** Adaptive strictness (F9): the settings and the per-step variants of the current config, shared by all players. */
    private final StrictnessPolicy strictness = new StrictnessPolicy(StrictnessSettings.DEFAULTS);
    private volatile long ratingHalfLifeNanos = (long) (DEFAULT_RATING_HALF_LIFE_MINUTES * 60e9);

    ServerSettings(JavaPlugin plugin, ConfigFile file, Runnable replayChanged) {
        this.plugin = plugin;
        this.file = file;
        this.replayChanged = replayChanged;
    }

    /** Applies the file's values. */
    void read(FileConfiguration values) {
        // On before and off after everything else changes, so that nothing acts by half-read settings.
        boolean watch = readWatchOnly(values);
        watchOnly |= watch;
        escalation = readEscalation(values);
        cancelHits = values.getBoolean("mitigation.cancel-hits", true);
        cancelHitsNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, values.getLong("mitigation.cancel-hits-ms",
                DEFAULT_CANCEL_HITS_MS)));
        setback = values.getBoolean("mitigation.setback", true);
        setbackFirstFail = values.getBoolean("mitigation.setback-first-fail", true);
        setbackRules = SetbackRules.read(values);
        timerDrop = values.getBoolean("mitigation.timer-drop", true);
        stopNewer = values.getBoolean("mitigation.newer-clients", true);
        arrowPathBlocker = values.getBoolean("arrow-path-blocker.enabled", false);
        velocityProbe = values.getBoolean("velocity-probe.enabled", false);
        velocityProbeIntervalSeconds = Math.max(10L, values.getLong("velocity-probe.interval-seconds", 60L));
        // Below 0.1 blocks/tick it is lost in a step; above 0.42 it would be a full jump.
        velocityProbeVertical = Math.max(0.1D, Math.min(0.42D, values.getDouble("velocity-probe.vertical", 0.15D)));
        clientRules = readClientRules(values);
        silentClientRules = clientRules.withoutQuestions();
        replaySettings = ReplaySettings.read(values);
        recordingSettings = RecordingSettings.read(values);
        blinkSetback = values.getBoolean("mitigation.blink-setback", true);
        cpsCap = values.getBoolean("mitigation.cps-cap", false);
        cpsCapLimit = clampCps(values.getInt("mitigation.cps-cap-limit", DEFAULT_CPS_CAP));
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, values.getLong("alerts.cooldown-ms", 0L)));
        technicalAlerts = values.getBoolean("alerts.technical", false);
        ratingHalfLifeNanos = (long) (Math.max(0.5D, values.getDouble("rating.half-life-minutes",
                DEFAULT_RATING_HALF_LIFE_MINUTES)) * 60e9);
        strictness.setSettings(readStrictness(values));
        autoBan = values.getBoolean("punishment.auto-ban", false);
        cancelImpossibleHits = values.getBoolean("mitigation.cancel-impossible-hits", true);
        validateHits = values.getBoolean("mitigation.validate-hits", true);
        cancelLaggedHits = values.getBoolean("mitigation.cancel-lagged-hits", true);
        swordBlockFix = values.getBoolean("mitigation.sword-block-fix", true);
        itemUseFix = values.getBoolean("mitigation.item-use-fix", true);
        chestStealerInMenus = values.getBoolean("chest-stealer-in-menus", false);
        swordWearWaits = values.getBoolean("mitigation.sword-wear-waits", true);
        String command = values.getString("punishment.ban-command", DEFAULT_BAN_COMMAND);
        banCommand = command == null || command.trim().isEmpty() ? DEFAULT_BAN_COMMAND : command.trim();
        banMinutes = Math.max(0L, values.getLong("punishment.ban-minutes", DEFAULT_BAN_MINUTES));
        ShieldSettings nextShield = ShieldSettings.defaults();
        for (ShieldOption option : ShieldOption.values()) {
            nextShield = nextShield.with(option, values.getBoolean("anti-esp." + option.key(), option.defaultValue()));
        }
        Object behind = values.get("anti-esp." + BehindWalls.KEY, BehindWalls.DEFAULT.key());
        BehindWalls behindWalls = BehindWalls.of(behind);
        if (behindWalls == null) {
            behindWalls = BehindWalls.DEFAULT;
            plugin.getLogger().warning("anti-esp." + BehindWalls.KEY + " '" + behind + "' is not off, sneaking or all; using "
                    + behindWalls.key());
        }
        nextShield = nextShield.withBehindWalls(behindWalls);
        String fakeName = values.getString("anti-esp.fake-name", ShieldSettings.DEFAULT_FAKE_NAME);
        nextShield = nextShield.withFakeName(fakeName);
        if (!nextShield.fakeName().equals(fakeName)) {
            plugin.getLogger().warning("anti-esp.fake-name '" + fakeName + "' is not a valid player name (1-16 of"
                    + " A-Z, a-z, 0-9, _); using " + nextShield.fakeName());
        }
        shield = nextShield;
        watchOnly = watch;
    }

    private long[] readEscalation(FileConfiguration values) {
        List<Long> steps = new ArrayList<>();
        for (Object o : values.getList("punishment.escalation", new ArrayList<>())) {
            try {
                steps.add(Math.max(0L, Long.parseLong(String.valueOf(o).trim())));
            } catch (NumberFormatException e) {
                plugin.getLogger().warning("punishment.escalation: '" + o + "' is not a number of minutes; skipped.");
            }
        }
        return steps.stream().mapToLong(Long::longValue).toArray();
    }

    private static ClientRules readClientRules(FileConfiguration values) {
        return new ClientRules(
                list(values, "client.forbidden-brands", ClientRules.DEFAULT_BRANDS),
                list(values, "client.forbidden-mods", ClientRules.DEFAULT_MODS),
                list(values, "client.forbidden-channels", ClientRules.DEFAULT_CHANNELS),
                values.getBoolean("client.forge-mod-list", true),
                list(values, "client.brand-channels", ClientRules.DEFAULT_BRAND_CHANNELS),
                values.getInt("client.score-threshold", ClientRules.DEFAULT_SCORE_THRESHOLD),
                list(values, "client.mod-texts", ClientRules.DEFAULT_MOD_TEXTS));
    }

    private static List<String> list(FileConfiguration values, String key, List<String> fallback) {
        return values.isList(key) ? values.getStringList(key) : fallback;
    }

    /** Anything but on or off (a typo) counts as on: the owner meant to change something, and on harms nobody. */
    private boolean readWatchOnly(FileConfiguration values) {
        Object value = values.get("watch-only", false);
        if (value instanceof Boolean) {
            return (Boolean) value;
        }
        plugin.getLogger().warning("watch-only: '" + value + "' is not true or false; using true.");
        return true;
    }

    /** See {@link WatchOnly}. */
    boolean watchOnly() {
        return watchOnly;
    }

    /** Only through {@link CheckService#setWatchOnly}. */
    void setWatchOnly(boolean value, String actor) {
        file.change("watch-only", value, actor, "set watch-only " + onOff(value));
        watchOnly = value;
    }

    private static int clampCps(int value) {
        return Math.max(MIN_CPS_CAP, Math.min(MAX_CPS_CAP, value));
    }

    /** Drop hits beyond {@link #cpsCapLimit()} clicks per second and tell the player. */
    public boolean cpsCap() {
        return cpsCap;
    }

    public void setCpsCap(boolean value, String actor) {
        file.change("mitigation.cps-cap", value, actor, "set cps-cap " + onOff(value));
        cpsCap = value;
    }

    public int cpsCapLimit() {
        return cpsCapLimit;
    }

    public void setCpsCapLimit(int value, String actor) {
        int limit = clampCps(value);
        file.change("mitigation.cps-cap-limit", limit, actor, "set cps-cap-limit to " + limit);
        cpsCapLimit = limit;
    }

    /** End a sword block the server still holds when the player attacks, or opens or closes a window. */
    public boolean swordBlockFix() {
        return swordBlockFix && !watchOnly;
    }

    /** End a meal, drink or bow draw the server goes on with when the player attacks in it. */
    public boolean itemUseFix() {
        return itemUseFix && !watchOnly;
    }

    /** ChestStealer judges the windows plugins make too ({@link WindowKinds}). */
    public boolean chestStealerInMenus() {
        return chestStealerInMenus;
    }

    /** Send the wear of a sword after its block instead of in it ({@link WornSword}). */
    public boolean swordWearWaits() {
        return swordWearWaits && !watchOnly;
    }

    public boolean cancelImpossibleHits() {
        return cancelImpossibleHits;
    }

    public void setCancelImpossibleHits(boolean value, String actor) {
        file.change("mitigation.cancel-impossible-hits", value, actor, "set cancel-impossible-hits " + onOff(value));
        cancelImpossibleHits = value;
    }

    public boolean validateHits() {
        return validateHits;
    }

    public void setValidateHits(boolean value, String actor) {
        file.change("mitigation.validate-hits", value, actor, "set validate-hits " + onOff(value));
        validateHits = value;
    }

    public boolean cancelLaggedHits() {
        return cancelLaggedHits;
    }

    public void setCancelLaggedHits(boolean value, String actor) {
        file.change("mitigation.cancel-lagged-hits", value, actor, "set cancel-lagged-hits " + onOff(value));
        cancelLaggedHits = value;
    }

    public boolean autoBan() {
        return autoBan;
    }

    public void setAutoBan(boolean value, String actor) {
        file.change("punishment.auto-ban", value, actor, "set auto-ban " + onOff(value));
        autoBan = value;
    }

    /** Drop the attacks of a player a combat check confirmed in the last {@link #cancelHitsMillis()}. */
    public boolean cancelHits() {
        return cancelHits;
    }

    public void setCancelHits(boolean value, String actor) {
        file.change("mitigation.cancel-hits", value, actor, "set cancel-hits " + onOff(value));
        cancelHits = value;
    }

    public long cancelHitsMillis() {
        return TimeUnit.NANOSECONDS.toMillis(cancelHitsNanos);
    }

    public void setCancelHitsMillis(long value, String actor) {
        file.change("mitigation.cancel-hits-ms", value, actor, "set cancel-hits-ms to " + value);
        cancelHitsNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, value));
    }

    /** Forbidden brands, mods and channels for ClientA-C and J. Any thread. Watch-only asks no client anything. */
    public ClientRules clientRules() {
        return watchOnly ? silentClientRules : clientRules;
    }

    public boolean timerDrop() {
        return timerDrop;
    }

    /** Set 1.9+ clients back and cancel their hits as those of 1.8.9; off: only flag them ({@link Punisher#stops}). */
    boolean stopNewer() {
        return stopNewer;
    }

    public void setTimerDrop(boolean value, String actor) {
        file.change("mitigation.timer-drop", value, actor, "set timer-drop " + onOff(value));
        timerDrop = value;
    }

    /** {@link ArrowPathBlocker}, default off. */
    public boolean arrowPathBlocker() {
        return arrowPathBlocker;
    }

    /** Velocity probe (VelocityProbe), default off. */
    public boolean velocityProbe() {
        return velocityProbe;
    }

    public long velocityProbeIntervalSeconds() {
        return velocityProbeIntervalSeconds;
    }

    public double velocityProbeVertical() {
        return velocityProbeVertical;
    }

    public void setVelocityProbe(boolean value, String actor) {
        file.change("velocity-probe.enabled", value, actor, "set velocity-probe " + onOff(value));
        velocityProbe = value;
    }

    ReplaySettings replaySettings() {
        return replaySettings;
    }

    public boolean replayEnabled() {
        return replaySettings.enabled;
    }

    public void setReplayEnabled(boolean value, String actor) {
        file.change("replay.enabled", value, actor, "set replay " + onOff(value));
        replaySettings = replaySettings.withEnabled(value);
        replayChanged.run();
    }

    RecordingSettings recordingSettings() {
        return recordingSettings;
    }

    void setRecording(boolean value, String actor) {
        file.change("recording.enabled", value, actor, "set recording " + onOff(value));
        recordingSettings = recordingSettings.withEnabled(value);
        replayChanged.run();
    }

    public boolean testMode() {
        return replaySettings.testMode;
    }

    /** Test mode: every flag of every player saves a replay to {@code replays/test/}. Stored in config.yml. */
    public void setTestMode(boolean value, String actor) {
        file.change("replay.test-mode", value, actor, "set test mode " + onOff(value));
        replaySettings = replaySettings.withTestMode(value);
        replayChanged.run();
    }

    public boolean setback() {
        return setback;
    }

    public void setSetback(boolean value, String actor) {
        file.change("mitigation.setback", value, actor, "set setback " + onOff(value));
        setback = value;
    }

    /** PredictionA sets back on every failure, not only a confirmed one (it is exact: legit traces never fail it). */
    public boolean setbackFirstFail() {
        return setbackFirstFail;
    }

    public void setSetbackFirstFail(boolean value, String actor) {
        file.change("mitigation.setback-first-fail", value, actor, "set setback-first-fail " + onOff(value));
        setbackFirstFail = value;
    }

    /** {@code mitigation.setback-loop.*} and {@code mitigation.setback-resync-blocks}; any thread. */
    SetbackRules setbackRules() {
        return setbackRules;
    }

    /** Set a player back to where a blink began on every failed Blink check (BlinkB, D-F; BlinkG holds no movement). */
    public boolean blinkSetback() {
        return blinkSetback;
    }

    public void setBlinkSetback(boolean value, String actor) {
        file.change("mitigation.blink-setback", value, actor, "set blink-setback " + onOff(value));
        blinkSetback = value;
    }

    /** Minutes of the 1st, 2nd, ... auto-ban (0 = permanent); empty = always {@link #banMinutes()}. */
    public long[] escalation() {
        return escalation.clone();
    }

    /** How long an auto-ban lasts; 0 = permanent through {@link #banCommand()}. */
    public long banMinutes() {
        return banMinutes;
    }

    public void setBanMinutes(long value, String actor) {
        value = Math.max(0L, value);
        file.change("punishment.ban-minutes", value, actor, "set ban-minutes to " + value);
        banMinutes = value;
    }

    public String banCommand() {
        return banCommand;
    }

    /** Blank input falls back to {@link #DEFAULT_BAN_COMMAND}, as in {@link #load()}. */
    public void setBanCommand(String value, String actor) {
        value = value == null || value.trim().isEmpty() ? DEFAULT_BAN_COMMAND : value.trim();
        file.change("punishment.ban-command", value, actor, "set ban command to: " + value);
        banCommand = value;
    }

    /** Anti-ESP switches as the owner set them. */
    public ShieldSettings shield() {
        return shield;
    }

    /** Anti-ESP switches as they work now (none in watch-only mode); read on network threads for every shielded packet. */
    ShieldSettings shieldInUse() {
        return watchOnly ? ShieldSettings.OFF : shield;
    }

    /** Sets one anti-ESP switch, saves {@code config.yml} and applies it. */
    public void setShield(ShieldOption option, boolean value, String actor) {
        file.change("anti-esp." + option.key(), value, actor, "set anti-esp " + option.key() + " " + onOff(value));
        shield = shield.with(option, value);
    }

    /** Sets whom walls hide, saves {@code config.yml} and applies it. */
    public void setBehindWalls(BehindWalls value, String actor) {
        file.change("anti-esp." + BehindWalls.KEY, value.key(), actor, "set anti-esp " + BehindWalls.KEY + " " + value.key());
        shield = shield.withBehindWalls(value);
    }

    public long alertCooldownMillis() {
        return TimeUnit.NANOSECONDS.toMillis(alertCooldownNanos);
    }

    public void setAlertCooldownMillis(long value, String actor) {
        file.change("alerts.cooldown-ms", value, actor, "set alert cooldown to " + value + " ms");
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, value));
    }

    public long ratingHalfLifeNanos() {
        return ratingHalfLifeNanos;
    }

    /** The {@code adaptive:} section; built-in values for missing keys, off on an invalid combination. */
    private StrictnessSettings readStrictness(FileConfiguration file) {
        StrictnessSettings d = StrictnessSettings.DEFAULTS;
        try {
            return new StrictnessSettings(file.getBoolean("adaptive.enabled", d.enabled),
                    file.getDouble("adaptive.start", d.start), file.getDouble("adaptive.full", d.full),
                    file.getDouble("adaptive.clean-bonus", d.cleanBonus),
                    file.getInt("adaptive.clean-sessions", d.cleanSessions),
                    file.getDouble("adaptive.threshold", d.threshold), file.getDouble("adaptive.decay", d.decay),
                    file.getDouble("adaptive.history-cap", d.historyCap),
                    file.getDouble("adaptive.history-half-life-days", d.historyHalfLifeDays));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("adaptive: " + e.getMessage() + "; adaptive strictness is off");
            return StrictnessSettings.OFF;
        }
    }

    StrictnessSettings strictnessSettings() {
        return strictness.settings();
    }

    /** How strict a player's rating makes the checks (its settings are replaced by a reload). */
    StrictnessPolicy strictness() {
        return strictness;
    }

    /** Alerts in chat as one technical line, as the console has them, instead of plain words. */
    boolean technicalAlerts() {
        return technicalAlerts;
    }

    long alertCooldownNanos() {
        return alertCooldownNanos;
    }

    long cancelHitsNanos() {
        return cancelHitsNanos;
    }

    private static String onOff(boolean value) {
        return value ? "on" : "off";
    }
}
