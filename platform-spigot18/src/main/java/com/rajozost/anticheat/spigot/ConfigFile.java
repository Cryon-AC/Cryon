package com.rajozost.anticheat.spigot;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

/** config.yml on disk (main thread): read, checked and saved without ever losing what the owner wrote. */
final class ConfigFile {

    /** {@code watch-only} in a file that does not parse, unless it is off. */
    private static final Pattern WATCHES = Pattern.compile("(?m)^watch-only\\s*:(?!\\s*(false|off|no)\\b)");

    private final JavaPlugin plugin;
    /** True while config.yml does not parse: nothing is saved, so the owner's file is never overwritten. */
    private volatile boolean broken;
    /** True once a config.yml has been read without errors. */
    private boolean loaded;

    ConfigFile(JavaPlugin plugin) {
        this.plugin = plugin;
    }

    FileConfiguration values() {
        return plugin.getConfig();
    }

    /**
     * Reads the file; false if it does not parse and earlier settings can stay in use. A broken file is copied to
     * {@code config.yml.broken-<time>} and never saved over; on the first load the built-in defaults run (in memory
     * only) until the file is fixed and reloaded.
     */
    boolean open() {
        plugin.saveDefaultConfig();
        File target = new File(plugin.getDataFolder(), "config.yml");
        String error = parseError(target);
        if (error != null) {
            broken = true;
            File copy = new File(plugin.getDataFolder(), "config.yml.broken-" + new java.text.SimpleDateFormat(
                    "yyyyMMdd-HHmmss").format(new java.util.Date()));
            try {
                Files.copy(target.toPath(), copy.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                copy = null;
            }
            plugin.getLogger().severe("config.yml cannot be read (" + error + "). It is NOT changed or saved"
                    + (copy != null ? "; a copy is in " + copy.getName() : "") + ". "
                    + (loaded ? "The last good settings stay in use." : "Built-in defaults are in use.")
                    + " Fix the file and run /cryon reload.");
            if (loaded) {
                return false;
            }
            if (asksToWatch(target)) {
                // An owner who only wanted to try Cryon must not get its defaults because of a typo.
                values().set("watch-only", true);
                plugin.getLogger().warning("The broken config.yml asks for watch-only: Cryon stops nobody.");
            }
        } else {
            broken = false;
            plugin.reloadConfig();
        }
        if (!broken) {
            CheckFileValues.backupBeforeMerge(values(), target, plugin.getLogger()::info);
        }
        if (ConfigMigrations.run(values(), plugin.getLogger()::info)) {
            save();
        }
        return true;
    }

    /** Every setting has been applied: from now on a broken file leaves them in use. False if this one is broken. */
    boolean applied() {
        loaded |= !broken;
        return !broken;
    }

    /** Sets one value, saves the file and says who did it. */
    void change(String path, Object value, String actor, String change) {
        values().set(path, value);
        save();
        plugin.getLogger().info(actor + " " + change);
    }

    /** Whether a file that does not parse has {@code watch-only} on. */
    private static boolean asksToWatch(File file) {
        try {
            return watches(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (IOException e) {
            return false;
        }
    }

    static boolean watches(String text) {
        return WATCHES.matcher(text).find();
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

    /** Writes {@code config.yml} through a temporary file and a rename, so a crash never leaves it half-written. */
    void save() {
        if (broken) {
            plugin.getLogger().severe("config.yml cannot be read, so this change is NOT saved (it applies until the"
                    + " next restart). Fix the file and run /cryon reload.");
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
}
