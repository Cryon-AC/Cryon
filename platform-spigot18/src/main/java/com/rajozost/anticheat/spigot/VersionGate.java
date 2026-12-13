package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

/**
 * {@code client-version.kick}: keeps clients that not every check judges (1.9+ through ViaVersion) off the server.
 * Such clients are judged only by ReachA/B and HitboxA/B, so a cheat client with a built-in version switcher (ViaMCP)
 * could otherwise join as 1.9+ and leave every other check behind. 1.8.x and 1.7 (ViaRewind) pass. ClientE reports
 * them whether or not they are kicked. Main thread, once per join.
 */
final class VersionGate implements Listener {

    static final String DEFAULT_MESSAGE = "&cThis server requires Minecraft 1.7.10 or 1.8.9.";

    private final Plugin plugin;
    private final SessionRegistry sessions;

    VersionGate(Plugin plugin, SessionRegistry sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (!plugin.getConfig().getBoolean("client-version.kick", false)) {
            return;
        }
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        // No session: the anti-cheat does not know the version (not judged). 1.8.x clients pass.
        if (session == null || session.fullChecks() || player.hasPermission("anticheat.bypass")) {
            return;
        }
        String version = session.versionName() == null ? "protocol " + session.protocol() : session.versionName();
        String message = ChatColor.translateAlternateColorCodes('&',
                plugin.getConfig().getString("client-version.kick-message", DEFAULT_MESSAGE));
        plugin.getLogger().info(player.getName() + " kicked: joined as " + version + " (client-version.kick)");
        // A tick later: kicking inside the join event leaves other plugins' join handlers with an offline player.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.kickPlayer(message);
            }
        });
    }
}
