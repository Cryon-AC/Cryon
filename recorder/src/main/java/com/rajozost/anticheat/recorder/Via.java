package com.rajozost.anticheat.recorder;

import com.rajozost.anticheat.core.ConnectionEvents;
import com.rajozost.anticheat.core.version.Protocols;
import com.rajozost.anticheat.core.version.ViaSettings;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.File;
import java.lang.reflect.Method;
import java.util.UUID;

/**
 * ViaVersion on this server, if there is one, asked through its own API: which release a client is, and the options that
 * change what a newer client does ({@link ViaSettings}). Main thread.
 */
final class Via {

    private final Object api;
    private final Method playerVersion;
    private final int settings;
    private final boolean tickEnd;
    private final float attackSpeed;

    Via(Plugin plugin) throws ReflectiveOperationException {
        ClassLoader loader = plugin.getClass().getClassLoader();
        Class<?> via = Class.forName("com.viaversion.viaversion.api.Via", true, loader);
        api = via.getMethod("getAPI").invoke(null);
        playerVersion = Class.forName("com.viaversion.viaversion.api.ViaAPI", true, loader)
                .getMethod("getPlayerVersion", UUID.class);
        settings = settings(new File(plugin.getDataFolder(), "config.yml"),
                has(loader, "com.viaversion.viaversion.api.configuration.ViaVersionConfig", "use1_8HitboxMargin"));
        tickEnd = has(loader, "com.viaversion.viaversion.protocols.v1_8to1_9.storage.MovementTracker", "endClientTick");
        attackSpeed = attackSpeed(via.getMethod("getConfig").invoke(null));
    }

    /** The client's protocol number, or -1 if ViaVersion does not know the player. */
    int protocol(UUID player) {
        try {
            return (Integer) playerVersion.invoke(api, player);
        } catch (ReflectiveOperationException e) {
            return -1;
        }
    }

    /** Before the first packet of a client newer or older than 1.8. */
    void describe(ConnectionEvents sink, int protocol, long now) {
        if (tickEnd && Protocols.sendsTickEnd(protocol)) {
            sink.clientTickEnd(now);
        }
        sink.clientViaSettings(now, settings);
        if (attackSpeed > 0.0F && Protocols.newerThan18(protocol)) {
            sink.serverViaAttackSpeed(now, attackSpeed);
        }
    }

    private static int settings(File file, boolean hitboxMargin) {
        YamlConfiguration yaml = file.isFile() ? YamlConfiguration.loadConfiguration(file) : new YamlConfiguration();
        int settings = 0;
        for (int i = 0; i < ViaSettings.count(); i++) {
            if (yaml.getBoolean(ViaSettings.key(i), (ViaSettings.DEFAULTS & 1 << i) != 0)) {
                settings |= 1 << i;
            }
        }
        return hitboxMargin ? settings : settings & ~ViaSettings.HITBOX_MARGIN;
    }

    private static boolean has(ClassLoader loader, String type, String method) {
        try {
            Class.forName(type, false, loader).getMethod(method);
            return true;
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /** What ViaVersion writes into a 1.9+ client's own attack speed, 0 for none ({@code minimize-cooldown}). */
    private static float attackSpeed(Object config) throws ReflectiveOperationException {
        try {
            return Boolean.TRUE.equals(config.getClass().getMethod("isMinimizeCooldown").invoke(config)) ? 15.9F : 0.0F;
        } catch (NoSuchMethodException always) {
            return 20.0F;
        }
    }
}
