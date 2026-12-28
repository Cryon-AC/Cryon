package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.perf.Perf;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** {@code watch-only.txt}: the {@link WatchReport} over restarts, written on the log's thread every five minutes. */
final class WatchFile {

    private static final long SAVE_TICKS = 6000L;

    private final JavaPlugin plugin;
    private final ViolationLog log;
    private final WatchReport report;
    private final File file;
    /** Main thread: whether {@link #file} was read. */
    private boolean read;
    private BukkitTask clock;

    WatchFile(JavaPlugin plugin, ViolationLog log, WatchReport report) {
        this.plugin = plugin;
        this.log = log;
        this.report = report;
        this.file = new File(plugin.getDataFolder(), "watch-only.txt");
    }

    /** Main thread: the settings were read (the first time when the server starts) or changed. */
    void changed(boolean on) {
        boolean start = !read;
        if (start) {
            read = true;
            load();
        }
        if (!on) {
            report.end();
        } else if (!report.running()) {
            report.restart(System.currentTimeMillis());
        }
        if (start && on) {
            plugin.getLogger().warning("WATCH-ONLY is on: Cryon flags, alerts and logs, but stops, kicks and bans nobody."
                    + " /cryon watch shows what it would have done, /cryon watch off lets it act.");
        }
    }

    private void load() {
        try {
            if (file.isFile()) {
                report.load(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot read " + file.getName() + ": " + e);
        }
    }

    void start() {
        clock = Bukkit.getScheduler().runTaskTimer(plugin, MainTick.timed(Perf.Part.OTHER, () -> {
            if (report.changed()) {
                log.runOnWriter(this::write);
            }
        }), SAVE_TICKS, SAVE_TICKS);
    }

    void stop() {
        if (clock != null) {
            clock.cancel();
        }
    }

    /** One write at a time (the log's thread, or the main thread at shutdown). Nothing if nothing was counted since. */
    synchronized void write() {
        if (!report.changed()) {
            return;
        }
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            Files.write(tmp.toPath(), report.save(), StandardCharsets.UTF_8);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            plugin.getLogger().warning("Cannot write " + file.getName() + ": " + e);
        }
    }
}
