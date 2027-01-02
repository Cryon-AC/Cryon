package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.check.Check;
import com.rajozost.anticheat.core.check.CheckType;
import com.rajozost.anticheat.core.check.Violation;
import com.rajozost.anticheat.core.punish.BanTracker;
import com.rajozost.anticheat.core.punish.BanWave;
import com.rajozost.anticheat.core.punish.Escalation;
import com.rajozost.anticheat.core.perf.Perf;
import com.rajozost.anticheat.core.util.BrokenFile;
import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Auto-bans of the {@link CheckService}: a verdict is banned now or queued for the next ban wave
 * ({@code punishment.ban-wave}), with the escalating length, the log line, the history and staff chat.
 */
final class BanService {

    private final JavaPlugin plugin;
    private final CheckService service;
    /** {@code punishment.ban-wave}: verdicts are queued and executed together at the next wave. */
    private final BanWave banWave = new BanWave();
    private volatile boolean enabled;
    /** Main thread: auto-bans carried out since the server started, by lower-case name. For when the history is off. */
    private final Map<String, Integer> carriedOut = new HashMap<>();
    private final BypassMemory bypass = new BypassMemory();
    private final java.util.concurrent.atomic.AtomicBoolean savePending =
            new java.util.concurrent.atomic.AtomicBoolean();
    private org.bukkit.scheduler.BukkitTask clock;

    BanService(JavaPlugin plugin, CheckService service) {
        this.plugin = plugin;
        this.service = service;
    }

    /** The config was read, at start or by {@code /cryon reload}. */
    void configure(FileConfiguration values) {
        configureWave(values);
        ServerSettings settings = service.settings();
        if (commandUnused(settings.banCommand(), settings.banMinutes(), settings.escalation())) {
            plugin.getLogger().warning("punishment.ban-command is only for permanent bans and never runs with these"
                    + " settings: set punishment.ban-minutes to 0, or end punishment.escalation with 0, to use it.");
        }
    }

    private void configureWave(FileConfiguration values) {
        banWave.configure(values.getLong("punishment.ban-wave.interval-minutes", BanWave.DEFAULT_INTERVAL_MINUTES),
                values.getLong("punishment.ban-wave.random-minutes", BanWave.DEFAULT_JITTER_MINUTES),
                values.getLong("punishment.ban-wave.min-queue-minutes", BanWave.DEFAULT_MIN_QUEUE_MINUTES),
                System.currentTimeMillis(), java.util.concurrent.ThreadLocalRandom.current().nextDouble());
    }

    /** Whether the owner wrote a ban command and every auto-ban is for some minutes, in the server's own ban list. */
    static boolean commandUnused(String command, long minutes, long[] escalation) {
        if (command.equals(ServerSettings.DEFAULT_BAN_COMMAND)) {
            return false;
        }
        for (long step : escalation) {
            if (step == 0L) {
                return false;
            }
        }
        return escalation.length > 0 || minutes > 0L;
    }

    BanWave banWave() {
        return banWave;
    }

    boolean enabled() {
        return enabled;
    }

    void setEnabled(boolean value) {
        enabled = value;
    }

    /** Stops the wave clock (plugin disable). */
    void stopClock() {
        if (clock != null) {
            clock.cancel();
        }
    }

