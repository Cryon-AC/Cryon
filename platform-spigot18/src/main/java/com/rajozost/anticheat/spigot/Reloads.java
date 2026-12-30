package com.rajozost.anticheat.spigot;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.manager.protocol.ProtocolManager;
import com.github.retrooper.packetevents.protocol.ConnectionState;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.player.UserProfile;
import com.github.retrooper.packetevents.util.reflection.ReflectionObject;
import io.github.retrooper.packetevents.injector.SpigotChannelInjector;
import io.github.retrooper.packetevents.injector.connection.ServerConnectionInitializer;
import io.github.retrooper.packetevents.util.SpigotReflectionUtil;
import io.netty.channel.Channel;
import io.netty.channel.EventLoopGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.internal.InternalThreadLocalMap;
import org.bukkit.ChatColor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A plugin instance that starts or ends while the server runs ({@code /reload}). Main thread. */
final class Reloads {

    private Reloads() {
    }

    /**
     * Loads PacketEvents. On a running server it puts its handlers on the connections there are, but first closes those to
     * the address the server is bound to: with {@code server-ip} set that is every player. So it is told of none, and they
     * get their handlers here.
     */
    static void load(Logger log) {
        PacketEventsAPI<?> api = PacketEvents.getAPI();
        SpigotChannelInjector injector = (SpigotChannelInjector) api.getInjector();
        injector.networkManagers = Collections.emptyList();
        api.load();
        injector.networkManagers = null;
        if (injector.injectedConnectionChannels.isEmpty()) {
            return; // the server has not opened its port yet: PacketEvents starts with the first tick
        }
        List<Object> connections = SpigotReflectionUtil.getNetworkManagers();
        synchronized (connections) {
            for (Object connection : connections) {
                Channel channel = new ReflectionObject(connection).readObject(0, Channel.class);
                if (channel == null || !channel.isOpen()) {
                    continue;
                }
                try {
                    ServerConnectionInitializer.initChannel(channel, ConnectionState.PLAY);
                } catch (RuntimeException e) {
                    if (channel.isOpen()) {
                        log.log(Level.SEVERE, "Could not follow a connection that was there before Cryon", e);
                    } // else it closed meanwhile
                }
            }
        }
    }

    /**
     * Starts PacketEvents. It looks up its user for every player who is online, and fails without one, which left the
     * plugin off until the next restart. A player whose connection has closed, but who has not left yet, has none and gets
     * one for as long as the start takes.
     */
    static void start(Collection<? extends Player> online, Logger log) {
        PacketEventsAPI<?> api = PacketEvents.getAPI();
        ProtocolManager protocol = api.getProtocolManager();
        List<Object> closed = new ArrayList<>();
        int unchecked = 0;
        for (Player p : online) {
            Object channel = api.getPlayerManager().getChannel(p);
            if (channel == null || protocol.getUser(channel) != null) {
                unchecked++;
                continue;
            }
            protocol.setUser(channel, new User(channel, ConnectionState.PLAY, null,
                    new UserProfile(p.getUniqueId(), p.getName())));
            closed.add(channel);
        }
        api.init();
        for (Object channel : closed) {
            protocol.removeUser(channel);
            protocol.removeChannel(channel);
        }
        if (unchecked > 0) {
            // What the server told these clients before is unknown, so they get no session.
            String warning = unchecked + " player(s) were online before Cryon started (/reload) and are NOT checked until"
                    + " they join again. Restart the server instead of reloading it.";
            log.warning(warning);
            for (Player p : online) {
                if (p.hasPermission("cryon.alerts")) {
                    p.sendMessage(ChatTheme.PREFIX + ChatColor.RED + warning);
                }
            }
        }
    }

    /**
     * Ends PacketEvents and takes this plugin's classes out of Netty's caches. Each thread that ever
     * made a handler, the main thread among them, keeps the handler's class for good, and with the class the whole plugin:
     * about 40 MB per {@code /reload}.
     */
    static void end() {
        PacketEventsAPI<?> api = PacketEvents.getAPI();
        if (api == null) {
            return;
        }
        Set<EventLoopGroup> groups = Collections.newSetFromMap(new IdentityHashMap<>());
        if (api.getInjector() instanceof SpigotChannelInjector) {
            for (Channel server : ((SpigotChannelInjector) api.getInjector()).injectedConnectionChannels) {
                groups.add(server.eventLoop().parent());
            }
        }
        for (User user : api.getProtocolManager().getUsers()) {
            PacketGuard.remove(user);
        }
        api.terminate();
        forgetHandlers();
        for (EventLoopGroup group : groups) {
            for (EventExecutor thread : group) {
                try {
                    thread.execute(Reloads::forgetHandlers);
                } catch (RejectedExecutionException e) {
                    return; // the server stops
                }
            }
        }
    }

    /** On each of those threads. */
    private static void forgetHandlers() {
        InternalThreadLocalMap map = InternalThreadLocalMap.getIfSet();
        if (map != null) {
            map.typeParameterMatcherFindCache().keySet()
                    .removeIf(handler -> handler.getClassLoader() == Reloads.class.getClassLoader());
        }
    }
}
