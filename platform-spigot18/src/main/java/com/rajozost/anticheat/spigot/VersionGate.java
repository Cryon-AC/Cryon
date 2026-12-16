package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

/**
 * {@code client-version.kick} (on by default): keeps clients that not every check judges (1.9+ through ViaVersion) off
 * the server. Such clients are judged only by ReachA/B and HitboxA/B, so a cheat client with a built-in version
 * switcher (ViaMCP) could otherwise join as 1.9+ and leave every other check behind. 1.8.x and 1.7 (ViaRewind) pass,
 * and so does a client whose version is unknown. ClientE reports them whether or not they are kicked. Main thread,
 * once per join.
 */
final class VersionGate implements Listener {

    static final String DEFAULT_MESSAGE =
            "&cThis server only allows Minecraft 1.8.9 and 1.7.10.\n&7You joined with %version%. Switch version and join again.";

    /** Protocol 47 = 1.8.x; every newer release has a higher number. */
    private static final int PROTOCOL_1_8 = 47;

    private final Plugin plugin;
    private final SessionRegistry sessions;

    VersionGate(Plugin plugin, SessionRegistry sessions) {
        this.plugin = plugin;
        this.sessions = sessions;
    }

    /** A client the gate keeps out: a known protocol above 1.8.x. 1.8.x, 1.7 (4/5) and unknown (-1) pass. */
    static boolean newerThan18(int protocol) {
        return protocol > PROTOCOL_1_8;
    }

    /** The kick text: {@code &} colours, {@code %version%} the client's version. */
    static String message(String template, String version) {
        return ChatColor.translateAlternateColorCodes('&', template).replace("%version%", version);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        if (!plugin.getConfig().getBoolean("client-version.kick", true)) {
            return;
        }
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        // No session: the anti-cheat does not know the version (not judged).
        if (session == null || !newerThan18(session.protocol()) || player.hasPermission("anticheat.bypass")) {
            return;
        }
        String version = session.versionName() == null ? "protocol " + session.protocol() : session.versionName();
        String message = message(plugin.getConfig().getString("client-version.kick-message", DEFAULT_MESSAGE), version);
        plugin.getLogger().info(player.getName() + " kicked: joined as " + version + " (client-version.kick)");
        // A tick later: kicking inside the join event leaves other plugins' join handlers with an offline player.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.kickPlayer(message);
            }
        });
    }
}
