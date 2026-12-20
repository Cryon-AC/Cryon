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
 * switcher (ViaMCP) could otherwise join as 1.9+ and leave every other check behind. 1.8.x and 1.7 (ViaRewind) pass.
 * {@code client-version.kick-unknown} (on by default): the same for a client whose version PacketEvents does not know.
 * ClientE reports them whether or not they are kicked. Main thread, once per join; behind a proxy the version can
 * arrive after the join ({@link ClientVersions}), and the gate decides then ({@link #onLateVersion}).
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

    /** A protocol above 1.8.x. 1.8.x, 1.7 (4/5) and unknown (-1) are not. */
    static boolean newerThan18(int protocol) {
        return protocol > PROTOCOL_1_8;
    }

    /** True if the gate keeps out a client with {@code protocol}: 1.9+ with {@code kick}, unknown with {@code kickUnknown}. */
    static boolean keepsOut(int protocol, boolean kick, boolean kickUnknown) {
        return newerThan18(protocol) ? kick : protocol < 0 && kickUnknown;
    }

    private boolean keepsOut(int protocol) {
        return keepsOut(protocol, plugin.getConfig().getBoolean("client-version.kick", true),
                plugin.getConfig().getBoolean("client-version.kick-unknown", true));
    }

    private static String version(Session session) {
        return session.versionName() != null ? session.versionName()
                : session.protocol() < 0 ? "an unknown version" : "protocol " + session.protocol();
    }

    /** The kick text: {@code &} colours, {@code %version%} the client's version. */
    static String message(String template, String version) {
        return ChatColor.translateAlternateColorCodes('&', template).replace("%version%", version);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Session session = sessions.get(player.getUniqueId());
        // No session: the anti-cheat does not know the version (not judged). Pending: the proxy names it soon.
        if (session == null || session.versionPending()) {
            return;
        }
        if (session.versionMisjudged()) {
            // The proxy named it before the join completed: decided here, once.
            decideLate(player, session);
            return;
        }
        if (!keepsOut(session.protocol()) || player.hasPermission("anticheat.bypass")) {
            return;
        }
        kick(player, session, "");
    }

    /**
     * Network thread: the proxy named this client's version after the join, and the server could not judge it as
     * the 1.8 client it took it for. Kicks it if the gate keeps it out, else tells the log what judges it.
     */
    void onLateVersion(Session session) {
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            Player player = plugin.getServer().getPlayer(session.context().uuid());
            if (player != null && player.isOnline()) {
                // Not online yet: onJoin decides.
                decideLate(player, session);
            }
        });
    }

    /** Main thread. */
    private void decideLate(Player player, Session session) {
        if (!session.versionGated.compareAndSet(false, true)) {
            return;
        }
        if (keepsOut(session.protocol()) && !player.hasPermission("anticheat.bypass")) {
            kick(player, session, " on the proxy");
        } else {
            plugin.getLogger().warning(player.getName() + " plays " + version(session) + " through ViaVersion on"
                    + " the proxy: only the Client checks judge it (client-version.kick is off). Install"
                    + " ViaVersion on this server for ReachA/B and HitboxA/B.");
        }
    }

    /** Main thread. */
    private void kick(Player player, Session session, String where) {
        String version = version(session);
        String message = message(plugin.getConfig().getString("client-version.kick-message", DEFAULT_MESSAGE), version);
        plugin.getLogger().info(player.getName() + " kicked: joined as " + version + where + " ("
                + (session.protocol() < 0 ? "client-version.kick-unknown" : "client-version.kick") + ")");
        // A tick later: kicking inside the join event leaves other plugins' join handlers with an offline player.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.kickPlayer(message);
            }
        });
    }
}
