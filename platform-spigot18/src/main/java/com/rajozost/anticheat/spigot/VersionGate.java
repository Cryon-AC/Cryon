package com.rajozost.anticheat.spigot;

import org.bukkit.ChatColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

/**
 * {@code client-version.kick} (off by default): keeps 1.9+ clients (through ViaVersion) off the server. 1.8.x and 1.7
 * (ViaRewind) pass. {@code client-version.kick-unknown} (on by default): the same for a client whose version
 * PacketEvents does not know, which has no rules to be judged by. ClientE logs them whether or not they are kicked. Main thread, once per join; behind a proxy the version can
 * arrive after the join ({@link ClientVersions}), and the gate decides then ({@link #onLateVersion}).
 */
final class VersionGate implements Listener {

    static final String DEFAULT_MESSAGE =
            "&cThis server does not allow your Minecraft version.\n&7You joined with %version%. Switch to 1.8.9 and join again.";

    /** Protocol 47 = 1.8.x; every newer release has a higher number. */
    private static final int PROTOCOL_1_8 = 47;

    private final Plugin plugin;
    private final SessionRegistry sessions;

    private final WatchOnly watch;

    VersionGate(Plugin plugin, SessionRegistry sessions, WatchOnly watch) {
        this.watch = watch;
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
        return keepsOut(protocol, plugin.getConfig().getBoolean("client-version.kick", false),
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
        if (!keepsOut(session.protocol()) || player.hasPermission(Permissions.BYPASS)) {
            return;
        }
        kick(player, session, "");
    }

    /**
     * Network thread: the proxy named this client's version after the join, and the server could not judge it as
     * the 1.8 client it took it for. Kicks it if the gate keeps it out, else tells the log what judges it.
     */
    void onLateVersion(Session session) {
        if (!plugin.isEnabled()) {
            return;
        }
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
        if (keepsOut(session.protocol()) && !player.hasPermission(Permissions.BYPASS)) {
            kick(player, session, " on the proxy");
        } else {
            plugin.getLogger().info(player.getName() + " plays " + version(session)
                    + " through ViaVersion on the proxy: judged by its own version's rules.");
        }
    }

    /** Main thread. */
    private void kick(Player player, Session session, String where) {
        String version = version(session);
        String message = message(plugin.getConfig().getString("client-version.kick-message", DEFAULT_MESSAGE), version);
        boolean allowed = watch.allows(WatchOnly.Act.KICK, session);
        plugin.getLogger().info(player.getName() + (allowed ? "" : " would have been")
                + " kicked: joined as " + version + where + " ("
                + (session.protocol() < 0 ? "client-version.kick-unknown" : "client-version.kick") + ")");
        if (!allowed) {
            return;
        }
        // A tick later: kicking inside the join event leaves other plugins' join handlers with an offline player.
        plugin.getServer().getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                player.kickPlayer(message);
            }
        });
    }
}
