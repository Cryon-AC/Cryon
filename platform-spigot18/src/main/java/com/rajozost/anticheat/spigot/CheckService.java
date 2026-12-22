package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.LateVersion;
import com.rajozost.anticheat.core.check.LateViaCombat;
import com.rajozost.anticheat.core.check.LateViaKillAura;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.anchoraura.AnchorAuraChecks;
import com.rajozost.anticheat.core.check.jump.JumpChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryWalkChecks;
import com.rajozost.anticheat.core.check.sprint.SprintChecks;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.shift.ShiftChecks;
import com.rajozost.anticheat.core.strictness.AdaptiveStrictness;
import com.rajozost.anticheat.core.strictness.StrictnessPolicy;
import com.rajozost.anticheat.core.strictness.StrictnessSettings;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.autotool.AutoToolChecks;
import com.rajozost.anticheat.core.check.autototem.AutoTotemChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.check.refill.ModernRefillChecks;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.antifireball.AntiFireballChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackStepChecks;
import com.rajozost.anticheat.core.check.lag.FlushChecks;
import com.rajozost.anticheat.core.check.lag.BacktrackWaitChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.pingspoof.KnockbackOrderChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.ClickPointChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.crystalaura.CrystalAuraChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.CheckProfile;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicLongArray;

/**
 * Owns the check configuration ({@code config.yml}), attaches checks to sessions and turns violations into staff
 * alerts and {@code violations.log} lines. Violations arrive on network threads; everything Bukkit runs on the main
 * thread, file writes on a dedicated thread.
 */
public final class CheckService implements ViolationSink {

    static final String ALERT_PERMISSION = Permissions.ALERTS;
    /**
     * Default for {@code punishment.ban-command}; {@code {player}}, {@code {check}}, {@code {vl}} and
     * {@code {detail}} (the evidence of the violation that reached the VL, e.g. the reach distance) are replaced.
     */
    public static final String DEFAULT_BAN_COMMAND = "ban {player} [Cryon] Unfair advantage ({check})";
    /** The default {@code punishment.ban-command} before the rename. */
    static final String OLD_BAN_COMMAND = "ban {player} [AntiCheat] Unfair advantage ({check})";
    /** Default for {@code punishment.ban-minutes}: an auto-ban lasts this long; 0 = the ban command (permanent). */
    public static final long DEFAULT_BAN_MINUTES = 15L;
    /** Default for {@code mitigation.cancel-hits-ms}. */
    public static final long DEFAULT_CANCEL_HITS_MS = 2000L;
    /** Default for {@code mitigation.cps-cap-limit}: clicks per second above which hits are dropped. */
    public static final int DEFAULT_CPS_CAP = 17;
    /** Range of {@code mitigation.cps-cap-limit}. */
    public static final int MIN_CPS_CAP = 5;
    public static final int MAX_CPS_CAP = 40;
    /** At most one CPS-cap chat message per player this often. */
    private static final long CPS_MESSAGE_NANOS = TimeUnit.SECONDS.toNanos(3L);
    /** Players with this permission are never auto-banned or set back (their hits are still cancelled). */
    static final String BYPASS_PERMISSION = Permissions.BYPASS;

