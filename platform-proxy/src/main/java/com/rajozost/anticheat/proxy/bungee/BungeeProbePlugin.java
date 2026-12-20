package com.rajozost.anticheat.proxy.bungee;

import com.rajozost.anticheat.proxy.ProbeConfig;
import com.rajozost.anticheat.proxy.ProbeService;
import com.rajozost.anticheat.proxy.TcpRtt;
import com.rajozost.anticheat.proxyprobe.ProbeProtocol;
import net.md_5.bungee.api.config.ListenerInfo;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.connection.Server;
import net.md_5.bungee.api.event.PluginMessageEvent;
import net.md_5.bungee.api.plugin.Listener;
import net.md_5.bungee.api.plugin.Plugin;
import net.md_5.bungee.event.EventHandler;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.UUID;

/** BungeeCord (and Waterfall) entry point of AntiCheat189-Proxy. See {@link ProbeService}. */
public final class BungeeProbePlugin extends Plugin implements Listener {

    private ProbeService service;

    @Override
    public void onEnable() {
        String secret;
        try {
            secret = ProbeConfig.secret(getDataFolder().toPath(), getLogger()::info);
        } catch (IOException e) {
            getLogger().severe("BlinkG: cannot read or write " + ProbeConfig.FILE + " (" + e + "), not answering");
            return;
        }
        service = new ProbeService(secret, getLogger()::info, getLogger()::warning);
        getProxy().registerChannel(ProbeProtocol.CHANNEL);
        getProxy().getPluginManager().registerListener(this, this);
        service.start();
    }

    @Override
    public void onDisable() {
        if (service != null) {
            service.stop();
        }
    }

    @EventHandler
    public void onMessage(PluginMessageEvent event) {
        if (!ProbeProtocol.CHANNEL.equals(event.getTag())) {
            return;
        }
        // Never forwarded: not to the client (the question is the proxy's), not to the backend from a client (only
        // the proxy answers).
        event.setCancelled(true);
        if (service == null || !(event.getSender() instanceof Server) || !(event.getReceiver() instanceof ProxiedPlayer)) {
            return;
        }
        Server server = (Server) event.getSender();
        ProxiedPlayer player = (ProxiedPlayer) event.getReceiver();
        if (ProbeProtocol.isRequest(event.getData())) {
            service.ask(new Asker(player, server), ProbeProtocol.nonce(event.getData()));
        } else if (ProbeProtocol.isRttRequest(event.getData())) {
            service.askRtt(new Asker(player, server), ProbeProtocol.nonce(event.getData()));
        } else if (ProbeProtocol.isVersionRequest(event.getData())) {
            service.askVersion(new Asker(player, server), ProbeProtocol.nonce(event.getData()));
        }
    }

    private static final class Asker implements ProbeService.Asker {
        private final ProxiedPlayer player;
        private final Server server;

        Asker(ProxiedPlayer player, Server server) {
            this.player = player;
            this.server = server;
        }

        @Override
        public UUID player() {
            return player.getUniqueId();
        }

        @Override
        public InetSocketAddress client() {
            ListenerInfo listener = player.getPendingConnection().getListener();
            if (listener != null && listener.isProxyProtocol()) {
                // HAProxy/TCPShield: the address is the real client, the socket is the protection proxy's.
                return null;
            }
            SocketAddress address = player.getSocketAddress();
            return address instanceof InetSocketAddress ? (InetSocketAddress) address : null;
        }

        @Override
        public int localPort() {
            ListenerInfo listener = player.getPendingConnection().getListener();
            SocketAddress address = listener == null ? null : listener.getSocketAddress();
            return address instanceof InetSocketAddress ? ((InetSocketAddress) address).getPort() : -1;
        }

        @Override
        public void answer(byte[] reply) {
            server.sendData(ProbeProtocol.CHANNEL, reply);
        }

        @Override
        public long clientRttMicros() {
            return TcpRtt.micros(player, client());
        }

        @Override
        public long backendRttMicros() {
            return TcpRtt.micros(server, null);
        }

        @Override
        public int protocol() {
            return player.getPendingConnection().getVersion();
        }
    }
}
