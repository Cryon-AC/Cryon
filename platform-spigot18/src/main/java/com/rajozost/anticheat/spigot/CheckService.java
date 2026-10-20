package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.CheckConfig;
import com.rajozost.anticheat.core.check.CheckSettings;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.CombatChecks;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.check.ViolationSink;
import com.rajozost.anticheat.core.check.timer.TimerChecks;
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
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * Owns the check configuration ({@code config.yml}), attaches checks to sessions and turns violations into staff
 * alerts and {@code violations.log} lines. Violations arrive on network threads; everything Bukkit runs on the main
 * thread, file writes on a dedicated thread.
 */
final class CheckService implements ViolationSink {

    static final String ALERT_PERMISSION = "anticheat.alerts";

    private final JavaPlugin plugin;
    private volatile CheckConfig config = CheckConfig.defaults();
    private volatile long alertCooldownNanos;
    private final ConcurrentHashMap<String, Long> lastAlert = new ConcurrentHashMap<>();
    private final Set<UUID> alertsMuted = ConcurrentHashMap.newKeySet();
    private final ExecutorService logWriter = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "AntiCheat189-violation-log");
        t.setDaemon(true);
        return t;
    });
    private BufferedWriter log;

    CheckService(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    // ---- configuration (main thread) ------------------------------------------------------------------------------

    void load() {
        plugin.saveDefaultConfig();
        plugin.reloadConfig();
        FileConfiguration file = plugin.getConfig();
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
        alertCooldownNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0L, file.getLong("alerts.cooldown-ms", 0L)));
    }

    CheckConfig config() {
        return config;
    }

    /** Toggles a check's {@code enabled} flag, saves {@code config.yml} and applies it. Returns the new state. */
    boolean toggle(CheckType type) {
        boolean value = !config.get(type).enabled;
        plugin.getConfig().set("checks." + type.id() + ".enabled", value);
        plugin.saveConfig();
        config = config.with(type, config.get(type).withEnabled(value));
        plugin.getLogger().info("Check " + type.id() + " " + (value ? "enabled" : "disabled"));
        return value;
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

    void attach(Session session) {
        if (!session.nativeClient()) {
            // The combat model is built for 1.8.x; Via-translated clients pick targets differently.
            return;
        }
        CombatChecks checks = new CombatChecks(this::config, this);
        session.setCombatChecks(checks);
        session.context().addAttackListener(checks);
        // 1.9+ clients (through ViaVersion) do not send a flying packet every tick.
        TimerChecks timer = new TimerChecks(this::config, this);
        session.setTimerChecks(timer);
        session.context().addTickListener(timer);
    }

    // ---- violations (network threads) ------------------------------------------------------------------------------

    @Override
    public void onViolation(Violation v) {
        if (!plugin.isEnabled()) {
            return;
        }
        writeLog(v);
        if (!config.get(v.check).alerts) {
            return;
        }
        long now = System.nanoTime();
        String key = v.player + ":" + v.check.ordinal();
        Long last = lastAlert.get(key);
        if (last != null && now - last < alertCooldownNanos) {
            return;
        }
        lastAlert.put(key, now);
        String message = ChatColor.DARK_GRAY + "[" + ChatColor.RED + "AC" + ChatColor.DARK_GRAY + "] "
                + ChatColor.WHITE + v.playerName + ChatColor.GRAY + " failed "
                + (v.confirmed ? ChatColor.RED : ChatColor.GOLD) + v.check.id()
                + ChatColor.GRAY + " x" + v.count + (v.confirmed ? ChatColor.RED + " !" : "") + ChatColor.DARK_GRAY + " (" + ChatColor.GRAY + v.detail
                + ChatColor.DARK_GRAY + ") " + ChatColor.GRAY + "ping "
                + (v.pingNanos < 0 ? "-" : Math.round(v.pingNanos / 1e6) + "ms");
        Bukkit.getScheduler().runTask(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) {
                if (p.hasPermission(ALERT_PERMISSION) && !alertsMuted.contains(p.getUniqueId())) {
                    p.sendMessage(message);
                }
            }
            Bukkit.getConsoleSender().sendMessage(message);
        });
    }

    private void writeLog(Violation v) {
        String line = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date()) + " " + v.playerName
                + " " + v.player + " " + v.check.id() + " count=" + v.count + " confirmed=" + v.confirmed
                + String.format(" buffer=%.2f magnitude=%.4f ping=%s ", v.buffer, v.magnitude,
                v.pingNanos < 0 ? "-" : String.format("%.1fms", v.pingNanos / 1e6)) + v.detail;
        logWriter.execute(() -> {
            try {
                if (log == null) {
                    File file = new File(plugin.getDataFolder(), "violations.log");
                    log = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file, true),
                            StandardCharsets.UTF_8));
                }
                log.write(line);
                log.newLine();
                log.flush();
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot write violations.log: " + e);
            }
        });
    }

    void close() {
        logWriter.execute(() -> {
            try {
                if (log != null) {
                    log.close();
                }
            } catch (IOException ignored) {
                // Shutting down.
            }
        });
        logWriter.shutdown();
        try {
            logWriter.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