    private final JavaPlugin plugin;
    private volatile CheckConfig config = CheckConfig.defaults();
    private volatile long alertCooldownNanos;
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
    private volatile boolean velocityProbe;
    private volatile long velocityProbeIntervalSeconds = 60L;
    private volatile double velocityProbeVertical = 0.15D;
    private volatile ClientRules clientRules = ClientRules.DEFAULTS;
    private volatile ReplaySettings replaySettings = ReplaySettings.DEFAULTS;
    /** Auto-replay, set by the plugin; null until then (and in tests). */
    private volatile ReplayService replays;
    private volatile ReportService reports;
    private volatile TelemetryService telemetry;
    private volatile boolean blinkSetback = true;
    private volatile Punishments punishments = Punishments.defaults();
    private volatile boolean swordBlockFix = true;
    private volatile boolean itemUseFix = true;
    private volatile String banCommand = DEFAULT_BAN_COMMAND;
    private volatile long banMinutes = DEFAULT_BAN_MINUTES;
    private volatile BanRules banRules = BanRules.DEFAULT;
    /** {@code punishment.escalation}: minutes of the 1st, 2nd, ... auto-ban; empty = always {@link #banMinutes}. */
    private volatile long[] escalation = new long[0];
    /** Auto-ban counters and score per player, kept across rejoins until idle ({@link BanRules#memoryMinutes}). */
    private final ConcurrentHashMap<UUID, BanTracker> banTrackers = new ConcurrentHashMap<>();
    private final DiscordWebhook discord;
    private final BanService bans;
    private volatile ShieldSettings shield = ShieldSettings.defaults();
    private final byte[] pseudonymKey;
    // Since server start, per CheckType ordinal; read by the menu.
    private final AtomicLongArray failedCount = new AtomicLongArray(CheckType.values().length);
    private final AtomicLongArray confirmedCount = new AtomicLongArray(CheckType.values().length);
    // Last alert per player, nanoTime per CheckType ordinal; dropped when the player leaves (forget).
    private final ConcurrentHashMap<UUID, long[]> lastAlert = new ConcurrentHashMap<>();
    private final Set<UUID> alertsMuted = ConcurrentHashMap.newKeySet();
    /** Default for {@code rating.half-life-minutes}. */
    static final double DEFAULT_RATING_HALF_LIFE_MINUTES = 5.0D;
    /** Cheat rating per player (staff information only), kept across rejoins until it has decayed below 1 %. */
    private final ConcurrentHashMap<UUID, CheatRating> ratings = new ConcurrentHashMap<>();
    /** Adaptive strictness (F9): the settings and the per-step variants of the current config, shared by all players. */
    private final StrictnessPolicy strictness = new StrictnessPolicy(StrictnessSettings.DEFAULTS);
    private volatile long ratingHalfLifeNanos = (long) (DEFAULT_RATING_HALF_LIFE_MINUTES * 60e9);
    private volatile boolean ratingAlerts = true;
    /** violations.log lines waiting for the writer thread; beyond this a flood is dropped (counted), never queued. */
    static final int LOG_QUEUE_MAX = 4096;
    /** Writer-queue slots only state saves ({@link #runOnWriter}) may take, so a violation flood never drops one. */
    static final int STATE_SLOTS = 64;
    /** A full or stopped writer queue; thrown without a stack trace, so a flood allocates nothing for it. */
    private static final RejectedExecutionException WRITER_FULL = new RejectedExecutionException("writer queue full") {
        @Override
        public synchronized Throwable fillInStackTrace() {
            return this;
        }
    };
    private final AtomicLong droppedLines = new AtomicLong();
    /** Whether a violation without a player UUID was reported in the log (once per start). */
    private volatile boolean warnedNoPlayer;
    private final ThreadPoolExecutor logWriter = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(LOG_QUEUE_MAX), r -> {
        Thread t = new Thread(r, "Cryon-violation-log");
        t.setDaemon(true);
        return t;
    }, (r, executor) -> {
        throw WRITER_FULL;
    });
    // Writer thread only.
    private BufferedWriter log;
    private final SimpleDateFormat logTime = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
    private final PlayerObstacles obstacles = new PlayerObstacles();
    private final HistoryService history;
    /** Alt linking (fingerprints of every account, compared with the banned ones). */
    private final AltService alts;

    CheckService(JavaPlugin plugin) {
        this.plugin = plugin;
        this.history = new HistoryService(plugin);
        this.alts = new AltService(plugin, this);
        this.discord = new DiscordWebhook(plugin.getLogger());
        this.bans = new BanService(plugin, this);
        this.pseudonymKey = loadPseudonymKey(new File(plugin.getDataFolder(), "pseudonym.key"));
    }

    /**
     * The secret for report pseudonyms: 32 random bytes, created once and kept, so a tester keeps the same
     * pseudonym after restarts.
     */
    private byte[] loadPseudonymKey(File file) {
        try {
            if (file.isFile()) {
                byte[] key = Files.readAllBytes(file.toPath());
                if (key.length >= 16) {
                    return key;
                }
            }
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            File dir = file.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
                throw new IOException("cannot create " + dir);
            }
            Files.write(file.toPath(), key);
            return key;
        } catch (IOException e) {
            plugin.getLogger().warning("Reports: " + file + " unusable (" + e + "); pseudonyms change at restart.");
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            return key;
        }
    }

    // ---- configuration (main thread) ------------------------------------------------------------------------------

    /** Set in config.yml once the one-time switch-off of KnockbackDisplace has run. */
    static final String DISPLACE_OFF_MIGRATION = "migrations.knockback-displace-off";

    /** Set in config.yml once PredictionA's mitigate (setback) has been switched on (it was off until 2026-12-04). */
    static final String PREDICTION_SETBACK_MIGRATION = "migrations.prediction-a-setback";

    /** Set in config.yml once guard-clone.max-clones 5 (the first default) has become 16. */
    static final String CLONE_CAP_MIGRATION = "migrations.guard-clone-max-clones";

    /** Set in config.yml once both hit-cancelling mitigations have been switched on (off until 2026-12-16). */
    static final String CANCEL_HITS_MIGRATION = "migrations.cancel-hits-on";

    /** Set in config.yml once anti-esp names (on), equipment (off) and show-real-name-in-tab (gone) were migrated. */
    static final String ANTI_ESP_DEFAULTS_MIGRATION = "migrations.anti-esp-names-on";

    /** Set in config.yml once client-version.kick has been switched on (it was off until 2026-12-16). */
    static final String VERSION_KICK_MIGRATION = "migrations.client-version-kick";

    private static final String KICK_MESSAGE_PATH = "client-version.kick-message";

    /** Earlier defaults of client-version.kick-message (Danish, then English without the version). */
    private static final String[] OLD_KICK_MESSAGES = {
            "&cDenne server kr\u00e6ver Minecraft 1.8.9.", "&cThis server requires Minecraft 1.7.10 or 1.8.9."};

    /**
     * Defaults changed after release ({check, key, old default}). Append only: each entry runs once
     * ({@link CheckFileValues#RETIRED_MIGRATION} counts them, and the shipped config.yml holds the length). config.yml leaves out what the owner did not change
     * ({@link CheckFileValues}), so a new default reaches those servers by itself; this list removes an old default
     * that a config.yml from before the short file (or the menu, which wrote every key until then) still holds.
     */
    static final Object[][] RETIRED_DEFAULTS = {
            // Reach/Hitbox 2026-12-04: exact model, two failed hits confirm, a failure is remembered ~100 hits.
            {CheckType.REACH_A, "threshold", 2.5D},
            {CheckType.REACH_A, "decay", 0.05D},
            {CheckType.REACH_B, "threshold", 2.5D},
            {CheckType.REACH_B, "decay", 0.05D},
            {CheckType.HITBOX_A, "threshold", 2.5D},
            {CheckType.HITBOX_A, "decay", 0.05D},
            {CheckType.HITBOX_B, "threshold", 2.5D},
            {CheckType.HITBOX_B, "decay", 0.05D},
            {CheckType.KEEPSPRINT_A, "margin", 0.02D},
            {CheckType.NOSLOW_A, "margin", 0.01D},
            {CheckType.FASTBREAK_A, "threshold", 2.5D},
            {CheckType.FASTBREAK_A, "decay", 0.25D},
            {CheckType.FASTBREAK_A, "margin", 0.05D},
            {CheckType.KNOCKBACK_DISPLACE_A, "margin", 40.0D},
            {CheckType.KNOCKBACK_DISPLACE_B, "margin", 40.0D},
            // The CriticalsC test jar (PR #22) wrote 0.15.
            {CheckType.CRITICALS_C, "margin", 0.15D},
            {CheckType.KNOCKBACK_DISPLACE_A, "alerts", true},
            {CheckType.KNOCKBACK_DISPLACE_A, "mitigate", true},
            {CheckType.KNOCKBACK_DISPLACE_A, "ban-vl", 20},
            {CheckType.KNOCKBACK_DISPLACE_B, "alerts", true},
            {CheckType.KNOCKBACK_DISPLACE_B, "mitigate", true},
            {CheckType.KNOCKBACK_DISPLACE_B, "ban-vl", 20},
            // KnockbackDisplaceC was off with A and B from 2026-11-17; a hand only turns by whole mouse steps, so C cannot
            // fail a legit hitflick (0 on every trace, the floats of hand flicks within 14 ulps of whole steps): on again.
            {CheckType.KNOCKBACK_DISPLACE_C, "enabled", false},
            // BlinkA flagged legit players on lossy connections (uplink TCP retransmission looks the same): log only.
            {CheckType.BLINK_A, "alerts", true},
            {CheckType.BLINK_A, "mitigate", true},
            {CheckType.BLINK_A, "ban-vl", 20},
            // config.yml shipped 0.25 for these while the code default was 0.05 (found by RegistrationConsistencyTest).
            {CheckType.BADPACKETS_M, "decay", 0.25D},
            {CheckType.BADPACKETS_N, "decay", 0.25D},
            {CheckType.BADPACKETS_O, "decay", 0.25D},
            // config.yml shipped ban-weight 15 next to ban-vl 0 ("no ban yet"). BacktrackD was retired 2026-12-20: the
            // entry stays (the list is counted), its section goes with CheckFileValues.REMOVED_CHECKS.
            {"BacktrackD", "ban-weight", 15.0D},
            // AutoClickerH 2026-12-19: 5 blocks let alfa's light clicker pass in legit traces; now marked, 3 blocks.
            {CheckType.AUTOCLICKER_H, "margin", 5.0D},
            // ScaffoldE 2026-12-19: the first repeat of a cell is chance and no longer fails; same confirming click.
            {CheckType.SCAFFOLD_E, "threshold", 4.5D},
            // 2026-12-20: alert/log-only checks (STATUS) no longer cancel hits on a confirmed flag.
            {CheckType.AIM_A, "mitigate", true},
            {CheckType.AIM_B, "mitigate", true},
            {CheckType.AIM_C, "mitigate", true},
            {CheckType.AIM_D, "mitigate", true},
            {CheckType.AIM_E, "mitigate", true},
            {CheckType.AIM_F, "mitigate", true},
            {CheckType.AIM_G, "mitigate", true},
            {CheckType.AIM_H, "mitigate", true},
            {CheckType.AIM_I, "mitigate", true},
            {"AimJ", "mitigate", true},
            {CheckType.KILLAURA_F, "mitigate", true},
            {CheckType.AUTOCLICKER_D, "mitigate", true},
            {CheckType.BACKTRACK_E, "mitigate", true},
            {CheckType.REACH_C, "mitigate", true},
            {CheckType.KILLAURA_K, "mitigate", true},
            {CheckType.KILLAURA_L, "mitigate", true},
            // KillAuraG 2026-12-20 (review): a return within 5 degrees fails (closest legit return 11.6).
            {CheckType.KILLAURA_G, "margin", 2.0D},
            // Margin audit 2026-12-20 (docs/research/margin-audit-2026-12-20.md): B like A at the vanilla 0.6; HitSelectA
            // one above the legit maximum 16.
            {CheckType.KEEPSPRINT_B, "margin", 0.02D},
            {CheckType.HITSELECT_A, "margin", 18.0D},
            // 2026-12-20: AutoFishB (the silent bait) on by default (the owner).
            {CheckType.AUTOFISH_B, "enabled", false},
            // ChestStealerC 2026-12-21: log only until legit traces of the fastest looting (16+ cps sweeps).
            {CheckType.CHESTSTEALER_C, "alerts", true},
            // BadPacketsA 2026-12-22: exact rule, a skipped answer is remembered ~3 minutes instead of 2 s.
            {CheckType.BADPACKETS_A, "decay", 0.05D},
            {CheckType.BADPACKETS_C, "decay", 0.05D},
            {CheckType.BADPACKETS_E, "decay", 0.05D},
            {CheckType.BADPACKETS_F, "decay", 0.05D},
            {CheckType.BADPACKETS_K, "decay", 0.05D},
            {CheckType.BADPACKETS_V, "decay", 0.05D},
            // Margin audit 2026-12-22 (docs/research/margin-audit-2026-12-22.md), human model included.
            {CheckType.AUTOCLICKER_C, "margin", 40.0D},
            // TickBase 2026-12-22: a skipped tick is proven with the line's own allowance, a failure is remembered longer.
            {CheckType.TICKBASE_A, "decay", 0.002D},
            {CheckType.TICKBASE_B, "decay", 0.002D},
            // AimH 2026-12-22: every judged turn takes from the buffer (long fights of legit hands added up).
            {CheckType.AIM_H, "threshold", 3.5D},
            {CheckType.AIM_H, "decay", 0.02D},
    };

    /**
     * Log only (violations.log and /ac lookup): no alert, no mitigation, no ban. A legit hitflick (snapping onto the
     * target and clicking in one tick) sends the same yaw pattern as Knockback Displace. Step (no setback, no ban,
     * alerts from config.yml): new and not live-tested, and pistons can lift a player. ChestStealerC: no legit trace
     * of the fastest looting yet, and a fast clicker sweeping over a full chest can put every press on a new slot.
     */
    private static final Set<CheckType> LOG_ONLY = EnumSet.of(CheckType.KNOCKBACK_DISPLACE_A,
            CheckType.KNOCKBACK_DISPLACE_B, CheckType.BLINK_A, CheckType.STEP_A, CheckType.STEP_B,
            CheckType.CHESTSTEALER_C);

    /**
     * No ban by default (alerts and violations.log only) until legit traces have measured them: FastPlaceA judges click
     * timing, which a very steady human clicker could match; Scaffold has not been measured on any trace yet; BlinkD
     * is new and judges short stalls, where lossy connections live (not live-tested yet); BlinkE, BlinkF and BlinkG are new (not
     * live-tested yet; BlinkG has no trace at all, its proof is the kernel's TCP table); FakeLagC is new (not
     * live-tested yet); KnockbackDisplaceC is new (not live-tested yet); KillAuraE and BadPacketsC/D/E are new and
     * exact, but no cheat trace has them yet and they are not live-tested; Phase is new (traces carry no
     * blocks, so only live play can measure it; setback stays on); AutoFishA has no fishing trace yet; AutoFishB (the bait) is new; BadPacketsF,
     * SpeedC and WTapA (NoStop/WTap) are not live-tested; BlockHitA has no trace with the cheat yet; BadPacketsG/H are
     * new and exact, but no cheat trace has them yet; Interact is new (no cheat traces, InteractA needs a live
     * test); KillAuraF is new (one aura trace, not live-tested); Client is the client's own word (a brand, mod list or
     * channel can be spoofed), evidence and never proof; Nuker and ChestStealer are new (no cheat traces, not
     * live-tested); FastEat, FastBow and Regen name TimerA failures during a use or heal (TimerA itself bans);
     * InventoryWalkB is new and exact, not live-tested; PingSpoofC needs the proxy plugin and a live test;
     * Tower is new (no tower traces); VelocityD is new (simulated anti-knockback only, not live-tested); KillAuraG,
     * BadPacketsI and Crasher are new (no cheat traces, not live-tested); BadPacketsJ is new and exact (no NoRotate
     * trace yet); KillAuraI is new (no triggerbot trace yet); KillAuraM is new (no switch aura trace yet); BadPacketsK is new and exact (no post-event cheat trace yet); HorseJumpA and AutoRespawnA are new and
     * exact (no traces of them yet); KillAuraJ is new and exact (no trace holds entity right clicks yet); KillAuraK
     * (the bait) is new and off by default (no bait has been tested live); KillAuraL (the guard clone) is new and off by
     * default (not tested live); VelocityE is new (one jump-reset trace, no
     * legit jump-reset trace yet); VelocityF is new (simulated closet anti-knockback only, not live-tested); VelocityG is new (simulated attack-reduce only, no cheat trace yet); VelocityH is new (simulated air shaving, 0 legit on all traces, not live-tested); FastBowB is new and exact (no silent bow aimbot trace yet); WTapB is new and exact (no NoStop trace yet); HitSelectA/B are new (no HitSelect trace yet); PacketOrderA/B are new and exact (no cheat trace yet); AutoBlockA/B are new and exact (no cheat trace yet); BacktrackE is new (simulated Backtrack only, a bad downlink in fights fails it too; its hits are refused either way); LagScoreA is new (adds up the lag checks; no cheat trace stays below all of them yet); HitboxC, NoSlowB and BacktrackD shipped ban-vl 0 in config.yml (no ban yet); MisplaceA and HitboxD are new and exact (simulated and live-test block-hits only, no trace holds a right click on a player yet); MisplaceB is new (0 legit on all traces); ReachD is new and exact (simulated box-moving reach only).
     */
    /** Families whose alerts also show the player's usual ping from earlier sessions. */
    private static final Set<String> LAG_FAMILIES = new java.util.HashSet<>(java.util.Arrays.asList("Backtrack",
            "FakeLag", "Blink", "PingSpoof", "KnockbackDelay", "LagScore"));

    private static final Set<CheckType> NO_BAN = EnumSet.of(CheckType.FASTPLACE_A, CheckType.FASTPLACE_C, CheckType.SCAFFOLD_A,
            CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C, CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.SCAFFOLD_F, CheckType.SCAFFOLD_G, CheckType.SCAFFOLD_H, CheckType.SCAFFOLD_I, CheckType.REACH_C, CheckType.BACKTRACK_E, CheckType.LAGSCORE_A, CheckType.SHIFT_A, CheckType.BLINK_D, CheckType.BLINK_E, CheckType.BLINK_F, CheckType.BLINK_G, CheckType.FAKELAG_C,
            CheckType.KNOCKBACK_DISPLACE_C, CheckType.KILLAURA_E, CheckType.KILLAURA_F, CheckType.BADPACKETS_C, CheckType.BADPACKETS_D,
            CheckType.BADPACKETS_E, CheckType.PHASE_A, CheckType.PHASE_B, CheckType.PHASE_C, CheckType.PHASE_D, CheckType.AUTOFISH_A, CheckType.AUTOFISH_B, CheckType.BADPACKETS_F,
            CheckType.SPEED_C, CheckType.WTAP_A, CheckType.WTAP_C, CheckType.BLOCKHIT_A, CheckType.AUTOTOOL_B, CheckType.HITSELECT_A, CheckType.HITSELECT_B, CheckType.WTAP_D, CheckType.WTAP_E, CheckType.PREDICTION_A,
            CheckType.BADPACKETS_G, CheckType.BADPACKETS_H, CheckType.JUMP_A, CheckType.SPRINT_A, CheckType.SPRINT_B, CheckType.SPRINT_C, CheckType.KILLAURA_H, CheckType.KILLAURA_I, CheckType.KILLAURA_J, CheckType.KILLAURA_M, CheckType.GROUNDSPOOF_A, CheckType.GROUNDSPOOF_B, CheckType.CRITICALS_E, CheckType.INVENTORY_WALK_B, CheckType.INVENTORY_WALK_C, CheckType.INVENTORY_WALK_D, CheckType.PINGSPOOF_C, CheckType.PINGSPOOF_D, CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F, CheckType.PINGSPOOF_G, CheckType.PINGSPOOF_H, CheckType.KILLAURA_K, CheckType.KILLAURA_L, CheckType.VELOCITY_E,
            CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C, CheckType.INTERACT_D, CheckType.INTERACT_E,
            CheckType.CLIENT_A, CheckType.CLIENT_B, CheckType.CLIENT_C, CheckType.CLIENT_D, CheckType.CLIENT_E, CheckType.CLIENT_F,
            CheckType.CLIENT_G, CheckType.CLIENT_H, CheckType.CLIENT_I,
            CheckType.NUKER_A, CheckType.NUKER_B, CheckType.NUKER_C, CheckType.CHESTSTEALER_A, CheckType.CHESTSTEALER_B, CheckType.CHESTSTEALER_C,
            CheckType.AUTOPOT_A, CheckType.AUTOPOT_B, CheckType.AUTOPOT_C, CheckType.REFILL_A, CheckType.REFILL_B,
            CheckType.FASTEAT_A, CheckType.FASTBOW_A, CheckType.FASTBOW_B, CheckType.REGEN_A, CheckType.TOWER_A, CheckType.TICKBASE_A, CheckType.TICKBASE_B, CheckType.BACKTRACK_F,
            CheckType.VELOCITY_D, CheckType.VELOCITY_F, CheckType.VELOCITY_G, CheckType.VELOCITY_H, CheckType.VELOCITY_I, CheckType.VELOCITY_J, CheckType.KNOCKBACK_DELAY_C, CheckType.KNOCKBACK_DELAY_D, CheckType.KNOCKBACK_DELAY_E, CheckType.KILLAURA_G, CheckType.AIM_A, CheckType.AIM_B, CheckType.AIM_C, CheckType.AIM_D,
            CheckType.ANTIFIREBALL_A, CheckType.ANTIFIREBALL_B, CheckType.AIM_E, CheckType.AIM_F, CheckType.AIM_G, CheckType.AIM_H, CheckType.AIM_I, CheckType.AIM_K, CheckType.AIM_L, CheckType.AIM_M, CheckType.AIM_N, CheckType.AIM_P, CheckType.TIMER_C, CheckType.KILLAURA_N, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J, CheckType.BADPACKETS_K, CheckType.BADPACKETS_L, CheckType.BADPACKETS_M, CheckType.BADPACKETS_N, CheckType.BADPACKETS_O, CheckType.BADPACKETS_P, CheckType.BADPACKETS_Q, CheckType.BADPACKETS_R, CheckType.BADPACKETS_S, CheckType.BADPACKETS_T, CheckType.BADPACKETS_U, CheckType.BADPACKETS_V, CheckType.BADPACKETS_W, CheckType.BADPACKETS_X, CheckType.WTAP_B, CheckType.HORSEJUMP_A, CheckType.AUTORESPAWN_A, CheckType.CRASHER_A, CheckType.CRASHER_B, CheckType.BADPACKETS_Y,
            CheckType.CRASHER_C, CheckType.CRASHER_D, CheckType.CRASHER_E, CheckType.CRASHER_F, CheckType.VEHICLE_A, CheckType.VEHICLE_B, CheckType.VEHICLE_C, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B, CheckType.PACKETORDER_C, CheckType.PACKETORDER_D, CheckType.PACKETORDER_E, CheckType.AUTOBLOCK_A, CheckType.AUTOBLOCK_B,
            CheckType.HITBOX_C, CheckType.NOSLOW_B, CheckType.BACKTRACK_G, CheckType.FAKELAG_D,
            CheckType.MISPLACE_A, CheckType.MISPLACE_B, CheckType.HITBOX_D, CheckType.REACH_D, CheckType.WALL_D,
            CheckType.WALL_E, CheckType.CRYSTALAURA_A, CheckType.ANCHORAURA_A,
            CheckType.AUTOTOTEM_A, CheckType.INTERACT_F);

    /**
     * No mitigation by default ({@code mitigate: false}): a confirmed violation only alerts and logs. These shipped
     * with mitigate false in config.yml before the file was cut down to the owner's own changes (2026-12-16).
     */
    private static final Set<CheckType> NO_MITIGATE = EnumSet.of(
            CheckType.HITBOX_C, CheckType.KILLAURA_H, CheckType.BACKTRACK_F, CheckType.BACKTRACK_G, CheckType.FAKELAG_D,
            CheckType.VELOCITY_D,
            CheckType.VELOCITY_E, CheckType.VELOCITY_F, CheckType.VELOCITY_G, CheckType.VELOCITY_H, CheckType.VELOCITY_I, CheckType.VELOCITY_J, CheckType.KNOCKBACK_DELAY_C, CheckType.KNOCKBACK_DELAY_D, CheckType.KNOCKBACK_DELAY_E,
            CheckType.CRITICALS_E,
            CheckType.NOSLOW_B, CheckType.SPEED_C, CheckType.JUMP_A, CheckType.SPRINT_A, CheckType.SPRINT_B, CheckType.SPRINT_C,
            CheckType.GROUNDSPOOF_A, CheckType.GROUNDSPOOF_B, CheckType.PINGSPOOF_D, CheckType.PINGSPOOF_E,
            CheckType.PINGSPOOF_F, CheckType.PINGSPOOF_G, CheckType.PINGSPOOF_H, CheckType.LAGSCORE_A, CheckType.SHIFT_A,
            CheckType.BADPACKETS_L, CheckType.BADPACKETS_M, CheckType.BADPACKETS_N, CheckType.BADPACKETS_O,
            CheckType.BADPACKETS_P, CheckType.BADPACKETS_Q, CheckType.BADPACKETS_R, CheckType.BADPACKETS_S,
            CheckType.BADPACKETS_T, CheckType.BADPACKETS_U, CheckType.BADPACKETS_V, CheckType.BADPACKETS_W, CheckType.BADPACKETS_X, CheckType.BADPACKETS_Y,
            CheckType.WTAP_A,
            CheckType.WTAP_B, CheckType.WTAP_C, CheckType.WTAP_D, CheckType.WTAP_E, CheckType.BLOCKHIT_A,
            CheckType.HITSELECT_A, CheckType.HITSELECT_B,
            CheckType.AUTOFISH_B, CheckType.NUKER_A, CheckType.NUKER_B, CheckType.NUKER_C, CheckType.SCAFFOLD_G, CheckType.SCAFFOLD_H, CheckType.SCAFFOLD_I, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B,
            CheckType.PACKETORDER_C, CheckType.PACKETORDER_D, CheckType.PACKETORDER_E, CheckType.AUTOBLOCK_A, CheckType.AUTOBLOCK_B, CheckType.CHESTSTEALER_A,
            CheckType.CHESTSTEALER_B, CheckType.CHESTSTEALER_C, CheckType.AUTOPOT_A, CheckType.AUTOPOT_B, CheckType.AUTOPOT_C, CheckType.REFILL_A,
            CheckType.REFILL_B, CheckType.FASTEAT_A, CheckType.FASTBOW_A, CheckType.FASTBOW_B, CheckType.REGEN_A,
            CheckType.TOWER_A, CheckType.HORSEJUMP_A, CheckType.ANTIFIREBALL_A, CheckType.ANTIFIREBALL_B, CheckType.AUTORESPAWN_A, CheckType.TICKBASE_A,
            CheckType.TICKBASE_B, CheckType.CLIENT_A, CheckType.CLIENT_B, CheckType.CLIENT_C, CheckType.CLIENT_D,
            CheckType.CLIENT_E, CheckType.CLIENT_F, CheckType.CLIENT_G, CheckType.CLIENT_H, CheckType.CLIENT_I,
            CheckType.AUTOTOOL_A, CheckType.AUTOTOOL_B, CheckType.FASTLADDER_A, CheckType.AUTOCLICKER_J, CheckType.AIM_K, CheckType.AIM_L, CheckType.AIM_M, CheckType.AIM_N, CheckType.AIM_P,
            CheckType.MISPLACE_A, CheckType.MISPLACE_B, CheckType.HITBOX_D, CheckType.REACH_D, CheckType.WALL_D,
            CheckType.WALL_E, CheckType.INTERACT_E, CheckType.INVENTORY_WALK_D, CheckType.CRASHER_F, CheckType.VEHICLE_A, CheckType.VEHICLE_B, CheckType.VEHICLE_C,
            CheckType.CRYSTALAURA_A, CheckType.ANCHORAURA_A, CheckType.AUTOTOTEM_A, CheckType.INTERACT_F,
            // Alert/log only (STATUS): aim and click statistics, the baits and ReachC/BacktrackE never cancel hits.
            CheckType.AIM_A, CheckType.AIM_B, CheckType.AIM_C, CheckType.AIM_D, CheckType.AIM_E, CheckType.AIM_F,
            CheckType.AIM_G, CheckType.AIM_H, CheckType.AIM_I, CheckType.KILLAURA_F,
            CheckType.AUTOCLICKER_D, CheckType.BACKTRACK_E, CheckType.REACH_C, CheckType.KILLAURA_K,
            CheckType.KILLAURA_L);

    /** Mitigation unless the check is log only or in {@link #NO_MITIGATE}. */
    static boolean defaultMitigate(CheckType type) {
        return !LOG_ONLY.contains(type) && !NO_MITIGATE.contains(type);
    }

    /** No auto-ban by default (ban-vl and ban-weight 0). */
    static boolean defaultNoBan(CheckType type) {
        return LOG_ONLY.contains(type) || NO_BAN.contains(type);
    }

    /** Writes the five {@link CheckSettings} values of one check; defaults are left out of the file. */
    private static void writeSettings(FileConfiguration file, CheckType type, CheckSettings value) {
        CheckFileValues.set(file, type, "enabled", value.enabled);
        CheckFileValues.set(file, type, "alerts", value.alerts);
        CheckFileValues.set(file, type, "threshold", value.threshold);
        CheckFileValues.set(file, type, "decay", value.decay);
        CheckFileValues.set(file, type, "margin", value.margin);
    }

    /** True while config.yml does not parse: nothing is saved, so the owner's file is never overwritten. */
    private volatile boolean configBroken;
    /** True once a config.yml has been read without errors. */
    private boolean configLoaded;

    /** True while config.yml does not parse (see {@link #load}). */
    boolean configBroken() {
        return configBroken;
    }

    /**
     * Reads config.yml and applies it; false if the file does not parse. A broken file is copied to
     * {@code config.yml.broken-<time>} and never saved over: after a good load the last good settings stay in use,
     * on the first load the built-in defaults run (in memory only) until the file is fixed and reloaded.
     */
    boolean load() {
        plugin.saveDefaultConfig();
        File target = new File(plugin.getDataFolder(), "config.yml");
        String error = parseError(target);
        if (error != null) {
            configBroken = true;
            File copy = new File(plugin.getDataFolder(), "config.yml.broken-" + new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss").format(new java.util.Date()));
            try {
                Files.copy(target.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                copy = null;
            }
            plugin.getLogger().severe("config.yml cannot be read (" + error + "). It is NOT changed or saved"
                    + (copy != null ? "; a copy is in " + copy.getName() : "") + ". "
                    + (configLoaded ? "The last good settings stay in use." : "Built-in defaults are in use.")
                    + " Fix the file and run /ac reload.");
            if (configLoaded) {
                return false;
            }
        } else {
            configBroken = false;
            plugin.reloadConfig();
        }
        FileConfiguration file = plugin.getConfig();
        boolean migrated = false;
        if (!file.getBoolean(DISPLACE_OFF_MIGRATION, false)) {
            // Once: KnockbackDisplace is off until it works properly live (the owner, 2026-11-17). Only once, so an owner
            // who turns one on again keeps it on.
            for (CheckType type : new CheckType[]{CheckType.KNOCKBACK_DISPLACE_A, CheckType.KNOCKBACK_DISPLACE_B,
                    CheckType.KNOCKBACK_DISPLACE_C}) {
                String path = "checks." + type.id() + ".enabled";
                if (file.isSet(path) && file.getBoolean(path)) {
                    file.set(path, false);
                    plugin.getLogger().info("config.yml: " + path + " set to false (KnockbackDisplace is off for now)");
                }
            }
            file.set(DISPLACE_OFF_MIGRATION, true);
            migrated = true;
        }
        if (CheckFileValues.migrate(file, RETIRED_DEFAULTS, plugin.getLogger()::info)) {
            migrated = true;
        }
        // An old default kick message becomes the new one (which names the version the client joined with).
        for (String old : OLD_KICK_MESSAGES) {
            if (old.equals(file.getString(KICK_MESSAGE_PATH))) {
                file.set(KICK_MESSAGE_PATH, VersionGate.DEFAULT_MESSAGE);
                migrated = true;
                plugin.getLogger().info("config.yml: " + KICK_MESSAGE_PATH + " was an old default, now the new one");
            }
        }
        // The defaults from before the rename name the plugin Cryon; an owner's own text stays.
        if (OLD_BAN_COMMAND.equals(file.getString("punishment.ban-command"))) {
            file.set("punishment.ban-command", DEFAULT_BAN_COMMAND);
            migrated = true;
            plugin.getLogger().info("config.yml: punishment.ban-command was the old default, now " + DEFAULT_BAN_COMMAND);
        }
        if ("AntiCheat".equals(file.getString("discord.username"))) {
            file.set("discord.username", "Cryon");
            migrated = true;
            plugin.getLogger().info("config.yml: discord.username was the old default AntiCheat, now Cryon");
        }
        // 1.9+ clients were let in (judged by Reach/Hitbox only) until 2026-12-16; once, the old default false becomes
        // true, so an owner who sets it false again afterwards keeps it.
        if (!file.getBoolean(VERSION_KICK_MIGRATION)) {
            if (file.isSet("client-version.kick") && !file.getBoolean("client-version.kick")) {
                file.set("client-version.kick", true);
                plugin.getLogger().info("config.yml: client-version.kick was the old default false, now true"
                        + " (1.9+ clients are kicked; set it to false to let them in)");
            }
            file.set(VERSION_KICK_MIGRATION, true);
            migrated = true;
        }
        // PredictionA's setback was off until legit traces with blocks had measured the check; once, it goes on.
        if (!file.getBoolean(PREDICTION_SETBACK_MIGRATION)) {
            String path = "checks." + CheckType.PREDICTION_A.id() + ".mitigate";
            if (file.isSet(path) && !file.getBoolean(path)) {
                file.set(path, true);
                plugin.getLogger().info("config.yml: " + path + " was the old default false, now true");
            }
            file.set(PREDICTION_SETBACK_MIGRATION, true);
            migrated = true;
        }
        // The owner, 2026-11-17: impossible and lagged hits are dropped by default. Once, so an owner who turns one off
        // again keeps it off.
        if (!file.getBoolean(CANCEL_HITS_MIGRATION)) {
            for (String path : new String[]{"mitigation.cancel-impossible-hits", "mitigation.cancel-lagged-hits"}) {
                if (file.isSet(path) && !file.getBoolean(path)) {
                    file.set(path, true);
                    plugin.getLogger().info("config.yml: " + path + " was the old default false, now true");
                }
            }
            file.set(CANCEL_HITS_MIGRATION, true);
            migrated = true;
        }
        // The owner, 2026-12-20: names (the shared fake name) on and equipment off by default; show-real-name-in-tab
        // is gone (the real name is always in the tab list now). Once, so an owner who switches them back keeps that.
        if (!file.getBoolean(ANTI_ESP_DEFAULTS_MIGRATION)) {
            if (file.isSet("anti-esp.names") && !file.getBoolean("anti-esp.names")) {
                file.set("anti-esp.names", true);
                plugin.getLogger().info("config.yml: anti-esp.names was the old default false, now true");
            }
            if (file.isSet("anti-esp.equipment") && file.getBoolean("anti-esp.equipment")) {
                file.set("anti-esp.equipment", false);
                plugin.getLogger().info("config.yml: anti-esp.equipment was the old default true, now false");
            }
            if (file.isSet("anti-esp.show-real-name-in-tab")) {
                file.set("anti-esp.show-real-name-in-tab", null);
                plugin.getLogger().info("config.yml: anti-esp.show-real-name-in-tab removed (real names are always in tab)");
            }
            file.set(ANTI_ESP_DEFAULTS_MIGRATION, true);
            migrated = true;
        }
        // KillAuraL's clone cap was 5 (too few for a Prison mob on one guard); once, the old default becomes 16.
        if (!file.getBoolean(CLONE_CAP_MIGRATION) && file.getConfigurationSection("guard-clone") != null) {
            if (file.getInt("guard-clone.max-clones", -1) == 5) {
                file.set("guard-clone.max-clones", 16);
                plugin.getLogger().info("config.yml: guard-clone.max-clones was the old default 5, now 16");
            }
            file.set(CLONE_CAP_MIGRATION, true);
            migrated = true;
        }
        if (migrated) {
            save();
        }
        CheckConfig next = CheckConfig.defaults();
        for (CheckType type : CheckType.values()) {
            ConfigurationSection s = file.getConfigurationSection("checks." + type.id());
            CheckSettings d = CheckConfig.defaultSettings(type);
            if (s == null) {
                continue;
            }
            try {
                next = next.with(type, new CheckSettings(s.getBoolean("enabled", d.enabled),
                        s.getBoolean("alerts", d.alerts), s.getDouble("threshold", d.threshold),
                        s.getDouble("decay", d.decay), s.getDouble("margin", d.margin)));
            } catch (IllegalArgumentException e) {
                plugin.getLogger().warning("Invalid settings for " + type.id() + " (" + e.getMessage()
                        + "); using defaults.");
            }
        }
        config = next;
        Punishments nextPunishments = Punishments.defaults();
        BanRules.Mode mode = BanRules.Mode.parse(file.getString("punishment.mode", "simple"));
        if (mode == null) {
            plugin.getLogger().warning("punishment.mode must be simple or advanced; using simple.");
            mode = BanRules.Mode.SIMPLE;
        }
        BanRules nextRules = BanRules.DEFAULT.withMode(mode)
                .withCountFlags(file.getBoolean("punishment.simple.count-flags", false))
                .withScoring(file.getDouble("punishment.advanced.ban-score", BanRules.DEFAULT_BAN_SCORE),
                        file.getDouble("punishment.advanced.half-life-minutes", BanRules.DEFAULT_HALF_LIFE_MINUTES),
                        file.getDouble("punishment.advanced.flag-factor", BanRules.DEFAULT_FLAG_FACTOR),
                        file.getDouble("punishment.advanced.combo-bonus", BanRules.DEFAULT_COMBO_BONUS),
                        file.getLong("punishment.memory-minutes", BanRules.DEFAULT_MEMORY_MINUTES));
        for (CheckType type : CheckType.values()) {
            String path = "checks." + type.id() + ".";
            nextPunishments = nextPunishments.withMitigate(type, file.getBoolean(path + "mitigate",
                    (Boolean) CheckFileValues.defaultValue(type, "mitigate")))
                    .withSetbackVl(type, file.getInt(path + "setback-vl",
                            (Integer) CheckFileValues.defaultValue(type, "setback-vl")));
            nextRules = nextRules
                    .withBanVl(type, file.getInt(path + "ban-vl", (Integer) CheckFileValues.defaultValue(type, "ban-vl")))
                    .withWeight(type, file.getDouble(path + "ban-weight",
                            (Double) CheckFileValues.defaultValue(type, "ban-weight")));
        }
        punishments = nextPunishments;
        banRules = nextRules;
        List<Long> steps = new ArrayList<>();
        for (Object o : file.getList("punishment.escalation", new ArrayList<>())) {
            try {
                steps.add(Math.max(0L, Long.parseLong(String.valueOf(o).trim())));
            } catch (NumberFormatException e) {
                plugin.getLogger().warning("punishment.escalation: '" + o + "' is not a number of minutes; skipped.");
            }
        }
        long[] nextEscalation = new long[steps.size()];
        for (int i = 0; i < nextEscalation.length; i++) {
            nextEscalation[i] = steps.get(i);
        }
        escalation = nextEscalation;
        cancelHits = file.getBoolean("mitigation.cancel-hits", true);
        cancelHitsNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, file.getLong("mitigation.cancel-hits-ms",
                DEFAULT_CANCEL_HITS_MS)));
        setback = file.getBoolean("mitigation.setback", true);
        setbackFirstFail = file.getBoolean("mitigation.setback-first-fail", true);
        setbackRules = SetbackRules.read(file);
        timerDrop = file.getBoolean("mitigation.timer-drop", true);
        velocityProbe = file.getBoolean("velocity-probe.enabled", false);
        velocityProbeIntervalSeconds = Math.max(10L, file.getLong("velocity-probe.interval-seconds", 60L));
        // VelocityA judges an axis from 0.1 blocks/tick; above 0.42 it would be a full jump.
        velocityProbeVertical = Math.max(0.1D, Math.min(0.42D, file.getDouble("velocity-probe.vertical", 0.15D)));
        clientRules = new ClientRules(
                file.isList("client.forbidden-brands") ? file.getStringList("client.forbidden-brands")
                        : ClientRules.DEFAULT_BRANDS,
                file.isList("client.forbidden-mods") ? file.getStringList("client.forbidden-mods")
                        : ClientRules.DEFAULT_MODS,
                file.isList("client.forbidden-channels") ? file.getStringList("client.forbidden-channels")
                        : ClientRules.DEFAULT_CHANNELS,
                file.getBoolean("client.forge-mod-list", true),
                file.isList("client.brand-channels") ? file.getStringList("client.brand-channels")
                        : ClientRules.DEFAULT_BRAND_CHANNELS,
                file.getInt("client.score-threshold", ClientRules.DEFAULT_SCORE_THRESHOLD));
        replaySettings = ReplaySettings.read(file);
        ReplayService r = replays;
        if (r != null) {
            r.settingsChanged();
        }
        ReportService reportService = reports;
        if (reportService != null) {
            reportService.configure(ReportSettings.read(file));
        }
        blinkSetback = file.getBoolean("mitigation.blink-setback", true);
        cpsCap = file.getBoolean("mitigation.cps-cap", false);
        cpsCapLimit = clampCps(file.getInt("mitigation.cps-cap-limit", DEFAULT_CPS_CAP));
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, file.getLong("alerts.cooldown-ms", 0L)));
        ratingHalfLifeNanos = (long) (Math.max(0.5D, file.getDouble("rating.half-life-minutes",
                DEFAULT_RATING_HALF_LIFE_MINUTES)) * 60e9);
        ratingAlerts = file.getBoolean("rating.alerts", true);
        strictness.setSettings(readStrictness(file));
        autoBan = file.getBoolean("punishment.auto-ban", false);
        cancelImpossibleHits = file.getBoolean("mitigation.cancel-impossible-hits", true);
        validateHits = file.getBoolean("mitigation.validate-hits", true);
        cancelLaggedHits = file.getBoolean("mitigation.cancel-lagged-hits", true);
        swordBlockFix = file.getBoolean("mitigation.sword-block-fix", true);
        itemUseFix = file.getBoolean("mitigation.item-use-fix", true);
        String command = file.getString("punishment.ban-command", DEFAULT_BAN_COMMAND);
        banCommand = command == null || command.trim().isEmpty() ? DEFAULT_BAN_COMMAND : command.trim();
        banMinutes = Math.max(0L, file.getLong("punishment.ban-minutes", DEFAULT_BAN_MINUTES));
        bans.setEnabled(file.getBoolean("punishment.ban-wave.enabled", false));
        bans.banWave().configure(file.getLong("punishment.ban-wave.interval-minutes", BanWave.DEFAULT_INTERVAL_MINUTES),
                file.getLong("punishment.ban-wave.random-minutes", BanWave.DEFAULT_JITTER_MINUTES),
                file.getLong("punishment.ban-wave.min-queue-minutes", BanWave.DEFAULT_MIN_QUEUE_MINUTES),
                System.currentTimeMillis(), java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        discord.configure(DiscordWebhook.Settings.read(file));
        ShieldSettings nextShield = ShieldSettings.defaults();
        for (ShieldOption option : ShieldOption.values()) {
            nextShield = nextShield.with(option, file.getBoolean("anti-esp." + option.key(), option.defaultValue()));
        }
        String fakeName = file.getString("anti-esp.fake-name", ShieldSettings.DEFAULT_FAKE_NAME);
        nextShield = nextShield.withFakeName(fakeName);
        if (!nextShield.fakeName().equals(fakeName)) {
            plugin.getLogger().warning("anti-esp.fake-name '" + fakeName + "' is not a valid player name (1-16 of"
                    + " A-Z, a-z, 0-9, _); using " + nextShield.fakeName());
        }
        shield = nextShield;
        history.configure(file.getBoolean("history.enabled", true), file.getInt("history.retention-days", 30));
        alts.configure(file.getBoolean("alts.enabled", true),
                file.getInt("alts.alert-score", AltService.DEFAULT_ALERT_SCORE),
                file.getInt("alts.strong-score", AltService.DEFAULT_STRONG_SCORE),
                file.getInt("alts.retention-days", AltService.DEFAULT_RETENTION_DAYS),
                file.getInt("alts.banned-retention-days", AltService.DEFAULT_BANNED_RETENTION_DAYS),
                file.getBoolean("alts.discord", true));
        warnUnknownChecks(file);
        if (!configBroken) {
            configLoaded = true;
        }
        return !configBroken;
    }

    /** The YAML error in config.yml, or null if it parses. */
    private static String parseError(File file) {
        if (!file.isFile()) {
            return null;
        }
        try {
            new org.bukkit.configuration.file.YamlConfiguration().loadFromString(
                    new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
            return null;
        } catch (org.bukkit.configuration.InvalidConfigurationException e) {
            String m = String.valueOf(e.getMessage());
            int nl = m.indexOf('\n');
            return nl > 0 ? m.substring(0, nl) + " ..." : m;
        } catch (IOException e) {
            return e.toString();
        }
    }

    /** Warns about check IDs and per-check keys under {@code checks:} that do nothing (a typo such as reacha:). */
    private void warnUnknownChecks(FileConfiguration file) {
        ConfigurationSection checks = file.getConfigurationSection("checks");
        if (checks == null) {
            return;
        }
        java.util.Set<String> keys = new java.util.HashSet<>(java.util.Arrays.asList(CheckFileValues.KEYS));
        for (String id : checks.getKeys(false)) {
            CheckType type = CheckType.byId(id);
            if (type == null || !type.id().equals(id)) {
                plugin.getLogger().warning("config.yml: checks." + id + " is not a check ID"
                        + (type != null ? " (did you mean " + type.id() + "?)" : "") + "; ignored.");
                continue;
            }
            ConfigurationSection s = checks.getConfigurationSection(id);
            if (s == null) {
                plugin.getLogger().warning("config.yml: checks." + id + " is not a section; ignored.");
                continue;
            }
            for (String key : s.getKeys(false)) {
                if (!keys.contains(key)) {
                    plugin.getLogger().warning("config.yml: checks." + id + "." + key + " is not a check setting ("
                            + String.join(", ", CheckFileValues.KEYS) + "); ignored.");
                }
            }
        }
    }

    /** Alt linking ({@code /ac alts}). */
    public AltService alts() {
        return alts;
    }

    /** Main thread: an alt match for staff (chat with alert permission, console) and violations.log. */
    void altAlert(String chat, String log) {
        writeLine(System.currentTimeMillis(), null, log);
        staff(chat);
    }

    /** Persistent per-player violation history ({@code /ac lookup}). */
    public HistoryService history() {
        return history;
    }

    public CheckConfig config() {
        return config;
    }

    /** Toggles a check's {@code enabled} flag, saves {@code config.yml} and applies it. Returns the new state. */
    boolean toggle(CheckType type) {
        boolean value = !config.get(type).enabled;
        setEnabled(type, value, "command");
        return value;
    }

    /** Sets a check's {@code enabled} flag, saves {@code config.yml} and applies it. */
    public void setEnabled(CheckType type, boolean value, String actor) {
        update(type, config.get(type).withEnabled(value), actor);
    }

    /** Sets whether a check raises chat alerts (violations are always logged), saves and applies it. */
    public void setAlerts(CheckType type, boolean value, String actor) {
        update(type, config.get(type).withAlerts(value), actor);
    }

    /** Replaces all settings of one check, saves {@code config.yml} and applies them (immutable swap). */
    public void update(CheckType type, CheckSettings value, String actor) {
        writeSettings(plugin.getConfig(), type, value);
        save();
        config = config.with(type, value);
        plugin.getLogger().info(actor + " changed " + type.id() + ": " + value);
    }

    /** Replaces the settings of several checks with one save of {@code config.yml} (menu bulk actions). */
    public void updateAll(Map<CheckType, CheckSettings> values, String actor) {
        FileConfiguration file = plugin.getConfig();
        CheckConfig next = config;
        for (Map.Entry<CheckType, CheckSettings> e : values.entrySet()) {
            writeSettings(file, e.getKey(), e.getValue());
            next = next.with(e.getKey(), e.getValue());
        }
        save();
        config = next;
        plugin.getLogger().info(actor + " changed " + values.size() + " checks at once");
    }

    /**
     * Network thread, right after {@code clientAttack}: true if the attack must be dropped because even the nearest
     * point of its target was beyond reach when it arrived, or because the client held it back (BlinkB's proof), or
     * because a client with a confirmed Backtrack/FakeLag is holding packets right now ({@link LagChecks#laggedHit}),
     * or because a combat check confirmed cheating in the last {@code mitigation.cancel-hits-ms} ({@link #punish}).
     */
    boolean shouldCancelAttack(Session session, long now) {
        if (cpsCap && overCpsCap(session, now)) {
            return true;
        }
        if (cancelHits && session.hitsCancelled(now)) {
            session.countMitigatedAttack();
            return true;
        }
        LagChecks lag = session.check(LagChecks.class);
        if (cancelLaggedHits && lag != null && lag.laggedHit(session.context(), now)) {
            return true;
        }
        if (!cancelImpossibleHits) {
            return false;
        }
        if (lag != null && config.get(CheckType.BLINK_B).enabled && lag.heldHit(now)) {
            return true;
        }
        if (lag != null && config.get(CheckType.BLINK_G).enabled && lag.heldInbound(session.context(), now)) {
            // BlinkG proved that the client sits on the server's packets right now (Blink In): it aims at a world it
            // chose to stop updating.
            return true;
        }
        if (session.check(CombatChecks.class) == null || !session.fullChecks()) {
            // At arrival a Via client's targets may be modelled ticks behind (skipped idle ticks); only flag those.
            return false;
        }
        CheckSettings reachB = config.get(CheckType.REACH_B);
        double excess = session.context().lastAttackPointExcess();
        return reachB.enabled && excess > reachB.margin;
    }

    /**
     * CPS cap: true if this attack is a click beyond {@link #cpsCapLimit()} in the last second of client time
     * ({@link AutoClickerChecks#clicksLastSecond}; 1.8.9 sends the swing before the attack, so the click is counted).
     * The player is told at most every {@link #CPS_MESSAGE_NANOS}. Native 1.8 clients only (no click count otherwise).
     */
    private boolean overCpsCap(Session session, long now) {
        AutoClickerChecks clicker = session.check(AutoClickerChecks.class);
        if (clicker == null) {
            return false;
        }
        PlayerContext context = session.context();
        int limit = cpsCapLimit;
        if (clicker.clicksLastSecond(Math.max(context.clicksThisTick(), context.attacksThisTick())) <= limit) {
            return false;
        }
        session.countCpsCappedAttack();
        if (session.cpsMessageDue(now, CPS_MESSAGE_NANOS)) {
            UUID id = context.uuid();
            String message = ChatTheme.PREFIX + ChatColor.RED + "Your hits do not count above " + limit + " CPS"
                    + ChatColor.WHITE + " - click below " + limit + " CPS.";
            if (plugin.isEnabled()) {
                Bukkit.getScheduler().runTask(plugin, () -> {
                    Player p = Bukkit.getPlayer(id);
                    if (p != null) {
                        p.sendMessage(message);
                    }
                });
            }
        }
        return true;
    }

    private static int clampCps(int value) {
        return Math.max(MIN_CPS_CAP, Math.min(MAX_CPS_CAP, value));
    }

    /** Drop hits beyond {@link #cpsCapLimit()} clicks per second and tell the player. */
    public boolean cpsCap() {
        return cpsCap;
    }

    public void setCpsCap(boolean value, String actor) {
        plugin.getConfig().set("mitigation.cps-cap", value);
        save();
        cpsCap = value;
        plugin.getLogger().info(actor + " set cps-cap " + (value ? "on" : "off"));
    }

    public int cpsCapLimit() {
        return cpsCapLimit;
    }

    public void setCpsCapLimit(int value, String actor) {
        int limit = clampCps(value);
        plugin.getConfig().set("mitigation.cps-cap-limit", limit);
        save();
        cpsCapLimit = limit;
        plugin.getLogger().info(actor + " set cps-cap-limit to " + limit);
    }

    /** End a sword block the server still holds when the player attacks, or opens or closes a window. */
    public boolean swordBlockFix() {
        return swordBlockFix;
    }

    /** End a meal, drink or bow draw the server goes on with when the player attacks in it. */
    public boolean itemUseFix() {
        return itemUseFix;
    }

    public boolean cancelImpossibleHits() {
        return cancelImpossibleHits;
    }

    public void setCancelImpossibleHits(boolean value, String actor) {
        plugin.getConfig().set("mitigation.cancel-impossible-hits", value);
        save();
        cancelImpossibleHits = value;
        plugin.getLogger().info(actor + " set cancel-impossible-hits " + (value ? "on" : "off"));
    }

    public boolean validateHits() {
        return validateHits;
    }

    public void setValidateHits(boolean value, String actor) {
        plugin.getConfig().set("mitigation.validate-hits", value);
        save();
        validateHits = value;
        plugin.getLogger().info(actor + " set validate-hits " + (value ? "on" : "off"));
    }

    public boolean cancelLaggedHits() {
        return cancelLaggedHits;
    }

    public void setCancelLaggedHits(boolean value, String actor) {
        plugin.getConfig().set("mitigation.cancel-lagged-hits", value);
        save();
        cancelLaggedHits = value;
        plugin.getLogger().info(actor + " set cancel-lagged-hits " + (value ? "on" : "off"));
    }

    public boolean autoBan() {
        return autoBan;
    }

    public void setAutoBan(boolean value, String actor) {
        plugin.getConfig().set("punishment.auto-ban", value);
        save();
        autoBan = value;
        plugin.getLogger().info(actor + " set auto-ban " + (value ? "on" : "off"));
    }

    /** Drop the attacks of a player a combat check confirmed in the last {@link #cancelHitsMillis()}. */
    public boolean cancelHits() {
        return cancelHits;
    }

    public void setCancelHits(boolean value, String actor) {
        plugin.getConfig().set("mitigation.cancel-hits", value);
        save();
        cancelHits = value;
        plugin.getLogger().info(actor + " set cancel-hits " + (value ? "on" : "off"));
    }

    public long cancelHitsMillis() {
        return TimeUnit.NANOSECONDS.toMillis(cancelHitsNanos);
    }

    public void setCancelHitsMillis(long value, String actor) {
        plugin.getConfig().set("mitigation.cancel-hits-ms", value);
        save();
        cancelHitsNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, value));
        plugin.getLogger().info(actor + " set cancel-hits-ms to " + value);
    }

    /** Set a player back to the last safe position when a movement check confirms cheating. */
    /** Drop movement packets beyond real time (TimerA), so timer gives no extra server ticks. */
    /** Console line with a player's client (brand, Forge mods, channels) when it becomes known. Any thread. */
    void logClient(String name, String summary) {
        plugin.getLogger().info(name + " client: " + summary);
    }

    /** Forbidden brands, Forge mods and channels for ClientA-C. Any thread. */
    public ClientRules clientRules() {
        return clientRules;
    }

    public boolean timerDrop() {
        return timerDrop;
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
        plugin.getConfig().set("velocity-probe.enabled", value);
        save();
        velocityProbe = value;
        plugin.getLogger().info(actor + " set velocity-probe " + (value ? "on" : "off"));
    }

    public void setTimerDrop(boolean value, String actor) {
        plugin.getConfig().set("mitigation.timer-drop", value);
        save();
        timerDrop = value;
        plugin.getLogger().info(actor + " set timer-drop " + (value ? "on" : "off"));
    }

    ReplaySettings replaySettings() {
        return replaySettings;
    }

    public boolean replayEnabled() {
        return replaySettings.enabled;
    }

    public void setReplayEnabled(boolean value, String actor) {
        plugin.getConfig().set("replay.enabled", value);
        save();
        replaySettings = replaySettings.withEnabled(value);
        plugin.getLogger().info(actor + " set replay " + (value ? "on" : "off"));
        ReplayService r = replays;
        if (r != null) {
            r.settingsChanged();
        }
    }

    public boolean testMode() {
        return replaySettings.testMode;
    }

    /** Test mode: every flag of every player saves a replay to {@code replays/test/}. Stored in config.yml. */
    public void setTestMode(boolean value, String actor) {
        plugin.getConfig().set("replay.test-mode", value);
        save();
        replaySettings = replaySettings.withTestMode(value);
        plugin.getLogger().info(actor + " set test mode " + (value ? "on" : "off"));
        ReplayService r = replays;
        if (r != null) {
            r.settingsChanged();
        }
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

    /** Live telemetry ({@code telemetry.*}); every failure is counted there. */
    void setTelemetry(TelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    public boolean setback() {
        return setback;
    }

    public void setSetback(boolean value, String actor) {
        plugin.getConfig().set("mitigation.setback", value);
        save();
        setback = value;
        plugin.getLogger().info(actor + " set setback " + (value ? "on" : "off"));
    }

    /** PredictionA sets back on every failure, not only a confirmed one (it is exact: legit traces never fail it). */
    public boolean setbackFirstFail() {
        return setbackFirstFail;
    }

    /** {@code mitigation.setback-loop.*} and {@code mitigation.setback-resync-blocks}; any thread. */
    SetbackRules setbackRules() {
        return setbackRules;
    }

    public void setSetbackFirstFail(boolean value, String actor) {
        plugin.getConfig().set("mitigation.setback-first-fail", value);
        save();
        setbackFirstFail = value;
        plugin.getLogger().info(actor + " set setback-first-fail " + (value ? "on" : "off"));
    }

    /** Set a player back to where a blink began on every failed Blink check (BlinkB-F; BlinkA is log only, BlinkG holds no movement). */
    public boolean blinkSetback() {
        return blinkSetback;
    }

    public void setBlinkSetback(boolean value, String actor) {
        plugin.getConfig().set("mitigation.blink-setback", value);
        save();
        blinkSetback = value;
        plugin.getLogger().info(actor + " set blink-setback " + (value ? "on" : "off"));
    }

    public Punishments punishments() {
        return punishments;
    }

    /** Sets whether a confirmed violation of {@code type} cancels hits or sets back ({@link Punishments#kind}). */
    public void setMitigate(CheckType type, boolean value, String actor) {
        CheckFileValues.set(plugin.getConfig(), type, "mitigate", value);
        save();
        punishments = punishments.withMitigate(type, value);
        plugin.getLogger().info(actor + " set " + type.id() + " mitigate " + (value ? "on" : "off"));
    }

    /** Auto-ban rules (mode, ban-vl and weight per check, score); read on network threads. */
    public BanRules banRules() {
        return banRules;
    }

    /** Simple mode: the count of {@code type} (confirmed or flags) before auto-ban (0 = never). */
    public void setBanVl(CheckType type, int value, String actor) {
        value = Math.max(0, value);
        CheckFileValues.set(plugin.getConfig(), type, "ban-vl", value);
        save();
        banRules = banRules.withBanVl(type, value);
        plugin.getLogger().info(actor + " set " + type.id() + " ban-vl " + value);
    }

    /** Advanced mode: points per confirmed violation of {@code type} (0 = never counts). */
    public void setBanWeight(CheckType type, double value, String actor) {
        value = Math.max(0.0D, value);
        CheckFileValues.set(plugin.getConfig(), type, "ban-weight", value);
        save();
        banRules = banRules.withWeight(type, value);
        plugin.getLogger().info(actor + " set " + type.id() + " ban-weight " + value);
    }

    public void setBanMode(BanRules.Mode value, String actor) {
        plugin.getConfig().set("punishment.mode", value.name().toLowerCase(java.util.Locale.ROOT));
        save();
        banRules = banRules.withMode(value);
        banTrackers.clear();
        plugin.getLogger().info(actor + " set auto-ban mode " + value);
    }

    /** Simple mode: whether every flag counts towards ban-vl, not only confirmed violations. */
    public void setCountFlags(boolean value, String actor) {
        plugin.getConfig().set("punishment.simple.count-flags", value);
        save();
        banRules = banRules.withCountFlags(value);
        banTrackers.clear();
        plugin.getLogger().info(actor + " set auto-ban count-flags " + value);
    }

    /** Minutes of the 1st, 2nd, ... auto-ban (0 = permanent); empty = always {@link #banMinutes()}. */
    public long[] escalation() {
        return escalation.clone();
    }

    /** The auto-ban state of an online or recently flagged player, or null. */
    public BanTracker banTracker(UUID player) {
        return banTrackers.get(player);
    }

    /**
     * Writes the {@link ClaudeConfig} preset into config.yml (one save) and applies it: every check's settings, ban-vl
     * and ban-weight, advanced auto-ban with escalation, and cancelling of impossible and lagged hits. Whether
     * auto-ban is on is left as it is.
     */
    public void applyClaudeConfig(String actor) {
        FileConfiguration file = plugin.getConfig();
        for (CheckType type : CheckType.values()) {
            writeSettings(file, type, ClaudeConfig.settings(type));
            CheckFileValues.set(file, type, "ban-vl", ClaudeConfig.banVl(type));
            CheckFileValues.set(file, type, "ban-weight", BanRules.defaultWeight(type));
        }
        BanRules r = ClaudeConfig.banRules();
        file.set("punishment.mode", "advanced");
        file.set("punishment.simple.count-flags", r.countFlags);
        file.set("punishment.advanced.ban-score", r.banScore);
        file.set("punishment.advanced.half-life-minutes", r.halfLifeMinutes);
        file.set("punishment.advanced.flag-factor", r.flagFactor);
        file.set("punishment.advanced.combo-bonus", r.comboBonus);
        file.set("punishment.memory-minutes", r.memoryMinutes);
        List<Long> steps = new ArrayList<>();
        for (long m : ClaudeConfig.ESCALATION) {
            steps.add(m);
        }
        file.set("punishment.escalation", steps);
        file.set("mitigation.cancel-impossible-hits", true);
        file.set("mitigation.cancel-lagged-hits", true);
        file.set("preset", ClaudeConfig.NAME);
        save();
        load();
        banTrackers.clear();
        plugin.getLogger().info(actor + " applied " + ClaudeConfig.NAME);
    }

    /** How long an auto-ban lasts; 0 = permanent through {@link #banCommand()}. */
    public long banMinutes() {
        return banMinutes;
    }

    public void setBanMinutes(long value, String actor) {
        value = Math.max(0L, value);
        plugin.getConfig().set("punishment.ban-minutes", value);
        save();
        banMinutes = value;
        plugin.getLogger().info(actor + " set ban-minutes to " + value);
    }

    public String banCommand() {
        return banCommand;
    }

    /** Blank input falls back to {@link #DEFAULT_BAN_COMMAND}, as in {@link #load()}. */
    public void setBanCommand(String value, String actor) {
        value = value == null || value.trim().isEmpty() ? DEFAULT_BAN_COMMAND : value.trim();
        plugin.getConfig().set("punishment.ban-command", value);
        save();
        banCommand = value;
        plugin.getLogger().info(actor + " set ban command to: " + value);
    }

    /** Anti-ESP switches; read on network threads for every shielded packet. */
    public ShieldSettings shield() {
        return shield;
    }

    /** Sets one anti-ESP switch, saves {@code config.yml} and applies it. */
    public void setShield(ShieldOption option, boolean value, String actor) {
        plugin.getConfig().set("anti-esp." + option.key(), value);
        save();
        shield = shield.with(option, value);
        plugin.getLogger().info(actor + " set anti-esp " + option.key() + " " + (value ? "on" : "off"));
    }

    public long alertCooldownMillis() {
        return TimeUnit.NANOSECONDS.toMillis(alertCooldownNanos);
    }

    public void setAlertCooldownMillis(long value, String actor) {
        plugin.getConfig().set("alerts.cooldown-ms", value);
        save();
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, value));
        plugin.getLogger().info(actor + " set alert cooldown to " + value + " ms");
    }

    /** Failed attacks reported for a check since the server started (confirmed or not). */
    public long failedCount(CheckType type) {
        return failedCount.get(type.ordinal());
    }

    /** Confirmed violations (buffer at or above threshold) for a check since the server started. */
    public long confirmedCount(CheckType type) {
        return confirmedCount.get(type.ordinal());
    }

    /** Writes {@code config.yml} through a temporary file and a rename, so a crash never leaves it half-written. */
    private void save() {
        if (configBroken) {
            plugin.getLogger().severe("config.yml cannot be read, so this change is NOT saved (it applies until the"
                    + " next restart). Fix the file and run /ac reload.");
            return;
        }
        File target = new File(plugin.getDataFolder(), "config.yml");
        File tmp = new File(plugin.getDataFolder(), "config.yml.tmp");
        try {
            Files.write(tmp.toPath(), plugin.getConfig().saveToString().getBytes(StandardCharsets.UTF_8));
            try {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot save config.yml: " + e);
        }
    }

    /** Toggles whether a staff member receives alerts. Returns true if alerts are now on. */
    boolean toggleAlerts(UUID staff) {
        if (alertsMuted.remove(staff)) {
            return true;
        }
        alertsMuted.add(staff);
        return false;
    }

    // ---- sessions --------------------------------------------------------------------------------------------------

    /** Players WallB may not count as cover right now; shared with {@link WallService}, which keeps it current. */
    PlayerObstacles obstacles() {
        return obstacles;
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
                    file.getDouble("adaptive.history-half-life-days", d.historyHalfLifeDays),
                    file.getDouble("adaptive.shift-boost", d.shiftBoost));
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("adaptive: " + e.getMessage() + "; adaptive strictness is off");
            return StrictnessSettings.OFF;
        }
    }

    StrictnessSettings strictnessSettings() {
        return strictness.settings();
    }

    /** What this server's ViaVersion does to 1.13+ clients' blocks ({@code ModernBlocks} flags; set once at enable). */
    private volatile int viaBlocks;

    void viaBlocks(int flags) {
        viaBlocks = flags;
    }

    void attach(Session session) {
        // Per session, so a violation reaches its session without a lookup (punish).
        ViolationSink sink = v -> onViolation(session, v);
        // Adaptive strictness (F9): this player's checks read the server's config tightened per family by the other
        // families' flags (a volatile read per lookup; a new config only when a step changes). Updated on each flag
        // (onViolation) and once a second here.
        AdaptiveStrictness adaptive = new AdaptiveStrictness(this::config, strictness);
        session.setStrictness(adaptive);
        Supplier<CheckConfig> cfg = adaptive::config;
        UUID ratedId = session.context().uuid();
        int[] strictTicks = new int[1];
        session.context().addTickListener((p, nanos) -> {
            if (++strictTicks[0] >= 20) {
                strictTicks[0] = 0;
                CheatRating r = ratedId == null ? null : ratings.get(ratedId);
                if (r != null) {
                    adaptive.update(r, nanos, ratingHalfLifeNanos);
                }
            }
        });
        if (!session.engine().fullPlatform()) {
            attachModern(session, cfg, sink);
            return;
        }
        // Every client, Via-translated ones too: what they are told about others does not depend on the version.
        session.setSpoofNames(shield.names());
        // Brand, Forge mod list and plugin channels: every client; a missing brand is judged for 1.8 clients only.
        session.register(new ClientChecks(cfg, this::clientRules, sink, session.protocol(),
                session.versionName()));
        // Crasher: fed by InboundBridge before the server handles a packet, which it drops on a failure (mitigate).
        // Every client: Via translates 1.9+ packets to 1.8 ones before they reach the bridge, and floods are floods.
        session.register(new CrasherChecks(cfg, sink));
        if (!session.fullChecks()) {
            // 1.9+ clients (ViaVersion) get Reach/Hitbox with their release's geometry (AttackGeometry.setVersion:
            // border, eye heights, look, omission). 1.9-1.21.1 skip idle ticks: the entity model follows the ticks
            // they may have run without a flying packet as optional ticks (PlayerContext.coverSkippedTicks), so every
            // attack is judged; 1.21.2+ end every tick with one when ViaVersion 5.13+ turns CLIENT_TICK_END into
            // one, as 1.8 does (PlayerContext.clientTickEnd).
            // Timer and Velocity judge every 1.9+ client as version branches of the same checks (their release's
            // motion cutoff, axis order and edge rule; ticks it may have skipped: TickGaps), only flags (punish).
            // So does PredictionA (with VelocityD): the release's movement code tick by tick.
            // So do KillAura (A: the attack-then-swing order; B and I on spans proven one tick, I with the release's
            // pick; the aim checks D, F, G, M, N and Aim A-O with the release's eye heights, hitbox and tick gaps),
            // AutoClicker (clicks of a span that may hold skipped ticks spread over them, no interval across it),
            // AutoBlock (the sword block ViaVersion gives the release, B on spans proven one tick), Scaffold, Tower,
            // FastPlace, Interact, FastBreak, AutoTool and Nuker (BlockPick: the release's eye heights, look and
            // inside hits; BreakSpeed: its tool rules; spans that may hold skipped ticks counted at their most and never
            // taken for one tick). BadPackets and PacketOrder too: each rule with the release's packet facts (Protocols,
            // TickSpans; docs/CLIENT-1.9.md). So do the inventory families (InventoryWalk A/B, ChestStealer, Refill,
            // AutoPot, FastEat, FastBow, Regen): tick counts and same-tick rules on spans proven one tick, the C16 only
            // up to 1.11.2. So do KeepSprint (only hits the attack charge surely let slow the sprint) and Criticals (the
            // release's position send rule; D on ticks proven adjacent; E through PredictionA; C stays 1.8). So do WTap
            // (the release's double tap and sneak rules, charged hits), HitSelect, BlockHit and Shift. So does
            // AntiFireball (Fireballs: the release's flight and packet rules). HitboxC, MisplaceB and the hit-point checks
            // with the release's pick (CombatChecks, "1.9+ clients").
            // Other versions give mobs other boxes (1.9+ villagers are taller): their hits on mobs are not judged.
            session.context().setTrackMobs(false);
            // The lag families judge every 1.9+ client as version branches (docs/CLIENT-1.9.md, "Lag"): answers come
            // at the start of a frame as on 1.8.9; ticks the client skipped and ViaVersion's idle packets are not
            // taken for stalls, bursts or slowed ticks; 1.19.4+ keep-alive answers held behind a frozen window are not
            // taken for PingSpoof. In the same order as for a 1.8 client below. Only flags (punish).
            if (session.protocol() != Protocols.UNKNOWN) {
                session.register(new LagScoreChecks(cfg, sink, session.context()));
            }
            CombatChecks checks = session.keepModernCombat(session.keep(new CombatChecks(cfg, sink)));
            session.context().addTickListener(checks); // releases held reports (CombatChecks.hold)
            if (session.protocol() == Protocols.UNKNOWN) {
                // No release's rules to follow: the version branches below would take it for 1.8.
                session.context().addAttackListener(checks);
                return;
            }
            // Right clicks: ReachC, and HitboxD, ReachD, MisplaceA on the hit point against the release's pick box.
            session.context().addInteractListener(checks);
            TimerChecks modernTimer = session.register(new TimerChecks(cfg, sink));
            session.register(new TickBaseChecks(cfg, sink));
            session.register(new BacktrackWaitChecks(cfg, sink));
            session.register(new BacktrackStepChecks(cfg, sink));
            session.register(new FlushChecks(cfg, sink));
            // Knockback, judged on the main thread like a 1.8 client's (WallService drains every VelocityChecks).
            session.register(new VelocityChecks(cfg, sink));
            session.register(new VelocityHitChecks(cfg, sink));
            // Held knockbacks by the answers around the S12, as for 1.8; KnockbackDelayD only over ticks the client's
            // motion proves it sent (every tick with the 1.21.2+ tick end).
            session.register(new KnockbackDelayChecks(cfg, sink));
            // PredictionA and VelocityD with the release's movement code (PlayerPhysics version branches, the blocks it
            // models: ModernBlocks; idle ticks the client skipped are tried), drained by WallService, and with them
            // JumpA, GroundSpoofA/B, SprintA-C and FastLadderA by the release's rules. Only flags (no NoFall debt).
            // The version is the login's here, so this server's ViaVersion translates: its block settings apply.
            // PhaseA-D with the release's lowest box, axis order, move threshold and shapes (no glitch guard), drained
            // first, so a move Phase fails is Phase's alert.
            PhaseChecks modernPhase = new PhaseChecks(cfg, sink);
            session.register(modernPhase);
            // Sword blocks as the release blocks through this server's ViaVersion: its shield in the off hand
            // (1.9-1.21.3, shield-blocking), or the sword itself (1.21.4+, ViaVersion 5.2.1+).
            int via = ViaSwordBlocking.features(plugin.getServer().getPluginManager().getPlugin("ViaVersion"));
            PredictionChecks modernPrediction = new PredictionChecks(cfg, sink, via);
            modernPrediction.setVia(viaBlocks);
            modernPrediction.setMoveOwner(modernPhase);
            session.register(modernPrediction);
            // SpeedA-C, FlyA/B and StepA/B with the release's cutoff, accelerations and move threshold; ticks the client
            // may have skipped are allowed for, and players or mobs it pushes itself from end a tick's judgement.
            // Drained by WallService like a 1.8 client's (BukkitMotionView: unpushed, plainFloorUnder).
            session.register(new SpeedChecks(cfg, sink));
            session.register(new FlyChecks(cfg, sink));
            // NoSlowA (and NoSlowB in PredictionChecks): an item use counts from the flag byte that proves it.
            session.register(new NoSlowChecks(cfg, sink, via));
            // KeepSprint: a hit whose first attack of the tick was surely charged must slow the sprint as for 1.8
            // (AttackCharge: ViaVersion's attack speed, resets, item changes); judged on the main thread like 1.8.
            session.register(new KeepSprintChecks(cfg, sink));
            // CriticalsA, B, D: the release's move threshold, the ticks it may skip (CriticalsChecks).
            session.register(new CriticalsChecks(cfg, sink));
            // WTapA, B, D, E by the release's sprint rules (WTapC is PredictionChecks'); BlockHitA: a hold is a silence of
            // every packet for a client that skips idle ticks; HitSelectA/B on exact ages; ShiftA on spans of one tick.
            session.register(new WTapChecks(cfg, sink));
            session.register(new BlockHitChecks(cfg, sink));
            session.register(new HitSelectChecks(cfg, sink));
            session.register(new ShiftChecks(cfg, sink));
            session.context().addAttackListener(checks);
            // KillAuraE and J: an item use counts from the packet that proves it (SureUse), like NoSlowA.
            session.register(new KillAuraChecks(cfg, sink, session.camera(), via));
            session.register(new LagChecks(cfg, sink));
            // WallA to WallE with the release's eye, look and pick border (AttackResult), its outlines of the blocks that
            // are not full cubes (RayShapes, by WallService's view) and its boxes of sneaking players. Only flags.
            session.register(new WallChecks(cfg, sink, session.camera()));
            EntityWallChecks modernWalls = session.register(new EntityWallChecks(cfg, sink, session.camera(),
                    obstacles.view(session)));
            // KillAuraK and L: the bait and the guard clone, shown only to this client and judged with its release's
            // eye heights, pick and sneaking boxes, over the ticks it may have skipped.
            session.register(new AuraBaitChecks(cfg, sink));
            session.register(new GuardCloneChecks(cfg, sink, modernWalls, obstacles.view(session)));
            // KnockbackDisplace: A and B where the release aims with the yaw the server knocks back with (up to 1.10),
            // C on every release's mouse; holds counted in the ticks they may span.
            session.register(new KnockbackDisplaceChecks(cfg, sink));
            session.registerAutoClicker(new AutoClickerChecks(cfg, sink));
            session.register(new PingSpoofChecks(cfg, sink));
            session.register(new KnockbackOrderChecks(cfg, sink));
            session.register(new AutoBlockChecks(cfg, sink, via));
            // The release's break speeds (BreakSpeed: its tool and hardness rules) and dig order; spans that may hold
            // skipped ticks are counted at their most.
            session.register(new FastBreakChecks(cfg, sink));
            session.register(new AutoToolChecks(cfg, sink));
            session.register(new FastPlaceChecks(cfg, sink));
            // Its click targets are drained by WallService against the world, as a 1.8 client's are.
            session.register(new ScaffoldChecks(cfg, sink));
            // The release's pick (BlockPick, pick border); InteractA drained by WallService.
            session.register(new InteractChecks(cfg, sink, obstacles.view(session)));
            session.register(new TowerChecks(cfg, sink));
            session.register(new NukerChecks(cfg, sink));
            session.register(new BadPacketsChecks(cfg, sink));
            session.register(new PacketOrderChecks(cfg, sink));
            session.register(new InventoryChecks(cfg, sink));
            session.register(new ChestStealerChecks(cfg, sink));
            session.registerAutoPot(new AutoPotChecks(cfg, sink));
            if (Protocols.announcesInventory(session.protocol())) {
                session.register(new RefillChecks(cfg, sink));
            } else {
                // 1.12+ open their own inventory without a packet: the last world action (RefillB) and the keys of
                // 1.21.2+ clients (RefillA, Via on this server) take the C16's place.
                session.register(new ModernRefillChecks(cfg, sink));
            }
            // Registered after TimerA, which marks the tick (as for 1.8).
            session.register(new FastEatChecks(cfg, sink, modernTimer));
            session.register(new FastBowChecks(cfg, sink, modernTimer));
            session.register(new RegenChecks(cfg, sink, modernTimer));
            // Reactions to a bite and the death screen's delay by time (idle and dead 1.9+ clients send no flying
            // packets), the riding jump by the keys ViaVersion repeats.
            session.register(new AutoFishChecks(cfg, sink));
            session.register(new HorseJumpChecks(cfg, sink));
            session.register(new AutoRespawnChecks(cfg, sink));
            // The release's fireball flight and pick (Fireballs.setVersion).
            session.register(new AntiFireballChecks(cfg, sink));
            if (Protocols.playerInputPacketId(session.protocol()) >= 0) {
                // 1.21.2+ keys (ViaInputTap, Via on this server; nothing to judge without them): JumpA (NoJumpDelay
                // from the jump key), InventoryWalkC (keys behind a screen) and SprintA (sprint without the forward
                // impulse out of water, drained by WallService, or hungry) as exact version branches.
                session.register(new JumpChecks(cfg, sink));
                session.register(new InventoryWalkChecks(cfg, sink));
                session.register(new SprintChecks(cfg, sink));
            }
            return;
        }
        // LagScoreA: the lag checks' failures together (fed in onViolation); costs nothing until one fails.
        session.register(new LagScoreChecks(cfg, sink, session.context()));
        session.register(new CombatChecks(cfg, sink));
        // Server-side hit validation: the verdict HitHold waits for at the end of the attack's tick.
        session.register(new HitValidator(cfg));
        // Long-term combat profile (staff information for /ac profile, never a check).
        session.register(new CombatProfile());
        // 1.9+ clients (through ViaVersion) do not send a flying packet every tick.
        TimerChecks timer = session.register(new TimerChecks(cfg, sink));
        // TickBase: a frame skipped a due tick (answers), then the skipped ticks were made up and a hit; O(1) per packet.
        session.register(new TickBaseChecks(cfg, sink));
        // BacktrackF: answer delays against the target's next move (smart Backtrack, any ping), and the answer after a
        // tick's entity moves against the one right before them; O(1) per packet.
        session.register(new BacktrackWaitChecks(cfg, sink));
        // BacktrackG: the fastest answer per second while fighting against the calm level, over several fights.
        session.register(new BacktrackStepChecks(cfg, sink));
        // FakeLagD: stalls whose burst ends with the player's only attack, against the player's own clicking.
        session.register(new FlushChecks(cfg, sink));
        session.register(new KillAuraChecks(cfg, sink, session.camera()));
        session.register(new AuraBaitChecks(cfg, sink));
        session.register(new InventoryChecks(cfg, sink));
        // The 1.8.9 position-send rule (1.9+: the release's, above).
        session.register(new CriticalsChecks(cfg, sink));
        session.register(new LagChecks(cfg, sink));
        session.context().addTickListener(session::trackTick);
        // Judged on the main thread by WallService, which may read blocks.
        session.register(new WallChecks(cfg, sink, session.camera()));
        // Judged at the attack; WallService tells it which players and entities the server knows more about.
        EntityWallChecks entityWalls = session.register(new EntityWallChecks(cfg, sink, session.camera(),
                obstacles.view(session)));
        // KillAuraL: GuardCloneService shows the clone; hits on it are judged with WallB's cover proof.
        session.register(new GuardCloneChecks(cfg, sink, entityWalls, obstacles.view(session)));
        // Judged on the main thread by WallService, which checks the blocks around the player.
        session.register(new VelocityChecks(cfg, sink));
        // Judged on the main thread by WallService, which checks the blocks around the player and the floor.
        session.register(new KeepSprintChecks(cfg, sink));
        // Judged on the main thread by WallService, which checks the blocks around the player and the floor.
        session.register(new NoSlowChecks(cfg, sink));
        // Judged on the main thread by WallService, which checks for liquids, flight, the floor and (SpeedB) blocks.
        session.register(new SpeedChecks(cfg, sink));
        session.register(new KnockbackDelayChecks(cfg, sink));
        session.register(new KnockbackDisplaceChecks(cfg, sink));
        session.registerAutoClicker(new AutoClickerChecks(cfg, sink));
        // The platform writes what each START and FINISH dug (InboundBridge, DigTargets).
        session.register(new FastBreakChecks(cfg, sink));
        // AutoToolA: slot change and fresh dig start in one tick, with the dug item from DigTargets; AutoToolB: slot
        // change and hit in one tick. O(1) per packet.
        session.register(new AutoToolChecks(cfg, sink));
        // The platform writes where each block click points (InboundBridge); O(1) per click and per tick.
        session.register(new FastPlaceChecks(cfg, sink));
        // Eye, look and reach of each block click, judged in the flying packet that ends its tick.
        session.register(new ScaffoldChecks(cfg, sink));
        // InteractB-D judged in the flying packet that ends the interaction's tick; InteractA on the main thread by
        // WallService, which may read blocks.
        session.register(new InteractChecks(cfg, sink, obstacles.view(session)));
        // Judged on the main thread by WallService, which checks the blocks around and under the player.
        session.register(new FlyChecks(cfg, sink));
        // Judged on the main thread by WallService, which reads the full cubes the client had settled on.
        PhaseChecks phase = new PhaseChecks(cfg, sink);
        session.register(phase);
        // Every tick predicted with the 1.8.9 movement code on the main thread by WallService, against the server's
        // blocks; the network thread only records the tick's facts.
        PredictionChecks prediction = new PredictionChecks(cfg, sink);
        // A move Phase fails (drained first by WallService) is Phase's alert; PredictionA buffers it quietly.
        prediction.setMoveOwner(phase);
        // NoFall: a fall with a GroundSpoofA failure owes the damage 1.8.9 deals for the real fall, at the predicted
        // landing (main thread, from WallService's drain). Given as fall distance, so the server deals it itself on the
        // next on-ground packet with every vanilla rule (Feather Falling, Jump Boost, slime, the FALL damage event).
        UUID owner = session.context().uuid();
        prediction.setFallDebt((damage, fallen, jumpBoost) -> {
            if (session.versionPending() || !session.fullChecks() || !punishments.mitigate(CheckType.GROUNDSPOOF_A)) {
                return; // a 1.9+ client the proxy named after the join: only flags
            }
            Player player = Bukkit.getPlayer(owner);
            if (player == null || !player.isOnline()) {
                return;
            }
            float distance = damage + 3.0F + jumpBoost;
            if (player.getFallDistance() < distance) {
                player.setFallDistance(distance);
            }
        });
        session.register(prediction);
        // Order of keep-alive answers against transactions; O(1) per keep-alive answer.
        session.register(new PingSpoofChecks(cfg, sink));
        // PingSpoofH: a knockback moved in a tick that arrived before the answer written ahead of it; O(8) per tick.
        session.register(new KnockbackOrderChecks(cfg, sink));
        // Order and age of the answers to our own transactions; O(1) per answer and per tick.
        session.register(new BadPacketsChecks(cfg, sink));
        // Reaction from a heard bite on the own hook to the reel-in; O(1) per event.
        session.register(new AutoFishChecks(cfg, sink));
        // Distinct blocks dug per tick; O(1) per dig packet.
        session.register(new NukerChecks(cfg, sink));
        // One crosshair pick per tick, arm swing with every dig; O(1) per packet.
        session.register(new PacketOrderChecks(cfg, sink));
        // Block/unblock order (C08 while blocking, C07 + C08 in one tick); O(1) per packet.
        session.register(new AutoBlockChecks(cfg, sink));
        // First click after a container opened, shift-click bursts; O(1) per packet.
        session.register(new ChestStealerChecks(cfg, sink));
        session.registerAutoPot(new AutoPotChecks(cfg, sink));
        session.register(new RefillChecks(cfg, sink));
        // FastEat/FastBow/Regen: TimerA's proven extra ticks during eating, drawing or healing (the 1.8 server counts
        // all three per flying packet). Registered after TimerA, which marks the tick; O(1) per tick.
        session.register(new FastEatChecks(cfg, sink, timer));
        session.register(new FastBowChecks(cfg, sink, timer));
        session.register(new RegenChecks(cfg, sink, timer));
        // Tower: ticks between blocks placed under the player, one level higher each; O(1) per packet.
        session.register(new TowerChecks(cfg, sink));
        // HorseJump: the riding jump power replayed from the C0C jump keys; O(1) per packet.
        session.register(new HorseJumpChecks(cfg, sink));
        session.register(new AntiFireballChecks(cfg, sink));
        // AutoRespawn: flying packets from the first death packet (S19/S06) to the respawn C16; O(1) per packet.
        session.register(new AutoRespawnChecks(cfg, sink));
        // Sprint resets after hits: delay and length in client ticks; O(1) per packet.
        session.register(new WTapChecks(cfg, sink));
        // Blocking through hits during an own-packet hold, then release and attack in the burst; O(1) per packet.
        session.register(new BlockHitChecks(cfg, sink));
        // Silence through the hurt-resistance span after landed hits, then a click right when it ends; O(branches)
        // per tick while a sample is open.
        session.register(new HitSelectChecks(cfg, sink));
        // Hits in the very tick the knockback is applied (x/z x0.6) against the player's own hit rate around it.
        session.register(new VelocityHitChecks(cfg, sink));
        // ShiftA: aim, accuracy, clicks and ping floor against the player's own earlier minutes (CUSUM);
        // O(1) per packet.
        session.register(new ShiftChecks(cfg, sink));
    }

    /** What {@link #attachModern} registers, for the server log. */
    static final String MODERN_CHECKS = "ReachA/B, HitboxA/B, BacktrackE, KillAuraA, B, D, F, G, I, M and N, AimA-I, K-N and P,"
            + " AutoClicker, PacketOrderA-C, TimerA-C, BadPacketsA, B and M, CrystalAuraA, AnchorAuraA, AutoTotemA"
            + " and InteractF";

    /**
     * A modern server ({@code docs/design/multi-server-version.md}): the checks whose rules and facts its bridges have so
     * far. They only flag ({@link #viaFlagOnly}).
     */
    private static void attachModern(Session session, Supplier<CheckConfig> cfg, ViolationSink sink) {
        // Every tick of a 1.21.2+ client is seen (CLIENT_TICK_END), and as long as the server's /tick makes it.
        session.register(new TimerChecks(cfg, sink));
        // A, B and M: pings and teleports answered as every vanilla client answers them.
        session.keep(new BadPacketsChecks(cfg, sink)).addAnswerListeners(session.context());
        if (ModernOutboundBridge.tracksEntities(session.engine().protocol())
                && session.protocol() >= Protocols.V1_20_5 && !session.startedLate()) {
            // Reach and Hitbox with the release's geometry, the server's own reach attribute and every player's pose and
            // scale, on positions as exact as the server sends them. Clients before 1.20.5 (ViaBackwards) know neither
            // attribute: not judged yet, and neither are hits on mobs. A session that began after its player joined
            // (/reload) never saw the reach and scale the server had told the client: not until the next join.
            CombatChecks combat = session.keep(new CombatChecks(cfg, sink));
            session.context().addAttackListener(combat);
            session.context().addTickListener(combat); // releases held reports (CombatChecks.hold)
            // The 1.9+ branches of KillAura and Aim, on the server's own poses, scales, reach and rotations.
            session.register(new KillAuraChecks(cfg, sink, session.camera()));
        }
        // Clicks need no position: right clicks, digs and drops that swing are told apart by their packets.
        session.registerAutoClicker(new AutoClickerChecks(cfg, sink));
        // One crosshair pick per tick, the swing of every dig, the slot changes of a tick (D and E are 1.8's).
        session.register(new PacketOrderChecks(cfg, sink));
        // End crystals, respawn anchors and totems by a module's timing: never on 1.8.8, which has none of them.
        if (Protocols.newerThan18(session.protocol())) {
            session.register(new CrystalAuraChecks(cfg, sink));
        }
        if (Math.min(session.engine().protocol(), session.protocol()) >= Protocols.V1_11) {
            session.register(new AutoTotemChecks(cfg, sink));
        }
        if (Math.min(session.engine().protocol(), session.protocol()) >= Protocols.V1_16) {
            session.register(new AnchorAuraChecks(cfg, sink));
        }
        // Clicks on blocks by their exact point, hand and prediction number; O(1) per click.
        if (session.protocol() >= Protocols.V1_11) {
            session.register(new ClickPointChecks(cfg, sink));
        }
    }

    // ---- violations (network threads) ------------------------------------------------------------------------------

    @Override
    public void onViolation(Violation v) {
        onViolation(null, v);
    }

    private void onViolation(Session session, Violation v) {
        if (!plugin.isEnabled()) {
            return;
        }
        if (v.player == null) {
            // A session that never learned its player (#206): nothing below can attribute it. Reported once.
            if (!warnedNoPlayer) {
                warnedNoPlayer = true;
                plugin.getLogger().warning("Dropped a " + v.check.id() + " violation without a player UUID");
            }
            return;
        }
        // Behind a proxy the client's real version may still be on its way (ClientVersions): held until then.
        if (session != null && !session.admit(v)) {
            return;
        }
        judge(session, v);
    }

    /**
     * ViaVersion on the proxy: this session was attached as 1.8 and waits for the proxy to name its version
     * ({@link ClientVersions}). If it is 1.9+, the full set stays registered but admits only the checks that follow the
     * release by themselves ({@link LateVersion}, by {@link VersionHold}); these instances then judge Reach, Hitbox,
     * Misplace and BacktrackE with the release's pick, and KillAura and AutoClicker with their 1.9+ branches, as for a
     * client the server's own ViaVersion translates.
     * Network thread, before the first packet.
     */
    void attachLateVia(Session session) {
        AdaptiveStrictness adaptive = session.strictness();
        Supplier<CheckConfig> cfg = adaptive != null ? adaptive::config : this::config;
        CombatChecks via = session.keepModernCombat(new CombatChecks(cfg, v -> judgeHeld(session, v)));
        LateViaCombat route = new LateViaCombat(session::versionMisjudged, via);
        session.context().addAttackListener(route);
        session.context().addTickListener(route);
        session.context().addInteractListener(route);
        // KillAura and AutoClicker as for a client the server's ViaVersion translates (their 1.9+ branches), made
        // only once the client is named 1.9+.
        session.context().addListeners(new LateViaKillAura(session::versionMisjudged,
                () -> new KillAuraChecks(cfg, v -> judgeHeld(session, v), session.camera())));
        session.context().addTickListener(LateViaCombat.lazyTicks(session::versionMisjudged,
                () -> new AutoClickerChecks(cfg, v -> judgeHeld(session, v))));
        // Refill of a 1.12+ client, whose own inventory opens without a packet; idle for every other.
        session.register(new ModernRefillChecks(cfg, v -> onViolation(session, v)));
    }

    /** A violation held while the version was unknown, now judged (network thread). */
    void judgeHeld(Session session, Violation v) {
        if (plugin.isEnabled()) {
            judge(session, v);
        }
    }

    private void judge(Session session, Violation v) {
        // Rating first: the log, the history and the alert all show it. O(families), no blocking.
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
        int percent = rating.record(v.check, v.confirmed, trust / 100.0D, now, ratingHalfLifeNanos);
        AdaptiveStrictness adaptive = session == null ? null : session.strictness();
        if (adaptive != null) {
            if (v.check == CheckType.SHIFT_A && v.confirmed) {
                adaptive.shift(now);
            }
            adaptive.update(rating, now, ratingHalfLifeNanos);
        }
        int risen = rating.risenTier(percent);
        String note = severity.label + (timer ? String.format(Locale.ROOT, " %.2fx", speed) : "")
                + (link == null ? "" : ", net " + link.label) + ", flag " + trust + "% certain"
                + (test ? " (test check)" : "") + ", player " + percent + "%";
        writeLog(v, note);
        history.record(v, note, percent);
        ReplayService r = replays;
        if (session != null) {
            session.markFlag(now);
            session.recordFlag(v, now);
            if (r != null) {
                r.onViolation(session, v, percent, now);
            }
        }
        if (session != null) {
            punish(session, v);
            LagScoreChecks lagScore = session.check(LagScoreChecks.class);
            if (lagScore != null && LagScoreChecks.counts(v.check)) {
                lagScore.onViolation(v);
            }
        }
        failedCount.incrementAndGet(v.check.ordinal());
        if (v.confirmed) {
            confirmedCount.incrementAndGet(v.check.ordinal());
        }
        TelemetryService t = telemetry;
        if (t != null) {
            t.onViolation(session, v);
        }
        if (risen > 0 && ratingAlerts) {
            String reasons = rating.breakdown(now, ratingHalfLifeNanos);
            String text = ChatTheme.PREFIX + ChatColor.AQUA + v.playerName + ChatColor.WHITE + " is now rated "
                    + ratingColor(percent) + percent + "% " + ChatColor.WHITE + "(" + CheatRating.verdict(percent) + "): "
                    + reasons
                    + (link == null || link == LinkQuality.State.STABLE ? "" : ChatColor.YELLOW + " | net "
                    + link.label);
            broadcast(text);
            if (discord.wantsAlert(true, percent)) {
                discord.alert(text);
            }
        }
        if (!config.get(v.check).alerts) {
            return;
        }
        long[] last = lastAlert.computeIfAbsent(v.player, k -> new long[CheckType.values().length]);
        int i = v.check.ordinal();
        if (last[i] != 0L && now - last[i] < alertCooldownNanos) {
            return;
        }
        last[i] = now;
        StringBuilder m = new StringBuilder(160);
        m.append(ChatTheme.PREFIX).append(ChatColor.AQUA).append(v.playerName).append(ChatColor.WHITE)
                .append(" failed ").append(v.confirmed ? ChatColor.RED : ChatColor.GOLD).append(v.check.id())
                .append(ChatColor.WHITE).append(" x").append(v.count).append(v.confirmed ? ChatColor.RED + " !" : "")
                .append(test ? ChatColor.GRAY + " [test]" : "").append(' ')
                .append(severityColor(severity)).append(severity.label);
        if (timer) {
            m.append(String.format(Locale.ROOT, " %.2fx", speed));
        }
        if (severity == Severity.BORDER) {
            m.append(" (possible measurement error)");
        }
        m.append(ChatColor.GRAY).append(" (").append(ChatColor.WHITE).append(v.detail).append(ChatColor.GRAY)
                .append(") ").append(ChatColor.WHITE).append("ping ")
                .append(v.pingNanos < 0 ? "-" : Math.round(v.pingNanos / 1e6) + "ms");
        if (lat != null && lat.smoothedRttNanos() >= 0) {
            m.append(" \u00b1").append(Math.round(lat.jitterNanos() / 1e6));
        }
        long normal = session == null || !LAG_FAMILIES.contains(v.check.family()) ? -1L : session.normalPingMillis();
        if (normal >= 0) {
            m.append(" (normally ").append(normal).append("ms)");
        }
        if (link != null && link != LinkQuality.State.STABLE) {
            m.append(link == LinkQuality.State.LAGGING ? ChatColor.RED : ChatColor.YELLOW).append(' ')
                    .append(link.label);
            double spikes = lat.recentSpikes(now);
            if (spikes >= 0.5D) {
                m.append(String.format(Locale.ROOT, " (%.0f spikes)", spikes));
            }
        }
        // How likely this flag is real, then the player's combined rating.
        m.append(ChatColor.GRAY).append(" | ").append(ratingColor(trust)).append("flag ").append(trust)
                .append("% certain").append(ChatColor.WHITE).append(", player ").append(ratingColor(percent))
                .append(percent).append('%');
        String text = m.toString();
        broadcast(text);
        // ClientI is the summed client verdict, raised once per session: Discord gets it even with confirmed-only.
        if (discord.wantsAlert(v.confirmed || v.check == CheckType.CLIENT_I, percent)) {
            discord.alert(text);
        }
    }

    /** Any thread: the message goes to staff with alerts on and the console, on the main thread. */
    void broadcast(String message) {
        // Disabled (reload, shutdown): the scheduler refuses the task and the network thread would throw.
        if (!plugin.isEnabled()) {
            return;
        }
        Bukkit.getScheduler().runTask(plugin, MainTick.timed(Perf.Part.ALERTS, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(ALERT_PERMISSION) && !alertsMuted.contains(p.getUniqueId())) {
                    p.sendMessage(message);
                }
            }
            Bukkit.getConsoleSender().sendMessage(message);
        }));
    }

    private CheatRating rating(UUID player) {
        CheatRating r = ratings.get(player);
        return r != null ? r : ratings.computeIfAbsent(player, k -> new CheatRating());
    }

    /** The player's cheat rating, or null if they have not flagged lately. */
    public CheatRating cheatRating(UUID player) {
        return ratings.get(player);
    }

    public long ratingHalfLifeNanos() {
        return ratingHalfLifeNanos;
    }

    static ChatColor severityColor(Severity s) {
        switch (s) {
            case HIGH:
                return ChatColor.RED;
            case MEDIUM:
                return ChatColor.GOLD;
            case LOW:
                return ChatColor.YELLOW;
            default:
                return ChatColor.GRAY;
        }
    }

    static ChatColor ratingColor(int percent) {
        return percent >= 80 ? ChatColor.DARK_RED : percent >= 50 ? ChatColor.RED : percent >= 20 ? ChatColor.GOLD
                : ChatColor.GREEN;
    }

    /**
     * Any thread, for every failed check: a failed movement check stops the safe position from moving on; a confirmed
     * one requests a setback ({@link Punishments.Kind#SETBACK}), a confirmed combat check drops the player's attacks
     * for {@code mitigation.cancel-hits-ms} ({@link Punishments.Kind#HITS}). With auto-ban on, the flag goes to the
     * player's {@link BanTracker} (simple: ban-vl per check; advanced: weighted, decaying, combined score), which
     * decides the ban. O(1) without auto-ban, O(checks) with it; no allocation until a ban (and one tracker per player).
     */
    private void punish(Session session, Violation v) {
        if (viaFlagOnly(session, v.check)) {
            return;
        }
        Punishments.Kind kind = Punishments.kind(v.check);
        long now = System.nanoTime();
        if (kind == Punishments.Kind.SETBACK) {
            session.markMoveFail(now);
        }
        Punishments p = punishments;
        // Blink: every failure (each one already passed BlinkB's proof or BlinkC/D's repeated length) sends the player
        // back to where the held stall began, so the blink gains nothing, unless the owner gave the check a
        // setback-vl of its own (then from that confirmed violation). The usual setback would only reach the last
        // safe position, which the burst of held ticks has already moved on to.
        // BlinkG (Blink In) holds the server's packets, not the player's movement: nothing to set back; its confirmed
        // violations cancel hits instead.
        boolean blink = blinkSetback && v.check.family().equals("Blink") && v.check != CheckType.BLINK_G;
        boolean blinkBack = blink && p.blinkSetsBack(v.check, v.confirmed, session.confirmed(v.check));
        if (blinkBack) {
            session.requestBlinkSetback();
        }
        // PredictionA is exact (a legit tick lands within 1E-5; unsure ticks are not judged), so with
        // setback-first-fail every failure sets back, before the cheat gains a second tick, unless the owner gave it
        // a setback-vl of its own. Otherwise from the check's setback-vl-th confirmed violation this session (1 =
        // every one; this one is counted below). A Blink check below its setback-vl sets back neither way.
        if (kind == Punishments.Kind.SETBACK && setback && !blink
                && p.setsBack(v.check, v.confirmed, session.confirmed(v.check), setbackFirstFail)) {
            session.requestSetback(SetbackRules.judgesPlace(v.check));
        }
        if (v.confirmed) {
            if (p.mitigate(v.check) && kind == Punishments.Kind.HITS && cancelHits) {
                session.cancelHitsUntil(now + cancelHitsNanos);
            }
            session.addConfirmed(v.check);
        }
        if (!autoBan) {
            return;
        }
        BanRules rules = banRules;
        if (!v.confirmed && !(rules.mode == BanRules.Mode.SIMPLE ? rules.countFlags : rules.flagFactor > 0.0D)) {
            return;
        }
        BanTracker tracker = banTrackers.get(v.player);
        if (tracker == null) {
            tracker = banTrackers.computeIfAbsent(v.player, k -> new BanTracker());
        }
        BanTracker.Verdict verdict = tracker.record(v.check, v.confirmed, now, rules);
        if (verdict != null) {
            bans.ban(v, verdict, tracker.bans());
        }
    }

    /** Families that judge 1.9+ clients through version branches ({@link #viaFlagOnly(Session, CheckType)}); Reach and Hitbox are not new. */
    private static final Set<String> VIA_FLAG_ONLY = new java.util.HashSet<>(java.util.Arrays.asList(
            "Timer", "Velocity", "Prediction", "Wall",
            "Backtrack", "FakeLag", "Blink", "TickBase", "PingSpoof", "KnockbackDelay", "LagScore", "KnockbackDisplace",
            "GroundSpoof", "Jump", "Sprint", "FastLadder", "Phase", "Speed", "Fly", "Step", "NoSlow",
            "KillAura", "Aim", "AutoClicker", "AutoBlock", "KeepSprint", "Criticals",
            "WTap", "BlockHit", "HitSelect", "Shift",
            "Scaffold", "Tower", "FastPlace", "FastBreak", "AutoTool", "Interact", "Nuker",
            "BadPackets", "PacketOrder",
            "AutoFish", "HorseJump", "AutoRespawn", "AntiFireball",
            "InventoryWalk", "ChestStealer", "Refill", "AutoPot", "FastEat", "FastBow", "Regen",
            "CrystalAura", "AnchorAura", "AutoTotem"));

    /**
     * The families in {@link #VIA_FLAG_ONLY} on a 1.9+ client (ViaVersion, on this server or the proxy) only alert and
     * log: their version branches are new (CLAUDE.md: a new check is flag/log only), so no setback, hit cancel or ban
     * comes from them. Neither from any check on a modern server.
     */
    static boolean viaFlagOnly(Session session, CheckType check) {
        if (!session.engine().fullPlatform()) {
            return true;
        }
        if (!Protocols.newerThan18(session.protocol())) {
            return false;
        }
        // BacktrackE is judged with the hits (CombatChecks), like Reach and Hitbox.
        return check != CheckType.BACKTRACK_E && viaFlagOnly(check.family());
    }

    /** Whether {@code family} judges 1.9+ clients through version branches, only as flags. */
    public static boolean viaFlagOnly(String family) {
        return VIA_FLAG_ONLY.contains(family);
    }

    /** Main thread: to everyone with alert permission (also with alerts muted) and the console. */
    void staff(String message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission(ALERT_PERMISSION)) {
                p.sendMessage(message);
            }
        }
        Bukkit.getConsoleSender().sendMessage(message);
    }

    // ---- ban waves (main thread) -------------------------------------------------------------------------------------

    /** Loads the saved ban-wave queue and starts the wave clock and the Discord thread. */
    void startServices() {
        bans.start();
        discord.start();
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
        plugin.getConfig().set("punishment.ban-wave.enabled", value);
        save();
        bans.setEnabled(value);
        plugin.getLogger().info(actor + " set ban-wave " + (value ? "on" : "off"));
    }

    /** See {@link BanService#save}. */
    void saveBanWave() {
        bans.save();
    }

    /**
     * The violations.log writer thread (one thread: tasks run in order), for state saves. Never dropped for a flood of
     * lines ({@link #STATE_SLOTS}); false only once the writer has stopped, and the task is then not run.
     */
    boolean runOnWriter(Runnable task) {
        try {
            logWriter.execute(task);
            return true;
        } catch (RejectedExecutionException e) {
            return false;
        }
    }

    DiscordWebhook discord() {
        return discord;
    }

    public void setDiscordEnabled(boolean value, String actor) {
        plugin.getConfig().set("discord.enabled", value);
        save();
        discord.configure(DiscordWebhook.Settings.read(plugin.getConfig()));
        plugin.getLogger().info(actor + " set discord " + (value ? "on" : "off"));
    }

    /** Whether Discord is on and has a usable https webhook URL. */
    public boolean discordActive() {
        return discord.active();
    }

    public boolean discordEnabled() {
        return discord.settings().enabled;
    }

    public boolean discordHasUrl() {
        return discord.settings().usable() || !discord.settings().url.isEmpty();
    }

    /** Any thread: the line is formatted and written on the writer thread, never on a network thread. */
    private void writeLog(Violation v, String note) {
        writeLine(System.currentTimeMillis(), v, note);
    }

    private static String format(Violation v) {
        return v.playerName + " " + v.player + " " + v.check.id() + " count=" + v.count + " confirmed=" + v.confirmed
                + String.format(Locale.ROOT, " buffer=%.2f magnitude=%.4f ping=%s ", v.buffer, v.magnitude,
                v.pingNanos < 0 ? "-" : String.format(Locale.ROOT, "%.1fms", v.pingNanos / 1e6)) + v.detail;
    }

    /**
     * Queues one line ({@code v} formatted with {@code text} as a note, or {@code text}). The file is flushed once the queue is empty, not per
     * line, so a burst of violations costs one write. A full queue drops lines and says how many in the next line.
     */
    void writeLine(long millis, Violation v, String text) {
        if (logWriter.getQueue().remainingCapacity() <= STATE_SLOTS) {
            droppedLines.incrementAndGet();
            return;
        }
        try {
            queueLine(millis, v, text);
        } catch (RejectedExecutionException e) {
            droppedLines.incrementAndGet();
        }
    }

    private void queueLine(long millis, Violation v, String text) {
        logWriter.execute(() -> {
            try {
                if (log == null) {
                    File file = new File(plugin.getDataFolder(), "violations.log");
                    log = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true),
                            StandardCharsets.UTF_8), 1 << 14);
                }
                String time = logTime.format(new Date(millis));
                long dropped = droppedLines.getAndSet(0L);
                if (dropped > 0) {
                    log.write(time + " " + dropped + " lines dropped (log queue full)");
                    log.newLine();
                }
                log.write(time);
                log.write(' ');
                log.write(v != null ? (text == null ? format(v) : format(v) + " [" + text + "]") : text);
                log.newLine();
                if (logWriter.getQueue().isEmpty()) {
                    log.flush();
                }
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot write violations.log: " + e);
            }
        });
    }

    /** Network thread: the player left; drops their alert cooldowns. */
    void forget(UUID player) {
        if (player != null) {
            lastAlert.remove(player);
        }
        // Bounded: trackers of players who stopped flagging are dropped as anyone leaves (O(recently flagged)).
        long now = System.nanoTime();
        BanRules rules = banRules;
        banTrackers.entrySet().removeIf(e -> e.getValue().idle(now, rules));
        long halfLife = ratingHalfLifeNanos;
        ratings.entrySet().removeIf(e -> e.getValue().negligible(now, halfLife));
    }

    void close() {
        alts.close();
        bans.stopClock();
        discord.stop();
        // Every queued line runs first; past 2 s the rest is dropped. The log is closed only by a stopped writer.
        logWriter.shutdown();
        boolean stopped = false;
        try {
            stopped = logWriter.awaitTermination(2, TimeUnit.SECONDS);
            if (!stopped) {
                logWriter.shutdownNow();
                stopped = logWriter.awaitTermination(1, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        // The ban queue is written once more here (also when a save was pending or not queued).
        bans.write();
        if (!stopped) {
            plugin.getLogger().warning("violations.log writer still busy at shutdown; the file is left to it");
            return;
        }
        try {
            if (log != null) {
                log.close();
            }
        } catch (IOException ignored) {
            // Shutting down.
        }
    }
}
