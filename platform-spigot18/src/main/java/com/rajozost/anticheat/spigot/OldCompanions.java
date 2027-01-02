package com.rajozost.anticheat.spigot;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;

/**
 * Plugins that share the players' connections with Cryon, in a version too old to share them. The packet library
 * inside Cryon stops at those with a stack trace; beside ProtocolLib 4.8.0 on a 1.8.8 server it indeed cannot read a
 * packet (the first player is kicked, the others are not checked). So Cryon says it first, in one line an owner can
 * act on.
 */
final class OldCompanions {

    /** Runs on a 1.8.8 server with Java 8, beside Cryon, with players fighting. */
    static final String PROTOCOLLIB = "5.2.0";

    private OldCompanions() {
    }

    /** Why Cryon cannot run beside the plugins on this server, or null. */
    static String refusal(PluginManager plugins) {
        return refusal(versionOf(plugins, "ProtocolLib"), versionOf(plugins, "ViaVersion"));
    }

    private static String versionOf(PluginManager plugins, String name) {
        Plugin plugin = plugins.getPlugin(name);
        return plugin == null ? null : plugin.getDescription().getVersion();
    }

    /** Why Cryon cannot run beside these versions ({@code null}: the plugin is not there), or null. */
    static String refusal(String protocolLib, String viaVersion) {
        if (protocolLib != null && number(protocolLib, 0) < 5) {
            return "Cryon is NOT running: ProtocolLib " + protocolLib + " is too old to share the players' connections"
                    + " with it. Replace it with ProtocolLib " + PROTOCOLLIB + " (it runs on 1.8.8 with Java 8):"
                    + " https://github.com/dmulloy2/ProtocolLib/releases/tag/" + PROTOCOLLIB + " and restart the"
                    + " server. Until then no player is checked. Disabled.";
        }
        if (viaVersion != null && (number(viaVersion, 0) < 4 || number(viaVersion, 0) == 4 && number(viaVersion, 1) < 5)) {
            return "Cryon is NOT running: ViaVersion " + viaVersion + " is too old to share the players' connections"
                    + " with it. Update ViaVersion to its newest release and restart the server. Until then no player"
                    + " is checked. Disabled.";
        }
        return null;
    }

    /** The {@code index}th number of a version such as {@code 4.8.0} or {@code 5.2.0-SNAPSHOT-679}; a name without one is new. */
    static int number(String version, int index) {
        String[] parts = version.split("\\.");
        if (index >= parts.length) {
            return 0;
        }
        int end = 0;
        while (end < parts[index].length() && Character.isDigit(parts[index].charAt(end))) {
            end++;
        }
        try {
            return end == 0 ? Integer.MAX_VALUE : Integer.parseInt(parts[index].substring(0, end));
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }
}
