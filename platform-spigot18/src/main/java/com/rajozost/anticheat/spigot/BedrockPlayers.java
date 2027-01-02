package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.UserLoginEvent;
import com.github.retrooper.packetevents.protocol.player.User;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.UUID;
import java.util.function.Function;
import java.util.logging.Logger;

/**
 * Who plays Bedrock Edition. Geyser joins them as a Java client and makes up its packets from those of a game with other
 * movement, reach and clicks: no rule here fits them, so they get no session ({@link SessionRegistry#leaveOut}).
 * <ul>
 *   <li>Floodgate on this server (also behind a proxy that hands its data on) knows every one, linked accounts too.</li>
 *   <li>Geyser on this server knows those it joined.</li>
 *   <li>Behind a proxy without either here: the UUID that Floodgate gives them, whose first half is zero. Mojang's and an
 *       offline server's UUIDs have their version there. Without a proxy nobody has one unless Floodgate is here.</li>
 * </ul>
 * What a client says of itself (its brand) is no sign: any client can say it. Main thread.
 */
final class BedrockPlayers {

    /** When everybody who joined is asked about again ({@link Again}). */
    private static final long AGAIN_TICKS = 20L;

    /** A plugin that knows Bedrock players; {@code loader} is its own, so its classes are found whatever this one sees. */
    enum Source {
        FLOODGATE("floodgate") {
            /**
             * Not {@code isFloodgatePlayer}: that one also names who left in the last seconds, and the next to join with a
             * linked account's UUID may be its owner's Java client.
             */
            @Override
            boolean knows(ClassLoader loader, UUID player) throws ReflectiveOperationException {
                Class<?> api = Class.forName("org.geysermc.floodgate.api.FloodgateApi", true, loader);
                Method uuid = Class.forName("org.geysermc.floodgate.api.player.FloodgatePlayer", true, loader)
                        .getMethod("getCorrectUniqueId");
                for (Object online : (Collection<?>) api.getMethod("getPlayers")
                        .invoke(api.getMethod("getInstance").invoke(null))) {
                    if (player.equals(uuid.invoke(online))) {
                        return true;
                    }
                }
                return false;
            }
        },
        GEYSER("Geyser-Spigot") {
            @Override
            boolean knows(ClassLoader loader, UUID player) throws ReflectiveOperationException {
                Class<?> api = Class.forName("org.geysermc.geyser.api.GeyserApi", true, loader);
                return (Boolean) api.getMethod("isBedrockPlayer", UUID.class)
                        .invoke(api.getMethod("api").invoke(null), player);
            }
        };

        final String plugin;

        Source(String plugin) {
            this.plugin = plugin;
        }

        abstract boolean knows(ClassLoader loader, UUID player) throws ReflectiveOperationException;
    }

    private final Logger log;
    private final boolean behindProxy;
    /** The class loader of a running plugin with this name, or null. */
    private final Function<String, ClassLoader> plugins;
    private final boolean[] failed = new boolean[Source.values().length];

    BedrockPlayers(Logger log, boolean behindProxy, Function<String, ClassLoader> plugins) {
        this.log = log;
        this.behindProxy = behindProxy;
        this.plugins = plugins;
    }

    /** At enable, before the first session. */
    static void start(Plugin plugin, SessionRegistry sessions) {
        BedrockPlayers players = new BedrockPlayers(plugin.getLogger(), ClientVersions.behindProxy(), name -> {
            Plugin p = Bukkit.getPluginManager().getPlugin(name);
            return p == null || !p.isEnabled() ? null : p.getClass().getClassLoader();
        });
        sessions.leaveOut(players::contains);
        boolean floodgate = players.plugins.apply(Source.FLOODGATE.plugin) != null;
        boolean geyser = players.plugins.apply(Source.GEYSER.plugin) != null;
        if (floodgate || geyser) {
            plugin.getLogger().info("Bedrock players (Geyser): known by " + (floodgate ? "Floodgate" : "Geyser")
                    + ", not judged.");
            Bukkit.getPluginManager().registerEvents(new Again(plugin, sessions), plugin);
        }
    }

    boolean contains(UUID player) {
        if (player == null) {
            return false;
        }
        for (Source source : Source.values()) {
            if (known(source, player)) {
                return true;
            }
        }
        return behindProxy && player.getMostSignificantBits() == 0L && player.getLeastSignificantBits() != 0L;
    }

    private boolean known(Source source, UUID player) {
        ClassLoader loader = plugins.apply(source.plugin);
        if (loader == null) {
            return false;
        }
        try {
            return source.knows(loader, player);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (!failed[source.ordinal()]) {
                failed[source.ordinal()] = true;
                log.warning(source.plugin + " cannot tell who plays Bedrock (" + e + "): those players may be judged as"
                        + " Java players. Update it.");
            }
            return false;
        }
    }

    /**
     * Once more a moment after the join. Geyser alone learns a player's UUID from the server's login answer, and an old
     * server joins the player right behind that answer. And both forget a player as their connection closes: a Java client
     * that joins with the account of a Bedrock player throws that one out in the same tick.
     */
    private static final class Again implements Listener {
        private final Plugin plugin;
        private final SessionRegistry sessions;

        Again(Plugin plugin, SessionRegistry sessions) {
            this.plugin = plugin;
            this.sessions = sessions;
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            Player player = event.getPlayer();
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                User user = player.isOnline() ? PacketEvents.getAPI().getPlayerManager().getUser(player) : null;
                if (user != null && sessions.askAgain(user)) {
                    InboundBridge.open(sessions, new UserLoginEvent(user, player));
                }
            }, AGAIN_TICKS);
        }
    }
}
