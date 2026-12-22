package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.ViaSettings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;

/**
 * The options of ViaVersion on this server that change what reaches the checks ({@link ViaSettings}), read once at
 * startup from its {@code config.yml} (the keys ViaVersion reads, with its defaults for a missing one).
 */
final class ViaConfig {

    private ViaConfig() {
    }

    /** The options of {@code via} ({@link ViaSettings} bits), or -1 when the server has no ViaVersion. */
    static int read(Plugin via) {
        if (via == null) {
            return -1;
        }
        return read(new File(via.getDataFolder(), "config.yml"), hasHitboxMargin(via));
    }

    /**
     * The options in {@code file}; ViaVersion's defaults for a missing key or file. {@code hitboxMargin}: this
     * ViaVersion has {@code use-1_8-hitbox-margin} (5.7.0+); older ones never give items the margin.
     */
    static int read(File file, boolean hitboxMargin) {
        YamlConfiguration yaml = file.isFile() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        int settings = 0;
        for (int i = 0; i < ViaSettings.count(); i++) {
            int bit = 1 << i;
            if (yaml.getBoolean(ViaSettings.key(i), (ViaSettings.DEFAULTS & bit) != 0)) {
                settings |= bit;
            }
        }
        if (!hitboxMargin) {
            settings &= ~ViaSettings.HITBOX_MARGIN;
        }
        return settings;
    }

    /** ViaVersion 5.7.0+ ({@code ViaVersionConfig.use1_8HitboxMargin}, added with the option). */
    private static boolean hasHitboxMargin(Plugin via) {
        try {
            Class.forName("com.viaversion.viaversion.api.configuration.ViaVersionConfig", false,
                    via.getClass().getClassLoader()).getMethod("use1_8HitboxMargin");
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }
}
