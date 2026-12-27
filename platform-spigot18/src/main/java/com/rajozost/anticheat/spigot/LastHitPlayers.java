package com.rajozost.anticheat.spigot;

import org.bukkit.plugin.Plugin;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The players staff chose to test at a guard kill ({@code /cryon lasthit}), kept across restarts, one
 * {@code uuid name} per line. Main thread; the file is written on its own thread.
 */
final class LastHitPlayers {

    private final Map<UUID, String> chosen = new LinkedHashMap<>();
    private final Plugin plugin;
    private final File file;
    private final Background io;

    LastHitPlayers(Plugin plugin, File file) {
        this.plugin = plugin;
        this.file = file;
        this.io = new Background(plugin, "Cryon-LastHit", "Last-hit players");
        if (file.isFile()) {
            try {
                read(chosen, Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot read " + file.getName() + ": " + e);
            }
        }
    }

    static void read(Map<UUID, String> into, List<String> lines) {
        for (String line : lines) {
            String[] parts = line.trim().split(" ");
            if (parts.length != 2) {
                continue;
            }
            try {
                into.put(UUID.fromString(parts[0]), parts[1]);
            } catch (IllegalArgumentException e) {
                // Not a line this class wrote.
            }
        }
    }

    static List<String> lines(Map<UUID, String> from) {
        List<String> lines = new ArrayList<>(from.size());
        for (Map.Entry<UUID, String> e : from.entrySet()) {
            lines.add(e.getKey() + " " + e.getValue());
        }
        return lines;
    }

    boolean contains(UUID player) {
        return chosen.containsKey(player);
    }

    boolean isEmpty() {
        return chosen.isEmpty();
    }

    Map<UUID, String> all() {
        return chosen;
    }

    /** False if the player was chosen already. */
    boolean add(UUID player, String name) {
        boolean added = chosen.put(player, name) == null;
        save();
        return added;
    }

    /** By name or UUID; the name as it was chosen, or null if nobody has it. */
    String remove(String nameOrUuid) {
        for (Map.Entry<UUID, String> e : chosen.entrySet()) {
            if (e.getValue().equalsIgnoreCase(nameOrUuid) || e.getKey().toString().equalsIgnoreCase(nameOrUuid)) {
                chosen.remove(e.getKey());
                save();
                return e.getValue();
            }
        }
        return null;
    }

    void clear() {
        chosen.clear();
        save();
    }

    private void save() {
        List<String> lines = lines(chosen);
        io.run(() -> {
            try {
                File tmp = new File(file.getPath() + ".tmp");
                Files.write(tmp.toPath(), lines, StandardCharsets.UTF_8);
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                plugin.getLogger().warning("Cannot save " + file.getName() + ": " + e);
            }
        });
    }

    void close() {
        io.close(() -> { }, 5);
    }
}
