package com.rajozost.anticheat.spigot;

import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;

/** The server's secret for report pseudonyms. */
final class PseudonymKey {

    private PseudonymKey() {
    }

    /**
     * The secret for report pseudonyms: 32 random bytes, created once and kept, so a tester keeps the same
     * pseudonym after restarts.
     */
    static byte[] load(JavaPlugin plugin) {
        File file = new File(plugin.getDataFolder(), "pseudonym.key");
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
}
