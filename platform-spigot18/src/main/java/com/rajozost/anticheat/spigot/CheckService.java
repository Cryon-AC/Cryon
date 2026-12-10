package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.PlayerContext;
import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.ClaudeConfig;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.HitValidator;
import com.rajozost.anticheat.core.check.SteadyTickGate;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.killaura.AuraBaitChecks;
import com.rajozost.anticheat.core.check.killaura.GuardCloneChecks;
import com.rajozost.anticheat.core.check.killaura.KillAuraChecks;
import com.rajozost.anticheat.core.check.autoclicker.AutoClickerChecks;
import com.rajozost.anticheat.core.check.criticals.CriticalsChecks;
import com.rajozost.anticheat.core.check.inventory.InventoryChecks;
import com.rajozost.anticheat.core.check.lag.LagChecks;
import com.rajozost.anticheat.core.check.combatscore.CombatScoreChecks;
import com.rajozost.anticheat.core.check.lagscore.LagScoreChecks;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
import com.rajozost.anticheat.core.check.keepsprint.KeepSprintChecks;
import com.rajozost.anticheat.core.check.noslow.NoSlowChecks;
import com.rajozost.anticheat.core.check.speed.SpeedChecks;
import com.rajozost.anticheat.core.check.knockbackdelay.KnockbackDelayChecks;
import com.rajozost.anticheat.core.check.knockbackdisplace.KnockbackDisplaceChecks;
import com.rajozost.anticheat.core.check.fastbreak.FastBreakChecks;
import com.rajozost.anticheat.core.check.autofish.AutoFishChecks;
import com.rajozost.anticheat.core.check.cheststealer.ChestStealerChecks;
import com.rajozost.anticheat.core.check.autopot.AutoPotChecks;
import com.rajozost.anticheat.core.profile.CombatProfile;
import com.rajozost.anticheat.core.check.refill.RefillChecks;
import com.rajozost.anticheat.core.check.nuker.NukerChecks;
import com.rajozost.anticheat.core.check.packetorder.PacketOrderChecks;
import com.rajozost.anticheat.core.check.autoblock.AutoBlockChecks;
import com.rajozost.anticheat.core.check.fastbow.FastBowChecks;
import com.rajozost.anticheat.core.check.fasteat.FastEatChecks;
import com.rajozost.anticheat.core.check.horsejump.HorseJumpChecks;
import com.rajozost.anticheat.core.check.autorespawn.AutoRespawnChecks;
import com.rajozost.anticheat.core.check.regen.RegenChecks;
import com.rajozost.anticheat.core.check.tower.TowerChecks;
import com.rajozost.anticheat.core.check.tickbase.TickBaseChecks;
import com.rajozost.anticheat.core.check.crasher.CrasherChecks;
import com.rajozost.anticheat.core.check.wtap.WTapChecks;
import com.rajozost.anticheat.core.check.blockhit.BlockHitChecks;
import com.rajozost.anticheat.core.check.hitselect.HitSelectChecks;
import com.rajozost.anticheat.core.check.badpackets.BadPacketsChecks;
import com.rajozost.anticheat.core.check.fly.FlyChecks;
import com.rajozost.anticheat.core.check.phase.PhaseChecks;
import com.rajozost.anticheat.core.check.prediction.PredictionChecks;
import com.rajozost.anticheat.core.check.fastplace.FastPlaceChecks;
import com.rajozost.anticheat.core.check.pingspoof.PingSpoofChecks;
import com.rajozost.anticheat.core.check.scaffold.ScaffoldChecks;
import com.rajozost.anticheat.core.check.interact.InteractChecks;
import com.rajozost.anticheat.core.check.client.ClientChecks;
import com.rajozost.anticheat.core.check.client.ClientRules;
import com.rajozost.anticheat.core.check.velocity.VelocityChecks;
import com.rajozost.anticheat.core.check.velocity.VelocityHitChecks;
import com.rajozost.anticheat.core.check.wall.EntityWallChecks;
import com.rajozost.anticheat.core.check.wall.WallChecks;
import com.rajozost.anticheat.core.punish.BanRules;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.notify.DiscordPayload;
import com.rajozost.anticheat.core.punish.Escalation;
import com.rajozost.anticheat.core.latency.LatencyTracker;
import com.rajozost.anticheat.core.rating.CheatRating;
import com.rajozost.anticheat.core.rating.CheckProfile;
import com.rajozost.anticheat.core.rating.LinkQuality;
import com.rajozost.anticheat.core.rating.Severity;
import com.rajozost.anticheat.core.shield.Pseudonyms;
import com.rajozost.anticheat.core.shield.ShieldOption;
import com.rajozost.anticheat.core.shield.ShieldSettings;
import org.bukkit.BanList;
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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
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

    static final String ALERT_PERMISSION = "anticheat.alerts";
    /**
     * Default for {@code punishment.ban-command}; {@code {player}}, {@code {check}}, {@code {vl}} and
     * {@code {detail}} (the evidence of the violation that reached the VL, e.g. the reach distance) are replaced.
     */
    public static final String DEFAULT_BAN_COMMAND = "ban {player} [AntiCheat] Unfair advantage ({check})";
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
    static final String BYPASS_PERMISSION = "anticheat.bypass";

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
    private volatile boolean timerDrop = true;
    private volatile boolean velocityProbe;
    private volatile long velocityProbeIntervalSeconds = 60L;
    private volatile double velocityProbeVertical = 0.15D;
    private volatile ClientRules clientRules = ClientRules.DEFAULTS;
    private volatile ReplaySettings replaySettings = ReplaySettings.DEFAULTS;
    /** Auto-replay, set by the plugin; null until then (and in tests). */
    private volatile ReplayService replays;
    private volatile boolean blinkSetback = true;
    private volatile Punishments punishments = Punishments.defaults();
    private volatile boolean swordBlockFix = true;
    private volatile String banCommand = DEFAULT_BAN_COMMAND;
    private volatile long banMinutes = DEFAULT_BAN_MINUTES;
    private volatile BanRules banRules = BanRules.DEFAULT;
    /** {@code punishment.escalation}: minutes of the 1st, 2nd, ... auto-ban; empty = always {@link #banMinutes}. */
    private volatile long[] escalation = new long[0];
    /** Auto-ban counters and score per player, kept across rejoins until idle ({@link BanRules#memoryMinutes}). */
    private final ConcurrentHashMap<UUID, BanTracker> banTrackers = new ConcurrentHashMap<>();
    /** {@code punishment.ban-wave}: verdicts are queued and executed together at the next wave. */
    private final BanWave banWave = new BanWave();
    private volatile boolean banWaveEnabled;
    private final java.util.concurrent.atomic.AtomicBoolean banWaveSavePending =
            new java.util.concurrent.atomic.AtomicBoolean();
    private org.bukkit.scheduler.BukkitTask banWaveTask;
    private final DiscordWebhook discord;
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
    private volatile long ratingHalfLifeNanos = (long) (DEFAULT_RATING_HALF_LIFE_MINUTES * 60e9);
    private volatile boolean ratingAlerts = true;
    /** violations.log lines waiting for the writer thread; beyond this a flood is dropped (counted), never queued. */
    static final int LOG_QUEUE_MAX = 4096;
    private final AtomicLong droppedLines = new AtomicLong();
    private final ThreadPoolExecutor logWriter = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(LOG_QUEUE_MAX), r -> {
        Thread t = new Thread(r, "AntiCheat189-violation-log");
        t.setDaemon(true);
        return t;
    }, (r, executor) -> droppedLines.incrementAndGet());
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
        this.pseudonymKey = loadPseudonymKey(new File(plugin.getDataFolder(), "pseudonym.key"));
    }

    /**
     * Anti-ESP's secret for pseudonyms: 32 random bytes, created once and kept, so every viewer sees each player under
     * the same pseudonym after restarts (friend lists keep working). Deleting the file gives everyone new names.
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
            plugin.getLogger().warning("Anti-ESP: " + file + " unusable (" + e + "); pseudonyms change at restart.");
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            return key;
        }
    }

    // ---- configuration (main thread) ------------------------------------------------------------------------------

    /**
     * Defaults changed after release ({check, key, old default} for threshold/decay/margin, {check, key, old default,
     * new default} for any key). saveDefaultConfig never overwrites an existing config.yml, so a file still holding the
     * old default gets the new one.
     */
    /** Set in config.yml once the one-time switch-off of KnockbackDisplace has run. */
    static final String DISPLACE_OFF_MIGRATION = "migrations.knockback-displace-off";

    /** Set in config.yml once PredictionA's mitigate (setback) has been switched on (it was off until 2026-12-04). */
    static final String PREDICTION_SETBACK_MIGRATION = "migrations.prediction-a-setback";

    /** Set in config.yml once guard-clone.max-clones 5 (the first default) has become 16. */
    static final String CLONE_CAP_MIGRATION = "migrations.guard-clone-max-clones";

    private static final String KICK_MESSAGE_PATH = "client-version.kick-message";

    private static final Object[][] RETIRED_DEFAULTS = {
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
            {CheckType.KNOCKBACK_DISPLACE_A, "alerts", true, false},
            {CheckType.KNOCKBACK_DISPLACE_A, "mitigate", true, false},
            {CheckType.KNOCKBACK_DISPLACE_A, "ban-vl", 20, 0},
            {CheckType.KNOCKBACK_DISPLACE_B, "alerts", true, false},
            {CheckType.KNOCKBACK_DISPLACE_B, "mitigate", true, false},
            {CheckType.KNOCKBACK_DISPLACE_B, "ban-vl", 20, 0},
            // BlinkA flagged legit players on lossy connections (uplink TCP retransmission looks the same): log only.
            {CheckType.BLINK_A, "alerts", true, false},
            {CheckType.BLINK_A, "mitigate", true, false},
            {CheckType.BLINK_A, "ban-vl", 20, 0},
            // config.yml shipped 0.25 for these while the code default was 0.05 (found by RegistrationConsistencyTest).
            {CheckType.BADPACKETS_M, "decay", 0.25D},
            {CheckType.BADPACKETS_N, "decay", 0.25D},
            {CheckType.BADPACKETS_O, "decay", 0.25D},
    };

    /**
     * Log only (violations.log and /ac lookup): no alert, no mitigation, no ban. A legit hitflick (snapping onto the
     * target and clicking in one tick) sends the same yaw pattern as Knockback Displace. Step (no setback, no ban,
     * alerts from config.yml): new and not live-tested, and pistons can lift a player.
     */
    private static final Set<CheckType> LOG_ONLY = EnumSet.of(CheckType.KNOCKBACK_DISPLACE_A,
            CheckType.KNOCKBACK_DISPLACE_B, CheckType.BLINK_A, CheckType.STEP_A, CheckType.STEP_B);

    /**
     * No ban by default (alerts and violations.log only) until legit traces have measured them: FastPlaceA judges click
     * timing, which a very steady human clicker could match; Scaffold has not been measured on any trace yet; BlinkD
     * is new and judges short stalls, where lossy connections live (not live-tested yet); BlinkE, BlinkF and BlinkG are new (not
     * live-tested yet; BlinkG has no trace at all, its proof is the kernel's TCP table); FakeLagC is new (not
     * live-tested yet); KnockbackDisplaceC is new (not live-tested yet); KillAuraE and BadPacketsC/D/E are new and
     * exact, but no cheat trace has them yet and they are not live-tested; Phase is new (traces carry no
     * blocks, so only live play can measure it; setback stays on); AutoFishA has no fishing trace yet; AutoFishB (the bait) is new and off by default; BadPacketsF,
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
     * legit jump-reset trace yet); VelocityF is new (simulated closet anti-knockback only, not live-tested); VelocityG is new (simulated attack-reduce only, no cheat trace yet); FastBowB is new and exact (no silent bow aimbot trace yet); WTapB is new and exact (no NoStop trace yet); HitSelectA/B are new (no HitSelect trace yet); PacketOrderA/B are new and exact (no cheat trace yet); AutoBlockA/B are new and exact (no cheat trace yet); BacktrackE is new (simulated Backtrack only, a bad downlink in fights fails it too; its hits are refused either way); LagScoreA is new (adds up the lag checks; no cheat trace stays below all of them yet); CombatScoreA is new (adds up combat measurements below their limits; no closet-cheat trace yet).
     */
    /** Families whose alerts also show the player's usual ping from earlier sessions. */
    private static final Set<String> LAG_FAMILIES = new java.util.HashSet<>(java.util.Arrays.asList("Backtrack",
            "FakeLag", "Blink", "PingSpoof", "KnockbackDelay", "LagScore"));

    private static final Set<CheckType> NO_BAN = EnumSet.of(CheckType.FASTPLACE_A, CheckType.FASTPLACE_C, CheckType.SCAFFOLD_A,
            CheckType.SCAFFOLD_B, CheckType.SCAFFOLD_C, CheckType.SCAFFOLD_D, CheckType.SCAFFOLD_E, CheckType.BACKTRACK_E, CheckType.LAGSCORE_A, CheckType.COMBATSCORE_A, CheckType.BLINK_D, CheckType.BLINK_E, CheckType.BLINK_F, CheckType.BLINK_G, CheckType.FAKELAG_C,
            CheckType.KNOCKBACK_DISPLACE_C, CheckType.KILLAURA_E, CheckType.KILLAURA_F, CheckType.BADPACKETS_C, CheckType.BADPACKETS_D,
            CheckType.BADPACKETS_E, CheckType.PHASE_A, CheckType.PHASE_B, CheckType.AUTOFISH_A, CheckType.AUTOFISH_B, CheckType.BADPACKETS_F,
            CheckType.SPEED_C, CheckType.WTAP_A, CheckType.BLOCKHIT_A, CheckType.HITSELECT_A, CheckType.HITSELECT_B, CheckType.PREDICTION_A,
            CheckType.BADPACKETS_G, CheckType.BADPACKETS_H, CheckType.JUMP_A, CheckType.SPRINT_A, CheckType.SPRINT_B, CheckType.KILLAURA_H, CheckType.KILLAURA_I, CheckType.KILLAURA_J, CheckType.KILLAURA_M, CheckType.GROUNDSPOOF_A, CheckType.GROUNDSPOOF_B, CheckType.CRITICALS_E, CheckType.INVENTORY_WALK_B, CheckType.PINGSPOOF_C, CheckType.PINGSPOOF_D, CheckType.PINGSPOOF_E, CheckType.PINGSPOOF_F, CheckType.PINGSPOOF_G, CheckType.KILLAURA_K, CheckType.KILLAURA_L, CheckType.VELOCITY_E,
            CheckType.INTERACT_A, CheckType.INTERACT_B, CheckType.INTERACT_C, CheckType.INTERACT_D,
            CheckType.CLIENT_A, CheckType.CLIENT_B, CheckType.CLIENT_C, CheckType.CLIENT_D, CheckType.CLIENT_E, CheckType.CLIENT_F,
            CheckType.CLIENT_G, CheckType.CLIENT_H, CheckType.CLIENT_I,
            CheckType.NUKER_A, CheckType.CHESTSTEALER_A, CheckType.CHESTSTEALER_B,
            CheckType.AUTOPOT_A, CheckType.AUTOPOT_B, CheckType.REFILL_A, CheckType.REFILL_B,
            CheckType.FASTEAT_A, CheckType.FASTBOW_A, CheckType.FASTBOW_B, CheckType.REGEN_A, CheckType.TOWER_A, CheckType.TICKBASE_A,
            CheckType.VELOCITY_D, CheckType.VELOCITY_F, CheckType.VELOCITY_G, CheckType.KILLAURA_G, CheckType.AIM_A, CheckType.AIM_B, CheckType.AIM_C, CheckType.AIM_D,
            CheckType.AIM_E, CheckType.AIM_F, CheckType.AIM_G, CheckType.AIM_H, CheckType.AIM_I, CheckType.AIM_J, CheckType.TIMER_C, CheckType.KILLAURA_N, CheckType.BADPACKETS_I, CheckType.BADPACKETS_J, CheckType.BADPACKETS_K, CheckType.BADPACKETS_L, CheckType.BADPACKETS_M, CheckType.BADPACKETS_N, CheckType.BADPACKETS_O, CheckType.BADPACKETS_P, CheckType.BADPACKETS_Q, CheckType.BADPACKETS_R, CheckType.BADPACKETS_S, CheckType.BADPACKETS_T, CheckType.BADPACKETS_U, CheckType.BADPACKETS_V, CheckType.WTAP_B, CheckType.HORSEJUMP_A, CheckType.AUTORESPAWN_A, CheckType.CRASHER_A, CheckType.CRASHER_B,
            CheckType.CRASHER_C, CheckType.CRASHER_D, CheckType.PACKETORDER_A, CheckType.PACKETORDER_B, CheckType.AUTOBLOCK_A, CheckType.AUTOBLOCK_B);

    void load() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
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
        for (Object[] retired : RETIRED_DEFAULTS) {
            CheckType type = (CheckType) retired[0];
            String key = (String) retired[1];
            String path = "checks." + type.id() + "." + key;
            Object old = retired[2];
            boolean stale = file.isSet(path) && (old instanceof Boolean ? file.getBoolean(path) == (Boolean) old
                    : old instanceof Integer ? file.getInt(path) == (Integer) old : file.getDouble(path) == (Double) old);
            if (stale) {
                CheckSettings d = CheckConfig.defaultSettings(type);
                Object now = retired.length > 3 ? retired[3]
                        : key.equals("threshold") ? d.threshold : key.equals("decay") ? d.decay : d.margin;
                file.set(path, now);
                migrated = true;
                plugin.getLogger().info("config.yml: " + path + " was the old default " + retired[2] + ", now " + now);
            }
        }
        // The kick message was Danish until the English release; the old default becomes the new one.
        if ("&cDenne server kr\u00e6ver Minecraft 1.8.9.".equals(file.getString(KICK_MESSAGE_PATH))) {
            file.set(KICK_MESSAGE_PATH, VersionGate.DEFAULT_MESSAGE);
            migrated = true;
            plugin.getLogger().info("config.yml: " + KICK_MESSAGE_PATH + " was the old Danish default, now English");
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
            boolean logOnly = LOG_ONLY.contains(type);
            boolean noBan = logOnly || NO_BAN.contains(type);
            nextPunishments = nextPunishments.withMitigate(type, file.getBoolean(path + "mitigate", !logOnly));
            nextRules = nextRules
                    .withBanVl(type, file.getInt(path + "ban-vl", noBan ? 0 : BanRules.defaultBanVl(type)))
                    .withWeight(type, file.getDouble(path + "ban-weight", noBan ? 0.0D : BanRules.defaultWeight(type)));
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
        blinkSetback = file.getBoolean("mitigation.blink-setback", true);
        cpsCap = file.getBoolean("mitigation.cps-cap", false);
        cpsCapLimit = clampCps(file.getInt("mitigation.cps-cap-limit", DEFAULT_CPS_CAP));
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, file.getLong("alerts.cooldown-ms", 0L)));
        ratingHalfLifeNanos = (long) (Math.max(0.5D, file.getDouble("rating.half-life-minutes",
                DEFAULT_RATING_HALF_LIFE_MINUTES)) * 60e9);
        ratingAlerts = file.getBoolean("rating.alerts", true);
        autoBan = file.getBoolean("punishment.auto-ban", false);
        cancelImpossibleHits = file.getBoolean("mitigation.cancel-impossible-hits", false);
        validateHits = file.getBoolean("mitigation.validate-hits", true);
        cancelLaggedHits = file.getBoolean("mitigation.cancel-lagged-hits", false);
        swordBlockFix = file.getBoolean("mitigation.sword-block-fix", true);
        String command = file.getString("punishment.ban-command", DEFAULT_BAN_COMMAND);
        banCommand = command == null || command.trim().isEmpty() ? DEFAULT_BAN_COMMAND : command.trim();
        banMinutes = Math.max(0L, file.getLong("punishment.ban-minutes", DEFAULT_BAN_MINUTES));
        banWaveEnabled = file.getBoolean("punishment.ban-wave.enabled", false);
        banWave.configure(file.getLong("punishment.ban-wave.interval-minutes", BanWave.DEFAULT_INTERVAL_MINUTES),
                file.getLong("punishment.ban-wave.random-minutes", BanWave.DEFAULT_JITTER_MINUTES),
                file.getLong("punishment.ban-wave.min-queue-minutes", BanWave.DEFAULT_MIN_QUEUE_MINUTES),
                System.currentTimeMillis(), java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        discord.configure(DiscordWebhook.Settings.read(file));
        ShieldSettings nextShield = ShieldSettings.defaults();
        for (ShieldOption option : ShieldOption.values()) {
            nextShield = nextShield.with(option, file.getBoolean("anti-esp." + option.key(), option.defaultValue()));
        }
        shield = nextShield;
        history.configure(file.getBoolean("history.enabled", true), file.getInt("history.retention-days", 30));
        alts.configure(file.getBoolean("alts.enabled", true),
                file.getInt("alts.alert-score", AltService.DEFAULT_ALERT_SCORE),
                file.getInt("alts.strong-score", AltService.DEFAULT_STRONG_SCORE),
                file.getInt("alts.retention-days", AltService.DEFAULT_RETENTION_DAYS),
                file.getInt("alts.banned-retention-days", AltService.DEFAULT_BANNED_RETENTION_DAYS),
                file.getBoolean("alts.discord", true));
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
        String path = "checks." + type.id() + ".";
        FileConfiguration file = plugin.getConfig();
        file.set(path + "enabled", value.enabled);
        file.set(path + "alerts", value.alerts);
        file.set(path + "threshold", value.threshold);
        file.set(path + "decay", value.decay);
        file.set(path + "margin", value.margin);
        save();
        config = config.with(type, value);
        plugin.getLogger().info(actor + " changed " + type.id() + ": " + value);
    }

    /** Replaces the settings of several checks with one save of {@code config.yml} (menu bulk actions). */
    public void updateAll(Map<CheckType, CheckSettings> values, String actor) {
        FileConfiguration file = plugin.getConfig();
        CheckConfig next = config;
        for (Map.Entry<CheckType, CheckSettings> e : values.entrySet()) {
            String path = "checks." + e.getKey().id() + ".";
            CheckSettings value = e.getValue();
            file.set(path + "enabled", value.enabled);
            file.set(path + "alerts", value.alerts);
            file.set(path + "threshold", value.threshold);
            file.set(path + "decay", value.decay);
            file.set(path + "margin", value.margin);
            next = next.with(e.getKey(), value);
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
        LagChecks lag = session.lagChecks();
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
        if (session.combatChecks() == null || !session.nativeClient()) {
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
        AutoClickerChecks clicker = session.autoClickerChecks();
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
            String message = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] "
                    + ChatColor.RED + "Your hits do not count above " + limit + " CPS" + ChatColor.GRAY
                    + " - click below " + limit + " CPS.";
            Bukkit.getScheduler().runTask(plugin, () -> {
                Player p = Bukkit.getPlayer(id);
                if (p != null) {
                    p.sendMessage(message);
                }
            });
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

    void setReplays(ReplayService replays) {
        this.replays = replays;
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
        plugin.getConfig().set("checks." + type.id() + ".mitigate", value);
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
        plugin.getConfig().set("checks." + type.id() + ".ban-vl", value);
        save();
        banRules = banRules.withBanVl(type, value);
        plugin.getLogger().info(actor + " set " + type.id() + " ban-vl " + value);
    }

    /** Advanced mode: points per confirmed violation of {@code type} (0 = never counts). */
    public void setBanWeight(CheckType type, double value, String actor) {
        value = Math.max(0.0D, value);
        plugin.getConfig().set("checks." + type.id() + ".ban-weight", value);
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
            CheckSettings s = ClaudeConfig.settings(type);
            String path = "checks." + type.id() + ".";
            file.set(path + "enabled", s.enabled);
            file.set(path + "alerts", s.alerts);
            file.set(path + "threshold", s.threshold);
            file.set(path + "decay", s.decay);
            file.set(path + "margin", s.margin);
            file.set(path + "ban-vl", ClaudeConfig.banVl(type));
            file.set(path + "ban-weight", BanRules.defaultWeight(type));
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

    void attach(Session session) {
        // Per session, so a violation reaches its session without a lookup (punish).
        ViolationSink sink = v -> onViolation(session, v);
        // Every client, Via-translated ones too: what they are told about others does not depend on the version.
        session.setSpoofNames(shield.names(), new Pseudonyms(pseudonymKey, session.user().getUUID()));
        // Brand, Forge mod list and plugin channels: every client; a missing brand is judged for 1.8 clients only.
        ClientChecks client = new ClientChecks(this::config, this::clientRules, sink, session.protocol(),
                session.versionName());
        session.setClientChecks(client);
        session.context().addTickListener(client);
        if (!session.nativeClient()) {
            // Via-translated clients (1.7, 1.9+) get only Reach/Hitbox: the 1.8 hitbox and reach are at least as wide
            // as theirs, and the gate drops attacks after a tick without flying (1.9+ skip idle ticks). The rest of
            // the model (swing order, tick cadence, clicks, HitboxC's aim interpretations) is 1.8-specific.
            CombatChecks checks = new CombatChecks(this::config, sink, false);
            session.setCombatChecks(checks);
            SteadyTickGate gate = new SteadyTickGate(checks);
            session.context().addAttackListener(gate);
            session.context().addTickListener(gate);
            return;
        }
        // LagScoreA: the lag checks' failures together (fed in onViolation); costs nothing until one fails.
        LagScoreChecks lagScore = new LagScoreChecks(this::config, sink, session.context());
        session.setLagScoreChecks(lagScore);
        session.context().addTickListener(lagScore);
        CombatChecks checks = new CombatChecks(this::config, sink);
        session.setCombatChecks(checks);
        session.context().addAttackListener(checks);
        // Server-side hit validation: the verdict HitHold waits for at the end of the attack's tick.
        HitValidator validator = new HitValidator(this::config);
        session.setHitValidator(validator);
        session.context().addAttackListener(validator);
        // Long-term combat profile (staff information for /ac profile, never a check).
        CombatProfile profile = new CombatProfile();
        session.setCombatProfile(profile);
        session.context().addAttackListener(profile);
        session.context().addTickListener(profile);
        // 1.9+ clients (through ViaVersion) do not send a flying packet every tick.
        TimerChecks timer = new TimerChecks(this::config, sink);
        session.setTimerChecks(timer);
        session.context().addTickListener(timer);
        // TickBase: ticks paused while frames ran (answers), then a full burst and a hit; O(1) per packet.
        TickBaseChecks tickBase = new TickBaseChecks(this::config, sink);
        session.setTickBaseChecks(tickBase);
        session.context().addTransactionListener(tickBase);
        session.context().addTickListener(tickBase);
        session.context().addAttackListener(tickBase);
        KillAuraChecks killAura = new KillAuraChecks(this::config, sink, session.camera());
        session.setKillAuraChecks(killAura);
        session.context().addAttackListener(killAura);
        session.context().addTickListener(killAura);
        session.context().addFlagListener(killAura);
        session.context().addItemUseListener(killAura);
        session.context().addPlaceListener(killAura);
        session.context().addInteractListener(killAura);
        AuraBaitChecks bait = new AuraBaitChecks(this::config, sink);
        session.setAuraBaitChecks(bait);
        session.context().addTickListener(bait);
        InventoryChecks inventory = new InventoryChecks(this::config, sink);
        session.setInventoryChecks(inventory);
        session.context().addTickListener(inventory);
        // Needs one flying packet per tick and the 1.8.9 position-send rule.
        CriticalsChecks criticals = new CriticalsChecks(this::config, sink);
        session.setCriticalsChecks(criticals);
        session.context().addTickListener(criticals);
        session.context().addAttackListener(criticals);
        session.context().addTransactionListener(criticals);
        LagChecks lag = new LagChecks(this::config, sink);
        session.setLagChecks(lag);
        session.context().addAttackListener(lag);
        session.context().addTickListener(lag);
        session.context().addTransactionListener(lag);
        session.context().addKeepAliveListener(lag);
        session.context().addMotionListener(lag);
        session.context().addTickListener(session::trackTick);
        // Judged on the main thread by WallService, which may read blocks.
        WallChecks walls = new WallChecks(this::config, sink, session.camera());
        session.setWallChecks(walls);
        session.context().addAttackListener(walls);
        session.context().addTickListener(walls);
        // Judged at the attack; WallService tells it which players and entities the server knows more about.
        EntityWallChecks entityWalls = new EntityWallChecks(this::config, sink, session.camera(),
                obstacles.view(session));
        session.setEntityWallChecks(entityWalls);
        session.context().addAttackListener(entityWalls);
        session.context().addTickListener(entityWalls);
        // KillAuraL: GuardCloneService shows the clone; hits on it are judged with WallB's cover proof.
        GuardCloneChecks guardClone = new GuardCloneChecks(this::config, sink, entityWalls, obstacles.view(session));
        session.setGuardCloneChecks(guardClone);
        session.context().addTickListener(guardClone);
        // Judged on the main thread by WallService, which checks the blocks around the player.
        VelocityChecks velocity = new VelocityChecks(this::config, sink);
        session.setVelocityChecks(velocity);
        session.context().addAttackListener(velocity);
        session.context().addTickListener(velocity);
        session.context().addMotionListener(velocity);
        session.context().addItemUseListener(velocity);
        // Judged on the main thread by WallService, which checks the blocks around the player and the floor.
        KeepSprintChecks keepSprint = new KeepSprintChecks(this::config, sink);
        session.setKeepSprintChecks(keepSprint);
        session.context().addAttackListener(keepSprint);
        session.context().addTickListener(keepSprint);
        session.context().addMotionListener(keepSprint);
        session.context().addFlagListener(keepSprint);
        // Judged on the main thread by WallService, which checks the blocks around the player and the floor.
        NoSlowChecks noSlow = new NoSlowChecks(this::config, sink);
        session.setNoSlowChecks(noSlow);
        session.context().addTickListener(noSlow);
        session.context().addMotionListener(noSlow);
        session.context().addItemUseListener(noSlow);
        session.context().addFlagListener(noSlow);
        // Judged on the main thread by WallService, which checks for liquids, flight, the floor and (SpeedB) blocks.
        SpeedChecks speed = new SpeedChecks(this::config, sink);
        session.setSpeedChecks(speed);
        session.context().addTickListener(speed);
        session.context().addMotionListener(speed);
        KnockbackDelayChecks knockbackDelay = new KnockbackDelayChecks(this::config, sink);
        session.setKnockbackDelayChecks(knockbackDelay);
        session.context().addMotionListener(knockbackDelay);
        session.context().addTransactionListener(knockbackDelay);
        session.context().addTickListener(knockbackDelay);
        KnockbackDisplaceChecks knockbackDisplace = new KnockbackDisplaceChecks(this::config, sink);
        session.setKnockbackDisplaceChecks(knockbackDisplace);
        session.context().addAttackListener(knockbackDisplace);
        session.context().addTickListener(knockbackDisplace);
        AutoClickerChecks clicker = new AutoClickerChecks(this::config, sink);
        session.setAutoClickerChecks(clicker);
        session.context().addTickListener(clicker);
        // The platform writes what each START and FINISH dug (InboundBridge, DigTargets).
        FastBreakChecks fastBreak = new FastBreakChecks(this::config, sink);
        session.setFastBreakChecks(fastBreak);
        session.context().addDigListener(fastBreak);
        session.context().addTickListener(fastBreak);
        session.context().addMotionListener(fastBreak);
        // The platform writes where each block click points (InboundBridge); O(1) per click and per tick.
        FastPlaceChecks fastPlace = new FastPlaceChecks(this::config, sink);
        session.setFastPlaceChecks(fastPlace);
        session.context().addPlaceListener(fastPlace);
        session.context().addTickListener(fastPlace);
        session.context().addItemUseListener(fastPlace);
        // Eye, look and reach of each block click, judged in the flying packet that ends its tick.
        ScaffoldChecks scaffold = new ScaffoldChecks(this::config, sink);
        session.setScaffoldChecks(scaffold);
        session.context().addPlaceListener(scaffold);
        session.context().addTickListener(scaffold);
        // InteractB-D judged in the flying packet that ends the interaction's tick; InteractA on the main thread by
        // WallService, which may read blocks.
        InteractChecks interact = new InteractChecks(this::config, sink, obstacles.view(session));
        session.setInteractChecks(interact);
        session.context().addPlaceListener(interact);
        session.context().addDigListener(interact);
        session.context().addTickListener(interact);
        // Judged on the main thread by WallService, which checks the blocks around and under the player.
        FlyChecks fly = new FlyChecks(this::config, sink);
        session.setFlyChecks(fly);
        session.context().addTickListener(fly);
        session.context().addMotionListener(fly);
        // Judged on the main thread by WallService, which reads the full cubes the client had settled on.
        PhaseChecks phase = new PhaseChecks(this::config, sink);
        session.setPhaseChecks(phase);
        session.context().addTickListener(phase);
        // Every tick predicted with the 1.8.9 movement code on the main thread by WallService, against the server's
        // blocks; the network thread only records the tick's facts.
        PredictionChecks prediction = new PredictionChecks(this::config, sink);
        // NoFall: a fall with a GroundSpoofA failure owes the damage 1.8.9 deals for the real fall, at the predicted
        // landing (main thread, from WallService's drain). Given as fall distance, so the server deals it itself on the
        // next on-ground packet with every vanilla rule (Feather Falling, Jump Boost, slime, the FALL damage event).
        UUID owner = session.context().uuid();
        prediction.setFallDebt((damage, fallen, jumpBoost) -> {
            if (!punishments.mitigate(CheckType.GROUNDSPOOF_A)) {
                return;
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
        session.setPredictionChecks(prediction);
        session.context().addTickListener(prediction);
        session.context().addMotionListener(prediction);
        session.context().addItemUseListener(prediction);
        session.context().addFlagListener(prediction);
        // SprintA: the food the client certainly has (S06 tied to the transaction after it).
        session.context().addHealthListener(prediction);
        // Order of keep-alive answers against transactions; O(1) per keep-alive answer.
        PingSpoofChecks pingSpoof = new PingSpoofChecks(this::config, sink);
        session.setPingSpoofChecks(pingSpoof);
        session.context().addKeepAliveListener(pingSpoof);
        session.context().addTransactionListener(pingSpoof);
        session.context().addTickListener(pingSpoof);
        // Order and age of the answers to our own transactions; O(1) per answer and per tick.
        BadPacketsChecks badPackets = new BadPacketsChecks(this::config, sink);
        session.setBadPacketsChecks(badPackets);
        session.context().addTransactionListener(badPackets);
        session.context().addTickListener(badPackets);
        session.context().addFlagListener(badPackets);
        session.context().addItemUseListener(badPackets);
        session.context().addTeleportAnswerListener(badPackets);
        session.context().addVehicleListener(badPackets);
        session.context().addWindowListener(badPackets);
        session.context().addPacketFieldListener(badPackets);
        // Reaction from a heard bite on the own hook to the reel-in; O(1) per event.
        AutoFishChecks autoFish = new AutoFishChecks(this::config, sink);
        session.setAutoFishChecks(autoFish);
        session.context().addFishListener(autoFish);
        session.context().addTransactionListener(autoFish);
        session.context().addTickListener(autoFish);
        session.context().addItemUseListener(autoFish);
        session.context().addFlagListener(autoFish);
        // Distinct blocks dug per tick; O(1) per dig packet.
        NukerChecks nuker = new NukerChecks(this::config, sink);
        session.setNukerChecks(nuker);
        session.context().addDigListener(nuker);
        session.context().addTickListener(nuker);
        // One crosshair pick per tick, arm swing with every dig; O(1) per packet.
        PacketOrderChecks packetOrder = new PacketOrderChecks(this::config, sink);
        session.setPacketOrderChecks(packetOrder);
        session.context().addDigListener(packetOrder);
        session.context().addPlaceListener(packetOrder);
        session.context().addInteractListener(packetOrder);
        session.context().addFlagListener(packetOrder);
        session.context().addTickListener(packetOrder);
        // Block/unblock order (C08 while blocking, C07 + C08 in one tick); O(1) per packet.
        AutoBlockChecks autoBlock = new AutoBlockChecks(this::config, sink);
        session.setAutoBlockChecks(autoBlock);
        session.context().addFlagListener(autoBlock);
        session.context().addItemUseListener(autoBlock);
        session.context().addPlaceListener(autoBlock);
        session.context().addTickListener(autoBlock);
        // First click after a container opened, shift-click bursts; O(1) per packet.
        ChestStealerChecks chestStealer = new ChestStealerChecks(this::config, sink);
        session.setChestStealerChecks(chestStealer);
        session.context().addWindowListener(chestStealer);
        session.context().addTransactionListener(chestStealer);
        session.context().addTickListener(chestStealer);
        session.context().addPlaceListener(chestStealer);
        // Crasher: fed by InboundBridge before the server handles a packet, which it drops on a failure (mitigate).
        session.setCrasherChecks(new CrasherChecks(this::config, sink));
        AutoPotChecks autoPot = new AutoPotChecks(this::config, sink);
        session.setAutoPotChecks(autoPot);
        session.context().addFlagListener(autoPot);
        session.context().addPlaceListener(autoPot);
        session.context().addDigListener(autoPot);
        session.context().addTickListener(autoPot);
        RefillChecks refill = new RefillChecks(this::config, sink);
        session.setRefillChecks(refill);
        session.context().addWindowListener(refill);
        session.context().addTickListener(refill);
        // FastEat/FastBow/Regen: TimerA's proven extra ticks during eating, drawing or healing (the 1.8 server counts
        // all three per flying packet). Registered after TimerA, which marks the tick; O(1) per tick.
        FastEatChecks fastEat = new FastEatChecks(this::config, sink, timer);
        session.setFastEatChecks(fastEat);
        session.context().addItemUseListener(fastEat);
        session.context().addTickListener(fastEat);
        FastBowChecks fastBow = new FastBowChecks(this::config, sink, timer);
        session.setFastBowChecks(fastBow);
        session.context().addItemUseListener(fastBow);
        session.context().addTickListener(fastBow);
        session.context().addFlagListener(fastBow);
        RegenChecks regen = new RegenChecks(this::config, sink, timer);
        session.setRegenChecks(regen);
        session.context().addHealthListener(regen);
        session.context().addTickListener(regen);
        // Tower: ticks between blocks placed under the player, one level higher each; O(1) per packet.
        TowerChecks tower = new TowerChecks(this::config, sink);
        session.setTowerChecks(tower);
        session.context().addPlaceListener(tower);
        session.context().addTickListener(tower);
        session.context().addMotionListener(tower);
        // HorseJump: the riding jump power replayed from the C0C jump keys; O(1) per packet.
        HorseJumpChecks horseJump = new HorseJumpChecks(this::config, sink);
        session.setHorseJumpChecks(horseJump);
        session.context().addVehicleListener(horseJump);
        session.context().addTickListener(horseJump);
        // AutoRespawn: flying packets from the first death packet (S19/S06) to the respawn C16; O(1) per packet.
        AutoRespawnChecks autoRespawn = new AutoRespawnChecks(this::config, sink);
        session.setAutoRespawnChecks(autoRespawn);
        session.context().addHealthListener(autoRespawn);
        session.context().addDeathListener(autoRespawn);
        session.context().addTickListener(autoRespawn);
        session.context().addStatusListener(autoRespawn);
        // Sprint resets after hits: delay and length in client ticks; O(1) per packet.
        WTapChecks wtap = new WTapChecks(this::config, sink);
        session.setWTapChecks(wtap);
        session.context().addFlagListener(wtap);
        session.context().addTickListener(wtap);
        // Blocking through hits during an own-packet hold, then release and attack in the burst; O(1) per packet.
        BlockHitChecks blockHit = new BlockHitChecks(this::config, sink);
        session.setBlockHitChecks(blockHit);
        session.context().addItemUseListener(blockHit);
        session.context().addFlagListener(blockHit);
        session.context().addMotionListener(blockHit);
        session.context().addTransactionListener(blockHit);
        session.context().addTickListener(blockHit);
        // Silence through the hurt-resistance span after landed hits, then a click right when it ends; O(branches)
        // per tick while a sample is open.
        HitSelectChecks hitSelect = new HitSelectChecks(this::config, sink);
        session.setHitSelectChecks(hitSelect);
        session.context().addFlagListener(hitSelect);
        session.context().addTickListener(hitSelect);
        session.context().addMotionListener(hitSelect);
        session.context().addItemUseListener(hitSelect);
        // Hits in the very tick the knockback is applied (x/z x0.6) against the player's own hit rate around it.
        VelocityHitChecks velocityHit = new VelocityHitChecks(this::config, sink);
        session.setVelocityHitChecks(velocityHit);
        session.context().addAttackListener(velocityHit);
        session.context().addTickListener(velocityHit);
        session.context().addMotionListener(velocityHit);
        // CombatScoreA, registered last: reads the combat measurements the checks above offered in the same tick;
        // O(signals) per new measurement.
        CombatScoreChecks combatScore = new CombatScoreChecks(this::config, sink);
        session.setCombatScoreChecks(combatScore);
        session.context().addAttackListener(combatScore);
        session.context().addTickListener(combatScore);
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
        int risen = rating.risenTier(percent);
        String note = severity.label + (timer ? String.format(Locale.ROOT, " %.2fx", speed) : "")
                + (link == null ? "" : ", net " + link.label) + ", flag " + trust + "% certain"
                + (test ? " (test check)" : "") + ", player " + percent + "%";
        writeLog(v, note);
        history.record(v, note, percent);
        ReplayService r = replays;
        if (session != null) {
            session.markFlag(now);
            if (r != null) {
                r.onViolation(session, v, percent, now);
            }
        }
        if (session != null) {
            punish(session, v);
            LagScoreChecks lagScore = session.lagScoreChecks();
            if (lagScore != null && LagScoreChecks.counts(v.check)) {
                lagScore.onViolation(v);
            }
        }
        failedCount.incrementAndGet(v.check.ordinal());
        if (v.confirmed) {
            confirmedCount.incrementAndGet(v.check.ordinal());
        }
        if (risen > 0 && ratingAlerts) {
            String reasons = rating.breakdown(now, ratingHalfLifeNanos);
            String text = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] "
                    + ChatColor.WHITE + v.playerName + ChatColor.GRAY + " is now rated " + ratingColor(percent)
                    + percent + "% " + ChatColor.GRAY + "(" + CheatRating.verdict(percent) + "): " + reasons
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
        m.append(ChatColor.DARK_GRAY).append('[').append(ChatColor.RED).append("AC").append(ChatColor.DARK_GRAY)
                .append("] ").append(ChatColor.WHITE).append(v.playerName).append(ChatColor.GRAY).append(" failed ")
                .append(v.confirmed ? ChatColor.RED : ChatColor.GOLD).append(v.check.id()).append(ChatColor.GRAY)
                .append(" x").append(v.count).append(v.confirmed ? ChatColor.RED + " !" : "")
                .append(test ? ChatColor.DARK_GRAY + " [test]" : "").append(' ')
                .append(severityColor(severity)).append(severity.label);
        if (timer) {
            m.append(String.format(Locale.ROOT, " %.2fx", speed));
        }
        if (severity == Severity.BORDER) {
            m.append(" (possible measurement error)");
        }
        m.append(ChatColor.DARK_GRAY).append(" (").append(ChatColor.GRAY).append(v.detail).append(ChatColor.DARK_GRAY)
                .append(") ").append(ChatColor.GRAY).append("ping ")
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
        m.append(ChatColor.DARK_GRAY).append(" | ").append(ratingColor(trust)).append("flag ").append(trust)
                .append("% certain").append(ChatColor.DARK_GRAY).append(", player ").append(ratingColor(percent))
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
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(ALERT_PERMISSION) && !alertsMuted.contains(p.getUniqueId())) {
                    p.sendMessage(message);
                }
            }
            Bukkit.getConsoleSender().sendMessage(message);
        });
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
                return ChatColor.DARK_GRAY;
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
        Punishments.Kind kind = Punishments.kind(v.check);
        long now = System.nanoTime();
        if (kind == Punishments.Kind.SETBACK) {
            session.markMoveFail(now);
        }
        // Blink: every failure (each one already passed BlinkB's proof or BlinkC/D's repeated length) sends the player
        // back to where the held stall began, so the blink gains nothing. The usual setback would only reach the last
        // safe position, which the burst of held ticks has already moved on to.
        // BlinkG (Blink In) holds the server's packets, not the player's movement: nothing to set back; its confirmed
        // violations cancel hits instead.
        boolean blinkBack = blinkSetback && v.check.family().equals("Blink") && v.check != CheckType.BLINK_G
                && punishments.mitigate(v.check);
        if (blinkBack) {
            session.requestBlinkSetback();
        }
        Punishments p = punishments;
        // PredictionA is exact (a legit tick lands within 1E-5; unsure ticks are not judged), so with
        // setback-first-fail every failure sets back, before the cheat gains a second tick.
        if (kind == Punishments.Kind.SETBACK && setback && !blinkBack && p.mitigate(v.check) && (v.confirmed
                || setbackFirstFail && v.check == CheckType.PREDICTION_A)) {
            session.requestSetback();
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
            ban(v, verdict, tracker.bans());
        }
    }

    /**
     * Network thread: the verdict's ban. On the main thread: players with {@link #BYPASS_PERMISSION} are skipped; with
     * ban waves on the ban is queued for the next wave ({@link #runBanWave}), otherwise it runs now ({@link #enforce}).
     */
    private void ban(Violation v, BanTracker.Verdict verdict, int bansThisUptime) {
        String last = v.check.id() + ": " + v.detail + ", ping " + (v.pingNanos < 0 ? "-"
                : Math.round(v.pingNanos / 1e6) + "ms");
        BanWave.Entry entry = new BanWave.Entry(v.player, v.playerName, verdict.trigger.id(), verdict.vl,
                verdict.summary, v.detail, last, Math.max(0, bansThisUptime - 1), System.currentTimeMillis(),
                "AntiCheat");
        Bukkit.getScheduler().runTask(plugin, () -> {
            Player target = Bukkit.getPlayer(v.player);
            if (target != null && target.hasPermission(BYPASS_PERMISSION)) {
                plugin.getLogger().info(v.playerName + " reached auto-ban (" + verdict.summary + ") but has "
                        + BYPASS_PERMISSION + "; not banned");
                return;
            }
            if (banWaveEnabled && queueBan(entry)) {
                return;
            }
            enforce(entry);
        });
    }

    /**
     * Main thread: puts the ban in the wave queue, saves it and tells staff (never the player). False when the queue
     * is full: the caller bans at once.
     */
    boolean queueBan(BanWave.Entry entry) {
        boolean again = banWave.contains(entry.player);
        if (!banWave.add(entry)) {
            plugin.getLogger().warning("Ban-wave queue full (" + BanWave.MAX_ENTRIES + "); banning " + entry.name
                    + " now.");
            return false;
        }
        saveBanWave();
        String when = BanWave.duration(banWave.nextWave() - System.currentTimeMillis());
        writeLine(System.currentTimeMillis(), null, entry.name + " " + entry.player + " " + entry.trigger
                + " BAN-WAVE-QUEUED " + entry.summary + " by=" + entry.by + " last=" + entry.last);
        staff(ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.WHITE
                + entry.name + ChatColor.GOLD + (again ? " still in ban wave" : " added to ban wave") + ChatColor.GRAY
                + " (" + entry.summary + "), next wave in " + when + ChatColor.DARK_GRAY + " (" + entry.last + ")");
        if (!again) {
            discord.embed(entry.name + " added to ban wave", "Banned at the next wave (in about " + when + ").",
                    DiscordPayload.ORANGE, "Reason", entry.summary, "Last flag", entry.last, "By", entry.by);
        }
        return true;
    }

    /**
     * Main thread: bans now, with the length from {@code punishment.escalation} and the player's earlier auto-bans
     * (history, read off the main thread; this uptime's count if the history is off).
     */
    private void enforce(BanWave.Entry entry) {
        long[] steps = escalation;
        if (steps.length == 0 || !history.enabled()) {
            execute(entry, Escalation.minutes(steps, entry.priorBans, banMinutes), entry.priorBans);
            return;
        }
        history.find(entry.player, h -> {
            int prior = Math.max(entry.priorBans, h == null ? 0 : h.bans());
            execute(entry, Escalation.minutes(steps, prior, banMinutes), prior);
        });
    }

    /** Main thread: bans for {@code minutes} (0 = the ban command, permanent), logs it and tells staff. */
    private void execute(BanWave.Entry entry, long minutes, int priorBans) {
        String command = minutes > 0 ? "temp-ban " + minutes + " min" : banCommand.replace("{player}", entry.name)
                .replace("{check}", entry.trigger).replace("{vl}", String.valueOf(entry.vl))
                .replace("{detail}", entry.detail).replace("{reason}", entry.summary);
        String nth = (priorBans + 1) + ". auto-ban";
        String length = minutes > 0 ? minutes + " min" : "permanent";
        String message = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] "
                + ChatColor.WHITE + entry.name + ChatColor.RED + " auto-banned " + length + ChatColor.GRAY + " ("
                + nth + ") for " + ChatColor.RED + entry.summary + ChatColor.GRAY + " (last " + entry.last + ")";
        writeLine(System.currentTimeMillis(), null, entry.name + " " + entry.player + " " + entry.trigger
                + " AUTO-BAN " + entry.summary + " (" + nth + ") last=" + entry.last + " command=" + command);
        history.recordBan(entry.player, entry.name, entry.summary + (minutes > 0 ? ", " + minutes + " min"
                : ", permanent") + ": " + entry.detail);
        alts.banned(entry.player, entry.name, "auto-ban " + entry.trigger);
        Player target = Bukkit.getPlayer(entry.player);
        if (minutes > 0) {
            // Bukkit's own ban list with an expiry: the player may join again once it has passed.
            String reason = "[AntiCheat] Unfair advantage (" + entry.trigger + "), " + minutes + " min";
            Bukkit.getBanList(BanList.Type.NAME).addBan(entry.name, reason,
                    new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes)), "AntiCheat");
            if (target != null) {
                target.kickPlayer(reason);
            }
        } else {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        }
        staff(message);
        discord.embed(entry.name + " banned (" + (minutes > 0 ? banLengthText(minutes) : "permanent") + ")", null,
                DiscordPayload.RED, "Reason", entry.summary, "Last flag", entry.last, "Ban no.",
                String.valueOf(priorBans + 1), "By", entry.by);
    }

    private static String banLengthText(long minutes) {
        return minutes % 1440L == 0L ? (minutes / 1440L) + " d" : minutes % 60L == 0L ? (minutes / 60L) + " h"
                : minutes + " min";
    }

    /** Main thread: to everyone with alert permission (also with alerts muted) and the console. */
    private void staff(String message) {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.hasPermission(ALERT_PERMISSION)) {
                p.sendMessage(message);
            }
        }
        Bukkit.getConsoleSender().sendMessage(message);
    }

    // ---- ban waves (main thread) -------------------------------------------------------------------------------------

    /** Loads the saved queue and starts the wave clock (checked every 30 s) and the Discord thread. */
    void startServices() {
        File file = banWaveFile();
        if (file.isFile()) {
            try {
                int n = banWave.decode(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        StandardCharsets.UTF_8));
                if (n > 0) {
                    plugin.getLogger().info("Ban-wave: " + n + " queued bans loaded, next wave in "
                            + BanWave.duration(banWave.nextWave() - System.currentTimeMillis()) + ".");
                }
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot read banwave.txt: " + e);
            }
        }
        // configure() ran before the file was read: re-apply so a saved next wave beyond the interval is pulled in.
        FileConfiguration file2 = plugin.getConfig();
        banWave.configure(file2.getLong("punishment.ban-wave.interval-minutes", BanWave.DEFAULT_INTERVAL_MINUTES),
                file2.getLong("punishment.ban-wave.random-minutes", BanWave.DEFAULT_JITTER_MINUTES),
                file2.getLong("punishment.ban-wave.min-queue-minutes", BanWave.DEFAULT_MIN_QUEUE_MINUTES),
                System.currentTimeMillis(), java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        banWaveTask = Bukkit.getScheduler().runTaskTimer(plugin, this::banWaveTick, 600L, 600L);
        discord.start();
    }

    private void banWaveTick() {
        List<BanWave.Entry> due = banWave.poll(System.currentTimeMillis(),
                java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        if (due == null) {
            return;
        }
        saveBanWave();
        if (!due.isEmpty()) {
            runBanWave(due, "plan");
        }
    }

    /** Main thread: executes these queued bans now (bypass is checked again) and announces the wave. */
    public void runBanWave(List<BanWave.Entry> due, String actor) {
        List<String> names = new ArrayList<>();
        for (BanWave.Entry e : due) {
            Player target = Bukkit.getPlayer(e.player);
            if (target != null && target.hasPermission(BYPASS_PERMISSION)) {
                plugin.getLogger().info(e.name + " skipped in ban wave: has " + BYPASS_PERMISSION);
                continue;
            }
            names.add(e.name);
            enforce(e);
        }
        saveBanWave();
        plugin.getLogger().info("Ban-wave (" + actor + "): " + names.size() + " banned " + names);
        if (names.isEmpty()) {
            return;
        }
        staff(ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] " + ChatColor.RED
                + "Ban wave: " + ChatColor.WHITE + names.size() + ChatColor.GRAY + " player(s) banned: "
                + ChatColor.WHITE + String.join(", ", names));
        discord.embed("Ban wave: " + names.size() + " player(s) banned", String.join(", ", names),
                DiscordPayload.RED);
    }

    public BanWave banWave() {
        return banWave;
    }

    public boolean banWaveEnabled() {
        return banWaveEnabled;
    }

    public void setBanWaveEnabled(boolean value, String actor) {
        plugin.getConfig().set("punishment.ban-wave.enabled", value);
        plugin.saveConfig();
        banWaveEnabled = value;
        plugin.getLogger().info(actor + " set ban-wave " + (value ? "on" : "off"));
    }

    DiscordWebhook discord() {
        return discord;
    }

    public void setDiscordEnabled(boolean value, String actor) {
        plugin.getConfig().set("discord.enabled", value);
        plugin.saveConfig();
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

    private File banWaveFile() {
        return new File(plugin.getDataFolder(), "banwave.txt");
    }

    /** Any thread: written on the writer thread (temp file, then rename); bursts of changes coalesce into one write. */
    void saveBanWave() {
        if (!banWaveSavePending.compareAndSet(false, true)) {
            return;
        }
        logWriter.execute(this::writeBanWave);
    }

    private void writeBanWave() {
        banWaveSavePending.set(false);
        File file = banWaveFile();
        File tmp = new File(file.getParentFile(), "banwave.txt.tmp");
        try {
            if (!file.getParentFile().isDirectory() && !file.getParentFile().mkdirs()) {
                throw new IOException("cannot create " + file.getParentFile());
            }
            java.nio.file.Files.write(tmp.toPath(), banWave.encode().getBytes(StandardCharsets.UTF_8));
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot write banwave.txt: " + e);
        }
    }

    /** Any thread: the line is formatted and written on the writer thread, never on a network thread. */
    private void writeLog(Violation v, String note) {
        writeLine(System.currentTimeMillis(), v, note);
    }

    private static String format(Violation v) {
        return v.playerName + " " + v.player + " " + v.check.id() + " count=" + v.count + " confirmed=" + v.confirmed
                + String.format(" buffer=%.2f magnitude=%.4f ping=%s ", v.buffer, v.magnitude,
                v.pingNanos < 0 ? "-" : String.format("%.1fms", v.pingNanos / 1e6)) + v.detail;
    }

    /**
     * Queues one line ({@code v} formatted with {@code text} as a note, or {@code text}). The file is flushed once the queue is empty, not per
     * line, so a burst of violations costs one write. A full queue drops lines and says how many in the next line.
     */
    private void writeLine(long millis, Violation v, String text) {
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
        if (banWaveTask != null) {
            banWaveTask.cancel();
        }
        discord.stop();
        // The queue is written once more after every other line (also when a save is already pending).
        logWriter.execute(this::writeBanWave);
        // Every queued line runs first; the log is closed after the writer thread has stopped.
        logWriter.shutdown();
        try {
            logWriter.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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