    /**
     * Network thread: the verdict's ban. On the main thread: players with {@link CheckService#BYPASS_PERMISSION} are skipped; with
     * ban waves on the ban is queued for the next wave ({@link #runBanWave}), otherwise it runs now ({@link #enforce}).
     */
    void ban(Violation v, BanTracker.Verdict verdict) {
        String last = Check.label(v.check) + ": " + v.detail + ", ping " + (v.pingNanos < 0 ? "-"
                : Math.round(v.pingNanos / 1e6) + "ms");
        if (!plugin.isEnabled()) {
            plugin.getLogger().warning(v.playerName + " reached auto-ban (" + verdict.summary + ") while Cryon was"
                    + " stopping; not banned");
            return;
        }
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (bypass.has(v.player)) {
                plugin.getLogger().info(v.playerName + " reached auto-ban (" + verdict.summary + ") but has "
                        + CheckService.BYPASS_PERMISSION + "; not banned");
                return;
            }
            BanWave.Entry entry = new BanWave.Entry(v.player, v.playerName, Check.of(verdict.trigger).label(),
                    verdict.vl, verdict.summary, v.detail, last, carriedOut.getOrDefault(key(v.playerName), 0),
                    System.currentTimeMillis(), "Cryon", verdict.trigger.id());
            boolean told = service.watch().report().banned(v.player);
            if (!service.watch().allows(WatchOnly.Act.BAN, v.player, v.playerName)) {
                if (!told) {
                    watched(entry);
                }
                return;
            }
            if (enabled && queueBan(entry)) {
                return;
            }
            enforce(entry);
        });
    }

    /** Watch-only mode: the log and staff hear of a player's first ban, the player does not. */
    private void watched(BanWave.Entry entry) {
        service.log().writeLine(System.currentTimeMillis(), null, entry.name + " " + entry.player + " " + entry.trigger
                + " WATCH-ONLY would have been banned " + entry.summary + " last=" + entry.last);
        service.alerts().staff(ChatTheme.PREFIX + ChatColor.AQUA + entry.name + ChatColor.WHITE
                + " would have been banned for " + ChatColor.RED + entry.summary + ChatColor.GRAY + " (watch-only)");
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
        save();
        String when = BanWave.duration(banWave.nextWave() - System.currentTimeMillis());
        service.log().writeLine(System.currentTimeMillis(), null, entry.name + " " + entry.player + " " + entry.trigger
                + " BAN-WAVE-QUEUED " + entry.summary + " by=" + entry.by + " last=" + entry.last);
        service.alerts().staff(ChatTheme.PREFIX + ChatColor.AQUA
                + entry.name + ChatColor.GOLD + (again ? " still in ban wave" : " added to ban wave") + ChatColor.WHITE
                + " (" + entry.summary + "), next wave in " + when + ChatColor.GRAY + " (" + entry.last + ")");
        return true;
    }

    /**
     * Main thread: bans now, with the length from {@code punishment.escalation} and the player's earlier auto-bans
     * (history, read off the main thread; this uptime's count if the history is off). False if another plugin stopped it.
     */
    private boolean enforce(BanWave.Entry entry) {
        if (service.watch().on()) {
            return false;
        }
        if (!ApiEvents.allowsBan(entry)) {
            plugin.getLogger().info(entry.name + " was not banned (" + entry.summary + "): another plugin stopped it");
            return false;
        }
        long[] steps = service.settings().escalation();
        if (steps.length == 0 || !service.history().enabled()) {
            execute(entry, Escalation.minutes(steps, entry.priorBans, service.settings().banMinutes()), entry.priorBans);
            return true;
        }
        service.history().find(entry.player, h -> {
            int prior = Math.max(entry.priorBans, h == null ? 0 : h.bans());
            execute(entry, Escalation.minutes(steps, prior, service.settings().banMinutes()), prior);
        });
        return true;
    }

    /** Main thread: bans for {@code minutes} (0 = the ban command, permanent), logs it and tells staff. */
    private void execute(BanWave.Entry entry, long minutes, int priorBans) {
        String command = minutes > 0 ? "none (ban list, " + minutes + " min)" : service.settings().banCommand()
                .replace("{player}", entry.name)
                .replace("{check}", entry.trigger).replace("{vl}", String.valueOf(entry.vl))
                .replace("{detail}", entry.detail).replace("{reason}", entry.summary);
        String nth = (priorBans + 1) + ". auto-ban";
        String length = minutes > 0 ? minutes + " min" : "permanent";
        String message = ChatTheme.PREFIX + ChatColor.AQUA + entry.name + ChatColor.RED + " auto-banned " + length + ChatColor.WHITE + " ("
                + nth + ") for " + ChatColor.RED + entry.summary + ChatColor.WHITE + " (last " + entry.last + ")";
        service.log().writeLine(System.currentTimeMillis(), null, entry.name + " " + entry.player + " " + entry.trigger
                + " AUTO-BAN " + entry.summary + " (" + nth + ") last=" + entry.last + " command=" + command);
        carriedOut.merge(key(entry.name), 1, Integer::sum);
        service.history().recordBan(entry.player, entry.name, entry.summary + (minutes > 0 ? ", " + minutes + " min"
                : ", permanent") + ": " + entry.detail);
        service.alts().banned(entry.player, entry.name, "auto-ban " + entry.trigger);
        Player target = Bukkit.getPlayer(entry.player);
        if (minutes > 0) {
            // Bukkit's own ban list with an expiry: the player may join again once it has passed.
            String reason = "[Cryon] Unfair advantage (" + entry.trigger + "), " + minutes + " min";
            if (Bukkit.getBanList(BanList.Type.NAME).addBan(entry.name, reason,
                    new Date(System.currentTimeMillis() + TimeUnit.MINUTES.toMillis(minutes)), "Cryon") == null) {
                plugin.getLogger().warning("The server did not put " + entry.name + " on its ban list (it does not know"
                        + " the name): only kicked");
            }
            if (target != null) {
                target.kickPlayer(reason);
            }
        } else {
            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command);
        }
        service.alerts().staff(message);
    }

    /** Main thread: loads the saved queue and starts the wave clock (checked every 30 s). */
    void start() {
        File file = file();
        if (file.isFile()) {
            try {
                int n = banWave.decode(new String(java.nio.file.Files.readAllBytes(file.toPath()),
                        StandardCharsets.UTF_8));
                if (n > 0) {
                    plugin.getLogger().info("Ban-wave: " + n + " queued bans loaded, next wave in "
                            + BanWave.duration(banWave.nextWave() - System.currentTimeMillis()) + ".");
                }
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot read banwave.txt: " + e + "; the file is "
                        + BrokenFile.kept(file));
            }
        }
        // configure() ran before the file was read: re-apply so a saved next wave beyond the interval is pulled in.
        configureWave(plugin.getConfig());
        Bukkit.getPluginManager().registerEvents(new BanListener(plugin, this), plugin);
        clock = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, this::tick), 600L, 600L);
    }

    private void tick() {
        if (service.watch().on()) {
            return; // the queue waits until Cryon may ban again
        }
        List<BanWave.Entry> due = banWave.poll(System.currentTimeMillis(),
                java.util.concurrent.ThreadLocalRandom.current().nextDouble());
        if (due == null) {
            return;
        }
        save();
        due.removeIf(this::turnedOff);
        if (!due.isEmpty()) {
            runBanWave(due, "plan");
        }
    }

    /** A verdict from before auto-ban or its rule was turned off: not banned, staff hear of it. */
    private boolean turnedOff(BanWave.Entry e) {
        CheckType rule = CheckType.byId(e.rule);
        if (stands(e, service.settings().autoBan(), rule == null || service.rules().bans(rule))) {
            return false;
        }
        service.log().writeLine(System.currentTimeMillis(), null, e.name + " " + e.player + " " + e.trigger
                + " BAN-WAVE-DROPPED " + e.summary + " (auto-ban or the rule was turned off)");
        service.alerts().staff(ChatTheme.PREFIX + ChatColor.AQUA + e.name + ChatColor.WHITE + " left the ban wave ("
                + e.summary + "): auto-ban or the rule was turned off");
        return true;
    }

    /** Whether a queued ban still holds at its wave. One by hand always does. */
    static boolean stands(BanWave.Entry e, boolean autoBan, boolean ruleBans) {
        return e.trigger.equals(BanWaveCommand.MANUAL) || autoBan && ruleBans;
    }

    /** The player leaves: whether they may be banned can no longer be asked. */
    void left(Player player) {
        if (bypass.left(player) && banWave.remove(player.getUniqueId().toString()) != null) {
            save();
            plugin.getLogger().info(player.getName() + " left the ban wave: has " + CheckService.BYPASS_PERMISSION);
        }
    }

    /** Main thread: staff pardoned {@code name}; their next auto-ban is the first again. */
    void pardoned(String name) {
        carriedOut.remove(key(name));
        service.history().forgiveBans(name);
        service.alts().pardoned(name);
    }

    private static String key(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    /** Main thread: executes these queued bans now (bypass is checked again) and announces the wave. */
    public void runBanWave(List<BanWave.Entry> due, String actor) {
        List<String> names = new ArrayList<>();
        for (BanWave.Entry e : due) {
            if (bypass.has(e.player)) {
                plugin.getLogger().info(e.name + " skipped in ban wave: has " + CheckService.BYPASS_PERMISSION);
                continue;
            }
            if (enforce(e)) {
                names.add(e.name);
            }
        }
        save();
        plugin.getLogger().info("Ban-wave (" + actor + "): " + names.size() + " banned " + names);
        if (names.isEmpty()) {
            return;
        }
        service.alerts().staff(ChatTheme.PREFIX + ChatColor.RED
                + "Ban wave: " + ChatColor.AQUA + names.size() + ChatColor.WHITE + " player(s) banned: "
                + ChatColor.AQUA + String.join(", ", names));
    }

    private File file() {
        return new File(plugin.getDataFolder(), "banwave.txt");
    }

    /** Any thread: written on the writer thread (temp file, then rename); bursts of changes coalesce into one write. */
    void save() {
        if (!savePending.compareAndSet(false, true)) {
            return;
        }
        if (!service.log().runOnWriter(this::write)) {
            savePending.set(false); // the writer has stopped: close() writes the queue once more
        }
    }

    /** One write at a time (the writer thread, or the main thread at shutdown): they share the temp file. */
    synchronized void write() {
        savePending.set(false);
        File file = file();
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

}
