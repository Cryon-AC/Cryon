package com.rajozost.anticheat.spigot;

import com.rajozost.anticheat.core.version.SwordBlocking;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;

/**
 * The {@link SwordBlocking} feature bits of ViaVersion on this server, for the 1.9+ branch of AutoBlock: its
 * {@code shield-blocking} setting (read from its API at each join, so {@code /viaversion reload} counts) and whether it
 * is 5.2.1 or newer (blocking swords for 1.21.4+ clients). 0 when it is not here or its API cannot be read: then no
 * 1.9+ sword block is tracked. Reflection, since ViaVersion is optional; network thread, once per join.
 */
final class ViaSwordBlocking {

    private static volatile Method getConfig;
    private static volatile Method isShieldBlocking;

    private ViaSwordBlocking() {
    }

    static int features(Plugin via) {
        if (via == null || !via.isEnabled()) {
            return 0;
        }
        int bits = atLeast(via.getDescription().getVersion(), 5, 2, 1) ? SwordBlocking.SWORD_ITEM : 0;
        try {
            if (getConfig == null) {
                ClassLoader loader = via.getClass().getClassLoader();
                Class<?> api = Class.forName("com.viaversion.viaversion.api.Via", true, loader);
                Class<?> config = Class.forName("com.viaversion.viaversion.api.configuration.ViaVersionConfig",
                        true, loader);
                isShieldBlocking = config.getMethod("isShieldBlocking");
                getConfig = api.getMethod("getConfig");
            }
            Object config = getConfig.invoke(null);
            if (config != null && Boolean.TRUE.equals(isShieldBlocking.invoke(config))) {
                bits |= SwordBlocking.SHIELD_PATCH;
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unreadable) {
            return 0; // ViaVersion before 4.0 (another package) or a changed API: nothing is assumed
        }
        return bits;
    }

    /** {@code version} ("5.13.0", "5.2.1-SNAPSHOT") is at least major.minor.patch; false if it cannot be read. */
    static boolean atLeast(String version, int major, int minor, int patch) {
        if (version == null) {
            return false;
        }
        int[] parts = new int[3];
        int part = 0;
        int value = -1;
        for (int i = 0; i <= version.length() && part < 3; i++) {
            char c = i < version.length() ? version.charAt(i) : '.';
            if (c >= '0' && c <= '9') {
                value = (value < 0 ? 0 : value * 10) + (c - '0');
                if (value > 100_000) {
                    return false;
                }
            } else if (c == '.' && value >= 0) {
                parts[part++] = value;
                value = -1;
            } else {
                if (value >= 0) {
                    parts[part++] = value;
                }
                break;
            }
        }
        if (part == 0) {
            return false;
        }
        if (parts[0] != major) {
            return parts[0] > major;
        }
        if (parts[1] != minor) {
            return parts[1] > minor;
        }
        return parts[2] >= patch;
    }
}
