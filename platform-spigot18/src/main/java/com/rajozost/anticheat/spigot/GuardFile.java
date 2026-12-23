package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.proxyprobe.PeerGuard;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.List;

/** The addresses a {@link PeerGuard} remembers as shared, kept in the plugin's folder. */
final class GuardFile {

    private final Plugin plugin;
    private final File file;
    /** Main thread: number of the newest snapshot handed to {@link #write}. */
    private long queued;
    /** Under this object's lock: number of the snapshot on disk. */
    private long written;

    GuardFile(Plugin plugin, String name) {
        this.plugin = plugin;
        this.file = new File(plugin.getDataFolder(), name);
    }

    /** True with {@code bungeecord: true} in spigot.yml. */
    static boolean behindBungee() {
        try {
            return YamlConfiguration.loadConfiguration(new File("spigot.yml")).getBoolean("settings.bungeecord", false);
        } catch (RuntimeException e) {
            return false;
        }
    }

    PeerGuard load() {
        List<String> saved = null;
        try {
            if (file.isFile()) {
                saved = Files.readAllLines(file.toPath(), StandardCharsets.US_ASCII);
            }
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("Cannot read " + file + " (" + e + "), starting without it");
        }
        return new PeerGuard(saved);
    }

    /** Main thread: writes what changed since the last snapshot, off the main thread. */
    void save(PeerGuard guard) {
        if (guard.takeDirty()) {
            List<String> lines = guard.save();
            long snapshot = ++queued;
            Bukkit.getScheduler().runTaskAsynchronously(plugin, () -> write(lines, snapshot));
        }
    }

    /** Main thread, on stop: writes what changed since the last snapshot, or was queued and is not on disk yet. */
    void saveNow(PeerGuard guard) {
        boolean dirty = guard.takeDirty();
        synchronized (this) {
            if (!dirty && written >= queued) {
                return;
            }
        }
        write(guard.save(), ++queued);
    }

    /**
     * Any thread: one write at a time, through a temp file and an atomic rename. A snapshot older than the one on disk
     * is dropped, so a slow write never replaces newer data, and a crash leaves the old file.
     */
    private synchronized void write(List<String> lines, long snapshot) {
        if (snapshot <= written) {
            return;
        }
        File tmp = new File(file.getParentFile(), file.getName() + ".tmp");
        try {
            Files.createDirectories(file.getParentFile().toPath());
            Files.write(tmp.toPath(), lines, StandardCharsets.US_ASCII);
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            written = snapshot;
        } catch (IOException | RuntimeException e) {
            plugin.getLogger().warning("Cannot write " + file + " (" + e + ")");
        }
    }
}
